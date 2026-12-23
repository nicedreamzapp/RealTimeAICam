from litert_quantizer import quantizer, recipe
qt = quantizer.Quantizer(open("look_embedder_fp32.tflite","rb").read())
qt.load_quantization_recipe(recipe.dynamic_wi8_afp32())
qt.quantize().export_model("look_embedder_w8.tflite", overwrite=True)
