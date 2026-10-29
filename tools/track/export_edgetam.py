"""
EdgeTAM (Meta, Apache-2.0, https://github.com/facebookresearch/EdgeTAM) — видеотрекер семейства SAM 2 с памятью,
сделанный для телефонов, — в четыре ONNX-графа для приложения (мозаика, следующая за объектом):

- edgetam_image.onnx: image [1,3,1024,1024] RGB 0..255 (кадр растянут до 1024×1024; нормализация внутри) →
  feat [1,256,64,64], s0 [1,32,256,256], s1 [1,64,128,128].
- edgetam_init.onnx: feat, s0, s1, box [1,2,2] (углы рамки в координатах 1024) → mask [1,1,256,256] (логиты),
  ptr [1,256], score [1,1] (логит «объект в кадре»), iou [1,1]. Первый кадр: рамка, памяти нет.
- edgetam_track.onnx: feat, s0, s1, mem [1,Nm,64], mem_pos [1,Nm,64], ptrs [1,Np,64] → mask, ptr, score, iou.
  Память — кадры по 512 токенов (256 общих латентов + 256 пространственных 16×16, см. EdgeTAM spatial perceiver),
  к позиции каждого кадра добавлено временное смещение tpos[d] (tpos — edgetam_tpos.bin, float32 7×64).
  Указатели объекта — по 4 токена на кадр, без позиции. Порядок кадров памяти не важен.
- edgetam_memory.onnx: feat, mask [1,1,256,256], score [1,1] → mem [1,512,64], mem_pos [1,512,64].

Порядок работы (как SAM2VideoPredictor, один объект): первый кадр — init + memory (кадр-условие, tpos[6]);
каждый следующий — image + track (память: кадр-условие и до 6 последних кадров, кадр d шагов назад — tpos[d−1];
указатели: кадр-условие и до 15 последних) + memory. score ≤ 0 — объекта в кадре нет (маска пустая).
Поворотная кодировка (RoPE) переписана на cos/sin — комплексных чисел ONNX не знает; совпадение с исходником
проверяет tools/track/edgetam_check.py.

Запуск (GitHub Actions): PYTHONPATH=<клон EdgeTAM> python export_edgetam.py <клон EdgeTAM> <выход> [сторона кадра, 1024]
"""
import os
import sys

import numpy as np
import torch
import torch.nn.functional as F
from torch import nn


def axial(dim, end_x, end_y, theta=10000.0):
    """cos, sin осевой RoPE SAM 2 (compute_axial_cis): [end_x·end_y, dim/2]."""
    f = 1.0 / (theta ** (torch.arange(0, dim, 4)[: dim // 4].float() / dim))
    t = torch.arange(end_x * end_y, dtype=torch.float32)
    tx = t % end_x
    ty = torch.div(t, end_x, rounding_mode="floor")
    ang = torch.cat([torch.outer(tx, f), torch.outer(ty, f)], dim=-1)
    return torch.cos(ang), torch.sin(ang)


def rope(x, cos, sin):
    """x [..., N, C]: пары (2i, 2i+1) поворачиваются на угол позиции (как view_as_complex · freqs_cis)."""
    shape = x.shape
    x2 = x.reshape(*shape[:-1], shape[-1] // 2, 2)
    a, b = x2[..., 0], x2[..., 1]
    return torch.stack([a * cos - b * sin, a * sin + b * cos], dim=-1).reshape(shape)


def attend(attn, q, k, v):
    """SAM 2 Attention после проекций: головы, softmax(qkᵀ/√d)v, out_proj."""
    q = attn._separate_heads(q, attn.num_heads)
    k = attn._separate_heads(k, attn.num_heads)
    v = attn._separate_heads(v, attn.num_heads)
    return q, k, v


class ImageEnc(nn.Module):
    def __init__(self, model):
        super().__init__()
        self.model = model
        self.register_buffer("mean", torch.tensor([0.485, 0.456, 0.406]).view(1, 3, 1, 1) * 255)
        self.register_buffer("std", torch.tensor([0.229, 0.224, 0.225]).view(1, 3, 1, 1) * 255)

    def forward(self, image):
        out = self.model.forward_image((image - self.mean) / self.std)
        s0, s1, feat = out["backbone_fpn"][-3:]
        return feat, s0, s1


class Init(nn.Module):
    def __init__(self, model):
        super().__init__()
        self.model = model

    def forward(self, feat, s0, s1, box):
        m = self.model
        pix = feat + m.no_mem_embed.view(1, -1, 1, 1)
        labels = torch.tensor([[2, 3]], dtype=torch.int32)
        out = m._forward_sam_heads(pix, {"point_coords": box, "point_labels": labels}, None, [s0, s1], multimask_output=False)
        _, _, ious, low, _, ptr, score = out
        return low, ptr, score, ious[:, :1]


class Track(nn.Module):
    def __init__(self, model):
        super().__init__()
        self.model = model
        g = self.grid = model.sam_image_embedding_size
        ma = model.memory_attention
        layer = ma.layers[0]
        sa, ca = layer.self_attn, layer.cross_attn_image
        cs, ss = axial(sa.internal_dim // sa.num_heads, g, g)
        self.register_buffer("cos_s", cs)
        self.register_buffer("sin_s", ss)
        cq, sq = axial(ca.internal_dim // ca.num_heads, g, g)
        self.register_buffer("cos_q", cq)
        self.register_buffer("sin_q", sq)
        ck, sk = axial(ca.internal_dim // ca.num_heads, 16, 16)
        self.register_buffer("cos_k", ck)
        self.register_buffer("sin_k", sk)
        pos = model.image_encoder.neck.position_encoding(torch.zeros(1, 256, g, g))
        self.register_buffer("pos", pos.flatten(2).permute(0, 2, 1).contiguous())

    def self_attn(self, attn, x):
        q, k, v = attend(attn, attn.q_proj(x), attn.k_proj(x), attn.v_proj(x))
        q = rope(q, self.cos_s, self.sin_s)
        k = rope(k, self.cos_s, self.sin_s)
        out = F.scaled_dot_product_attention(q, k, v)
        return attn.out_proj(attn._recombine_heads(out))

    def cross_attn(self, attn, x, mem, mem_pos, ptrs):
        q = attn.q_proj(x)
        k = attn.k_proj(torch.cat([mem + mem_pos, ptrs], dim=1))
        v = attn.v_proj(torch.cat([mem, ptrs], dim=1))
        q, k, v = attend(attn, q, k, v)
        q = rope(q, self.cos_q, self.sin_q)
        n_sp = mem.shape[1]
        ks, kp = k[:, :, :n_sp], k[:, :, n_sp:]
        b, h, _, c = ks.shape
        ks = ks.reshape(b, h, -1, 512, c)
        ks = torch.cat([ks[..., :256, :], rope(ks[..., 256:, :], self.cos_k, self.sin_k)], dim=3).reshape(b, h, -1, c)
        out = F.scaled_dot_product_attention(q, torch.cat([ks, kp], dim=2), v)
        return attn.out_proj(attn._recombine_heads(out))

    def forward(self, feat, s0, s1, mem, mem_pos, ptrs):
        m = self.model
        ma = m.memory_attention
        x = feat.flatten(2).permute(0, 2, 1) + 0.1 * self.pos
        for layer in ma.layers:
            x = x + self.self_attn(layer.self_attn, layer.norm1(x))
            x = x + self.cross_attn(layer.cross_attn_image, layer.norm2(x), mem, mem_pos, ptrs)
            x = x + layer.linear2(layer.activation(layer.linear1(layer.norm3(x))))
        x = ma.norm(x)
        pix = x.permute(0, 2, 1).reshape(1, -1, self.grid, self.grid)
        _, _, ious, low, _, ptr, score = m._forward_sam_heads(pix, None, None, [s0, s1], multimask_output=True)
        return low, ptr, score, ious.max(dim=-1, keepdim=True).values


class Memory(nn.Module):
    def __init__(self, model):
        super().__init__()
        self.model = model

    def forward(self, feat, mask, score):
        m = self.model
        high = F.interpolate(mask, size=(m.image_size, m.image_size), mode="bilinear", align_corners=False)
        x = torch.sigmoid(high) * m.sigmoid_scale_for_mem_enc + m.sigmoid_bias_for_mem_enc
        out = m.memory_encoder(feat, x, skip_mask_sigmoid=True)
        feats, pos = out["vision_features"], out["vision_pos_enc"][0]
        if m.no_obj_embed_spatial is not None:
            appear = (score > 0).float()
            feats = feats + (1 - appear[..., None, None]) * m.no_obj_embed_spatial[..., None, None]
        feats, pos = m.spatial_perceiver(feats, pos)
        return feats, pos


def build(repo):
    sys.path.insert(0, repo)
    from sam2.build_sam import build_sam2
    model = build_sam2("configs/edgetam.yaml", os.path.join(repo, "checkpoints/edgetam.pt"), device="cpu", mode="eval")
    # Проверки допущений экспорта (конфиг EdgeTAM).
    assert model.num_maskmem == 7 and model.max_obj_ptrs_in_encoder == 16 and model.mem_dim == 64
    assert not model.add_tpos_enc_to_obj_ptrs and model.directly_add_no_mem_embed and model.pred_obj_scores
    assert model.memory_temporal_stride_for_eval == 1 and not model.binarize_mask_from_pts_for_mem_enc
    return model


def resize(model, size):
    """Кадр size×size вместо 1024 (сетка признаков size/16): кодировщик, голова SAM и кодировщик памяти работают
    на любой сетке; подсказки (рамка) остаются в координатах 1024 — их нормирует кодировщик подсказок."""
    g = size // 16
    model.image_size = size
    model.sam_image_embedding_size = g
    model.sam_prompt_encoder.image_embedding_size = (g, g)
    model.sam_prompt_encoder.mask_input_size = (4 * g, 4 * g)
    return model


def export(model, out, size=1024):
    os.makedirs(out, exist_ok=True)
    if size != 1024:
        resize(model, size)
    g = size // 16
    kw = dict(opset_version=17, do_constant_folding=True, dynamo=False)
    with torch.no_grad():
        torch.onnx.export(ImageEnc(model), (torch.rand(1, 3, size, size) * 255,), os.path.join(out, "edgetam_image.onnx"),
                          input_names=["image"], output_names=["feat", "s0", "s1"], **kw)
        f, s0, s1 = torch.randn(1, 256, g, g), torch.randn(1, 32, 4 * g, 4 * g), torch.randn(1, 64, 2 * g, 2 * g)
        torch.onnx.export(Init(model), (f, s0, s1, torch.tensor([[[100.0, 200.0], [400.0, 600.0]]])),
                          os.path.join(out, "edgetam_init.onnx"), input_names=["feat", "s0", "s1", "box"],
                          output_names=["mask", "ptr", "score", "iou"], **kw)
        torch.onnx.export(Track(model), (f, s0, s1, torch.randn(1, 1024, 64), torch.randn(1, 1024, 64), torch.randn(1, 8, 64)),
                          os.path.join(out, "edgetam_track.onnx"), input_names=["feat", "s0", "s1", "mem", "mem_pos", "ptrs"],
                          output_names=["mask", "ptr", "score", "iou"],
                          dynamic_axes={"mem": {1: "nm"}, "mem_pos": {1: "nm"}, "ptrs": {1: "np"}}, **kw)
        torch.onnx.export(Memory(model), (f, torch.randn(1, 1, 4 * g, 4 * g), torch.ones(1, 1)), os.path.join(out, "edgetam_memory.onnx"),
                          input_names=["feat", "mask", "score"], output_names=["mem", "mem_pos"], **kw)
    tpos = model.maskmem_tpos_enc.detach().reshape(7, 64).numpy().astype("<f4")
    tpos.tofile(os.path.join(out, "edgetam_tpos.bin"))
    for name in sorted(os.listdir(out)):
        print(name, os.path.getsize(os.path.join(out, name)))


if __name__ == "__main__":
    export(build(sys.argv[1]), sys.argv[2], int(sys.argv[3]) if len(sys.argv) > 3 else 1024)
