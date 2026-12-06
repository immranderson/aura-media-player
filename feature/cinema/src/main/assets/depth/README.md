# Movie depth models

ZipDepth is the primary relative-inverse-depth estimator. This is a TensorFlow Lite
conversion of the authors' NPU-compatible Base checkpoint at source revision
`91f3fd21e131641f51e8d35736d1958350180e3a`, under `ZIPDEPTH-LICENSE`.

- [Official source and checkpoint](https://github.com/fabiotosi92/ZipDepth)
- Export with `scripts/export.py --ckpt checkpoints/zipdepth_base_npu.pth --format onnx --height 192 --width 320 --npu --output zipdepth-320x192.onnx`.
- Convert with onnx2tf 1.28.2 and TensorFlow 2.19.1. Export the resulting SavedModel with `tf.lite.Optimize.DEFAULT`, `converter.target_spec.supported_types = [tf.float16]`, and `converter.target_spec._experimental_supported_accumulation_type = tf.float16` to let XNNPACK use FP16 arithmetic on compatible CPUs. Keep float32 input and output. The RGB tensor is NHWC in [0, 1]. Higher output values represent nearer surfaces.
- SHA-256 for `zipdepth-320x192-fp16.tflite` is `4964acd450f4b24950cd1dfd8f05ccadaad2b9070f7ba0a43e2fb6973be041bc`.

ZipDepth Fast uses the same source checkpoint and image dimensions, with
dynamically quantized 8-bit weights. Export it with onnx2tf's `-odrqt` option.
The 6.27 MB asset retains float input and output. Its SHA-256 is
`0f963ee8c48c37bea138584b2d8c07ee14c56d2593f1e16215d7e779981fcab6`.

MiDaS is an alternate model in the depth selector and a fallback if ZipDepth
cannot initialize. This is Qualcomm AI Hub's quantized MiDaS V2 Small TFLite
export, release 0.68.0. Its license is in this directory.

- [Release package](https://qaihub-public-assets.s3.us-west-2.amazonaws.com/qai-hub-models/models/midas/releases/v0.68.0/midas-tflite-w8a8.zip)
- [Source model](https://github.com/isl-org/MiDaS)
- SHA-256 for `midas-v2-small-w8a8.tflite` is `b6192fd0e858fee9438f490f0226e69eea88b844e81ee6a573e0a0660d7a4d39`.
