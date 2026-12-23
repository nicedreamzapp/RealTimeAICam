# Look embedder (Object Detection's "same thing?" check)

`app/src/main/assets/look_embedder.tflite` = torchvision MobileNetV3-Small ImageNet features (BSD-3-Clause),
classifier cut, average-pooled to 576, unit length; 160 px RGB 0..1 NCHW input.

    python export_embed.py      # -> look_embedder_fp32.tflite (litert-torch 0.12, torch 2.16, torchvision 0.29)
    python quant.py             # -> look_embedder_w8.tflite (dynamic int8 weights), copied into assets
    python pick_threshold.py look_embedder_w8.tflite <folder of real crops>

The crop is area-averaged to 160 x 160 (area.py, the same arithmetic as LookEmbedder.areaResize) and its
brightness and contrast evened out (mean 0.45, spread 0.22) before the model. Threshold 0.20 (Look.SAME_EMBEDDING)
from 220 YOLOE outline crops of the 12/19 photo set: 88% of same-thing pairs (exposure x0.65/x1.4, contrast,
white balance, 8% shift, zoom, half resolution) kept, 0.9% of 1,001 same-colour different pairs wrongly kept.
