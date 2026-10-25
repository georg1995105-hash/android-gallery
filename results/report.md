| Модель | Файл, МБ | Пик RSS, МБ | Прирост RSS, МБ | 1-й запуск, с | 4 потока, с | 1 поток, с |
|---|---|---|---|---|---|---|
| carve_lama | ошибка | | | | | |
| carve_lama_fp32 | 208.0 | 911.2 | 879.6 | 8.517 | 8.853 | 6.802 |
| carve_lama_fp32_int8dyn | 61.9 | 1417.5 | 1385.9 | 8.415 | 8.225 | 5.63 |
| migan_pipeline_v2 | 28.1 | 889.3 | 857.7 | 1.276 | 1.234 | 0.886 |
| opencv_lama | 92.6 | 827.0 | 795.4 | 9.158 | 8.792 | 6.758 |

```json
[
 {
  "model": "carve_lama",
  "error": " match expected pattern of [0-9a-f]+:[0-9a-f]+:[0-9a-f]+[.][0-9a-f]+\u001b[m\nTraceback (most recent call last):\n  File \"/home/runner/work/android-gallery/android-gallery/tools/inpaint-eval/eval.py\", line 200, in <module>\n    child(*sys.argv[2:6])\n  File \"/home/runner/work/android-gallery/android-gallery/tools/inpaint-eval/eval.py\", line 124, in child\n    m4 = Model(model_name, path, 4)\n         ^^^^^^^^^^^^^^^^^^^^^^^^^^\n  File \"/home/runner/work/android-gallery/android-gallery/tools/inpaint-eval/eval.py\", line 63, in __init__\n    self.sess = ort.InferenceSession(path, opts, providers=[\"CPUExecutionProvider\"])\n                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^\n  File \"/opt/hostedtoolcache/Python/3.12.15/x64/lib/python3.12/site-packages/onnxruntime/capi/onnxruntime_inference_collection.py\", line 683, in __init__\n    self._create_inference_session(providers, provider_options, disabled_optimizers)\n  File \"/opt/hostedtoolcache/Python/3.12.15/x64/lib/python3.12/site-packages/onnxruntime/capi/onnxruntime_inference_collection.py\", line 789, in _create_inference_session\n    sess.initialize_session(providers, provider_options, disabled_optimizers)\nonnxruntime.capi.onnxruntime_pybind11_state.Fail: [ONNXRuntimeError] : 1 : FAIL : Node (_inlfunc_saicinpainting_training_modules_ffc_FourierUnit_getattr_L__self___model_generator_model___5___conv1_ffc_convg2g_fu_1_DFT_20) Op (DFT) [ShapeInferenceError] one-sided DFT requires real input (last dimension must be 1)\n"
 },
 {
  "model": "carve_lama_fp32",
  "io": {
   "inputs": [
    [
     "image",
     [
      "batch",
      3,
      512,
      512
     ],
     "tensor(float)"
    ],
    [
     "mask",
     [
      "batch",
      1,
      512,
      512
     ],
     "tensor(float)"
    ]
   ],
   "outputs": [
    [
     "output",
     [
      "batch",
      3,
      512,
      512
     ],
     "tensor(float)"
    ]
   ]
  },
  "first_run_s": 8.517,
  "warm_4threads_s": 8.853,
  "warm_1thread_s": 6.802,
  "peak_rss_mb": 911.2,
  "rss_over_baseline_mb": 879.6,
  "file_mb": 208.0
 },
 {
  "model": "carve_lama_fp32_int8dyn",
  "io": {
   "inputs": [
    [
     "image",
     [
      "batch",
      3,
      512,
      512
     ],
     "tensor(float)"
    ],
    [
     "mask",
     [
      "batch",
      1,
      512,
      512
     ],
     "tensor(float)"
    ]
   ],
   "outputs": [
    [
     "output",
     [
      "batch",
      3,
      512,
      512
     ],
     "tensor(float)"
    ]
   ]
  },
  "first_run_s": 8.415,
  "warm_4threads_s": 8.225,
  "warm_1thread_s": 5.63,
  "peak_rss_mb": 1417.5,
  "rss_over_baseline_mb": 1385.9,
  "file_mb": 61.9
 },
 {
  "model": "migan_pipeline_v2",
  "io": {
   "inputs": [
    [
     "image",
     [
      "batch_size",
      3,
      "height",
      "width"
     ],
     "tensor(uint8)"
    ],
    [
     "mask",
     [
      "batch_size",
      1,
      "height",
      "width"
     ],
     "tensor(uint8)"
    ]
   ],
   "outputs": [
    [
     "result",
     [
      "ScatterNDresult_dim_0",
      3,
      "ScatterNDresult_dim_2",
      "ScatterNDresult_dim_3"
     ],
     "tensor(uint8)"
    ]
   ]
  },
  "first_run_s": 1.276,
  "warm_4threads_s": 1.234,
  "warm_1thread_s": 0.886,
  "peak_rss_mb": 889.3,
  "rss_over_baseline_mb": 857.7,
  "file_mb": 28.1
 },
 {
  "model": "opencv_lama",
  "io": {
   "inputs": [
    [
     "image",
     [
      "batch",
      3,
      512,
      512
     ],
     "tensor(float)"
    ],
    [
     "mask",
     [
      "batch",
      1,
      512,
      512
     ],
     "tensor(float)"
    ]
   ],
   "outputs": [
    [
     "output",
     [
      "batch",
      3,
      512,
      512
     ],
     "tensor(float)"
    ]
   ]
  },
  "first_run_s": 9.158,
  "warm_4threads_s": 8.792,
  "warm_1thread_s": 6.758,
  "peak_rss_mb": 827.0,
  "rss_over_baseline_mb": 795.4,
  "file_mb": 92.6
 }
]
```
