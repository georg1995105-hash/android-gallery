"""
Слежение EdgeTAM по ONNX-графам tools/track/export_edgetam.py — тот же порядок, что будет в приложении (Kotlin):
кадр-условие (первый, с рамкой) + до 6 последних кадров в памяти, указатели объекта — кадр-условие + до 15 последних.
"""
import os
import time

import numpy as np
import onnxruntime as ort
from PIL import Image

MEAN_FRAMES = 6
MAX_PTRS = 16


def session(path, threads=4):
    o = ort.SessionOptions()
    o.intra_op_num_threads = threads
    o.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
    return ort.InferenceSession(path, o, providers=["CPUExecutionProvider"])


class OnnxTracker:
    def __init__(self, folder, suffix=""):
        g = lambda n: session(os.path.join(folder, f"edgetam_{n}{suffix}.onnx"))  # noqa: E731
        self.image, self.init_s, self.track_s, self.memory = g("image"), g("init"), g("track"), g("memory")
        self.tpos = np.fromfile(os.path.join(folder, "edgetam_tpos.bin"), dtype="<f4").reshape(7, 64)
        self.side = self.image.get_inputs()[0].shape[-1]
        self.ms = {"image": 0.0, "init": 0.0, "track": 0.0, "memory": 0.0}
        self.calls = {k: 0 for k in self.ms}

    def run(self, name, sess, feeds):
        names = {i.name for i in sess.get_inputs()}
        t = time.perf_counter()
        # Неиспользуемые входы ONNX отбрасывает при экспорте (score у памяти EdgeTAM без no_obj_embed_spatial).
        out = sess.run(None, {k: v for k, v in feeds.items() if k in names})
        self.ms[name] += (time.perf_counter() - t) * 1000
        self.calls[name] += 1
        return out

    def encode(self, frame):
        x = np.asarray(frame.convert("RGB").resize((self.side, self.side), Image.BILINEAR), np.float32).transpose(2, 0, 1)[None]
        feat, s0, s1 = self.run("image", self.image, {"image": np.ascontiguousarray(x)})
        return feat, s0, s1

    def remember(self, feat, mask, score):
        mem, pos = self.run("memory", self.memory, {"feat": feat, "mask": mask, "score": score})
        return mem, pos

    def start(self, frame, box):
        """box — x0, y0, x1, y1 в пикселях кадра."""
        w, h = frame.size
        feat, s0, s1 = self.encode(frame)
        b = np.array([[[box[0] * 1024 / w, box[1] * 1024 / h], [box[2] * 1024 / w, box[3] * 1024 / h]]], np.float32)
        mask, ptr, score, _ = self.run("init", self.init_s, {"feat": feat, "s0": s0, "s1": s1, "box": b})
        mem, pos = self.remember(feat, mask, score)
        self.cond = (mem, pos, ptr)
        self.recent = []  # (mem, pos, ptr), самый свежий — последний
        return mask, score

    def step(self, frame):
        feat, s0, s1 = self.encode(frame)
        mems = [self.cond[0]]
        poss = [self.cond[1] + self.tpos[6]]
        for d, (mem, pos, _) in enumerate(reversed(self.recent[-MEAN_FRAMES:]), start=1):
            mems.append(mem)
            poss.append(pos + self.tpos[d - 1])
        ptrs = [self.cond[2]] + [p for _, _, p in reversed(self.recent[-(MAX_PTRS - 1):])]
        feeds = {"feat": feat, "s0": s0, "s1": s1, "mem": np.concatenate(mems, 1), "mem_pos": np.concatenate(poss, 1),
                 "ptrs": np.concatenate([p.reshape(1, 4, 64) for p in ptrs], 1)}
        mask, ptr, score, _ = self.run("track", self.track_s, feeds)
        mem, pos = self.remember(feat, mask, score)
        self.recent.append((mem, pos, ptr))
        if len(self.recent) > MAX_PTRS:
            self.recent.pop(0)
        return mask, score


def to_video(mask, w, h):
    """Логиты (сторона/4)² → маска кадра w×h (билинейно, как _get_orig_video_res_output)."""
    m = Image.fromarray(mask[0, 0].astype(np.float32), mode="F").resize((w, h), Image.BILINEAR)
    return np.asarray(m) > 0
