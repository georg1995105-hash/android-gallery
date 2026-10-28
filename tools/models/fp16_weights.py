"""
Веса ONNX в половинной точности при расчёте в полной: каждый крупный float32-инициализатор хранится как float16,
за ним — узел Cast в float32 с прежним именем. ONNX Runtime сворачивает эти Cast при создании сессии, дальше
модель считает в float32 как раньше; отличие только в округлении весов до 16 бит. Файл вдвое меньше.

Запуск: python fp16_weights.py <вход.onnx> <выход.onnx>
"""
import sys

import numpy as np
import onnx
from onnx import helper, numpy_helper

MIN_ELEMENTS = 1024


def convert(src, dst):
    model = onnx.load(src)
    g = model.graph
    keep, casts = [], []
    for init in g.initializer:
        arr = numpy_helper.to_array(init) if init.data_type == onnx.TensorProto.FLOAT else None
        # Веса вне диапазона float16 остаются float32.
        if arr is not None and arr.size >= MIN_ELEMENTS and float(np.abs(arr).max()) < 65000:
            half = numpy_helper.from_array(arr.astype(np.float16), init.name + "__fp16")
            keep.append(half)
            casts.append(helper.make_node("Cast", [half.name], [init.name], to=onnx.TensorProto.FLOAT,
                                          name=init.name + "__cast"))
        else:
            keep.append(init)
    del g.initializer[:]
    g.initializer.extend(keep)
    nodes = list(g.node)
    del g.node[:]
    g.node.extend(casts + nodes)
    onnx.checker.check_model(model, full_check=False)
    onnx.save(model, dst)
    print(src, "->", dst, len(casts), "весов в float16")


if __name__ == "__main__":
    convert(sys.argv[1], sys.argv[2])
