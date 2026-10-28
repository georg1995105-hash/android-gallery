"""
Экспорт SAM 2.1 (Apache-2.0, https://github.com/facebookresearch/sam2) в два ONNX-файла с тем же порядком
работы, что у MobileSAM в приложении (кодировщик — раз на кадр, декодер — на подсказку).

- sam2_encoder.onnx: image [1,3,1024,1024] float RGB 0..255, кадр растянут до 1024×1024 (так готовит вход
  SAM2Transforms), нормализация ImageNet внутри модели → image_embed [1,256,64,64],
  high_res_feats_0 [1,32,256,256], high_res_feats_1 [1,64,128,128].
- sam2_decoder.onnx: image_embed, high_res_feats_0, high_res_feats_1, point_coords [1,N,2] (пиксели кадра
  w×h — пересчёт в 1024 внутри), point_labels [1,N] (1 — объект, 0 — фон, 2/3 — углы рамки, -1 — пустая),
  orig_im_size [2] (h, w) → masks [1,4,h,w] (логиты), iou_predictions [1,4]. Маска 0 — для подсказки из многих
  точек, 1–3 — варианты для одной точки, как у SamOnnxModel.

Запускается только в GitHub Actions: python export_sam2.py <клон sam2> <чекпойнт .pt> <tiny|small|base_plus> <каталог>
"""
import os
import sys

import torch
import torch.nn.functional as F
from torch import nn

CONFIGS = {
    "tiny": "configs/sam2.1/sam2.1_hiera_t.yaml",
    "small": "configs/sam2.1/sam2.1_hiera_s.yaml",
    "base_plus": "configs/sam2.1/sam2.1_hiera_b+.yaml",
}
FEAT_SIZES = [(256, 256), (128, 128), (64, 64)]


class Encoder(nn.Module):
    def __init__(self, model):
        super().__init__()
        self.model = model
        self.register_buffer("mean", torch.tensor([0.485, 0.456, 0.406]).view(1, 3, 1, 1) * 255)
        self.register_buffer("std", torch.tensor([0.229, 0.224, 0.225]).view(1, 3, 1, 1) * 255)

    def forward(self, image):
        x = (image - self.mean) / self.std
        backbone_out = self.model.forward_image(x)
        _, vision_feats, _, _ = self.model._prepare_backbone_features(backbone_out)
        if self.model.directly_add_no_mem_embed:
            vision_feats[-1] = vision_feats[-1] + self.model.no_mem_embed
        feats = [f.permute(1, 2, 0).reshape(1, -1, *size) for f, size in zip(vision_feats[::-1], FEAT_SIZES[::-1])][::-1]
        return feats[2], feats[0], feats[1]


class Decoder(nn.Module):
    def __init__(self, model):
        super().__init__()
        self.model = model

    def forward(self, image_embed, high_res_feats_0, high_res_feats_1, point_coords, point_labels, orig_im_size):
        size = orig_im_size.to(torch.float32)
        scale = torch.stack([1024.0 / size[1], 1024.0 / size[0]])
        coords = point_coords * scale
        sparse, dense = self.model.sam_prompt_encoder(points=(coords, point_labels.to(torch.int64)), boxes=None, masks=None)
        low_res, iou, _, _ = self.model.sam_mask_decoder.predict_masks(
            image_embeddings=image_embed,
            image_pe=self.model.sam_prompt_encoder.get_dense_pe(),
            sparse_prompt_embeddings=sparse,
            dense_prompt_embeddings=dense,
            repeat_image=False,
            high_res_features=[high_res_feats_0, high_res_feats_1],
        )
        hw = orig_im_size.to(torch.int64)
        masks = F.interpolate(low_res, size=(hw[0], hw[1]), mode="bilinear", align_corners=False)
        return masks, iou


def main(repo, checkpoint, kind, out):
    sys.path.insert(0, repo)
    from sam2.build_sam import build_sam2

    os.makedirs(out, exist_ok=True)
    model = build_sam2(CONFIGS[kind], checkpoint, device="cpu", mode="eval")
    with torch.no_grad():
        torch.onnx.export(
            Encoder(model), torch.rand(1, 3, 1024, 1024) * 255, os.path.join(out, "sam2_encoder.onnx"),
            input_names=["image"], output_names=["image_embed", "high_res_feats_0", "high_res_feats_1"],
            opset_version=17, do_constant_folding=True, dynamo=False,
        )
        dummy = (
            torch.randn(1, 256, 64, 64), torch.randn(1, 32, 256, 256), torch.randn(1, 64, 128, 128),
            torch.randint(0, 1024, (1, 5, 2), dtype=torch.float), torch.randint(0, 4, (1, 5), dtype=torch.float),
            torch.tensor([768, 1024], dtype=torch.float),
        )
        torch.onnx.export(
            Decoder(model), dummy, os.path.join(out, "sam2_decoder.onnx"),
            input_names=["image_embed", "high_res_feats_0", "high_res_feats_1", "point_coords", "point_labels", "orig_im_size"],
            output_names=["masks", "iou_predictions"],
            dynamic_axes={"point_coords": {1: "num_points"}, "point_labels": {1: "num_points"}},
            opset_version=17, do_constant_folding=True, dynamo=False,
        )
    for f in sorted(os.listdir(out)):
        print(f, os.path.getsize(os.path.join(out, f)))


if __name__ == "__main__":
    main(*sys.argv[1:5])
