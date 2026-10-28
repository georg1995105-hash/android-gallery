"""
Экспорт MobileSAM (Apache-2.0, https://github.com/ChaoningZhang/MobileSAM) в два ONNX-файла для приложения.

- mobilesam_encoder.onnx: image [1,3,1024,1024] float RGB 0..255 (длинная сторона вписана в 1024, остаток
  залит средним цветом SAM 123.675/116.28/103.53) → image_embeddings [1,256,64,64]. Нормализация внутри модели.
- mobilesam_decoder.onnx: стандартный декодер SAM (SamOnnxModel, все четыре маски):
  image_embeddings, point_coords [1,N,2] (пиксели 1024-кадра), point_labels [1,N] (1 — объект, 0 — фон,
  2/3 — углы рамки, -1 — пустая точка), mask_input [1,1,256,256], has_mask_input [1], orig_im_size [2] (h, w)
  → masks [1,4,h,w] (логиты, > 0 — объект), iou_predictions [1,4], low_res_masks [1,4,256,256].
  Маска 0 — ответ на подсказку из многих точек (рамка мазка), 1–3 — варианты для одной точки: часть объекта,
  объект, объект целиком. Выбирает приложение (ObjectMask.choose), как SamOnnxModel.select_masks.

Запускается только в GitHub Actions (segment-eval.yml): python export_mobilesam.py <клон MobileSAM> <mobile_sam.pt> <каталог>
"""
import os
import sys

import torch


def main(repo, weights, out):
    sys.path.insert(0, repo)
    from mobile_sam import sam_model_registry
    from mobile_sam.utils.onnx import SamOnnxModel

    sam = sam_model_registry["vit_t"](checkpoint=weights)
    sam.eval()
    os.makedirs(out, exist_ok=True)

    class Encoder(torch.nn.Module):
        def __init__(self):
            super().__init__()
            self.encoder = sam.image_encoder
            self.register_buffer("mean", sam.pixel_mean.clone())
            self.register_buffer("std", sam.pixel_std.clone())

        def forward(self, image):
            return self.encoder((image - self.mean) / self.std)

    with torch.no_grad():
        torch.onnx.export(
            Encoder(), torch.rand(1, 3, 1024, 1024) * 255, os.path.join(out, "mobilesam_encoder.onnx"),
            input_names=["image"], output_names=["image_embeddings"], opset_version=17, do_constant_folding=True,
            dynamo=False,
        )

    decoder = SamOnnxModel(sam, return_single_mask=False)
    dummy = {
        "image_embeddings": torch.randn(1, 256, 64, 64),
        "point_coords": torch.randint(0, 1024, (1, 5, 2), dtype=torch.float),
        "point_labels": torch.randint(0, 4, (1, 5), dtype=torch.float),
        "mask_input": torch.randn(1, 1, 256, 256),
        "has_mask_input": torch.tensor([1], dtype=torch.float),
        "orig_im_size": torch.tensor([768, 1024], dtype=torch.float),
    }
    with torch.no_grad():
        torch.onnx.export(
            decoder, tuple(dummy.values()), os.path.join(out, "mobilesam_decoder.onnx"),
            input_names=list(dummy.keys()), output_names=["masks", "iou_predictions", "low_res_masks"],
            dynamic_axes={"point_coords": {1: "num_points"}, "point_labels": {1: "num_points"}},
            opset_version=17, do_constant_folding=True, dynamo=False,
        )
    for f in sorted(os.listdir(out)):
        print(f, os.path.getsize(os.path.join(out, f)))


if __name__ == "__main__":
    main(*sys.argv[1:4])
