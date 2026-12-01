"""CPU variants of Canary 1B v2 for SiliconEar: the float LiteRT models (before TPU compilation) with smaller weights.

  int8     ai-edge-quantizer recipe dynamic_wi8_afp32 (int8 weights, float activations): about 1/4 of the size
  float16  float_casting to 16-bit weights; the CPU expands them to float32 when loading (more memory)

Run it for each of the four models of the package (encoder with mask, cross, prefill, step) and put the results
next to mel_filters.bin and vocab.txt of the TPU package, with a model.json that has "accelerator": "cpu".

Usage (Python with ai-edge-quantizer):
  python quantize_cpu.py int8|float16 <input.tflite> <output.tflite>
"""
import os
import sys
import time
import warnings

warnings.filterwarnings("ignore")
from ai_edge_quantizer import qtyping, quantizer, recipe  # noqa: E402

mode, src, dst = sys.argv[1], sys.argv[2], sys.argv[3]
t = time.time()
q = quantizer.Quantizer(src)
if mode == "int8":
    q.load_quantization_recipe(recipe.dynamic_wi8_afp32())
elif mode == "float16":
    q.update_quantization_recipe(
        regex=".*", operation_name="*", algorithm_key="float_casting",
        op_config=qtyping.OpQuantizationConfig(
            weight_tensor_config=qtyping.TensorQuantizationConfig(num_bits=16, dtype=qtyping.TensorDataType.FLOAT),
            compute_precision=qtyping.ComputePrecision.FLOAT, explicit_dequantize=True))
else:
    sys.exit(f"unknown mode {mode}: int8 or float16")
q.quantize().export_model(dst, overwrite=True)
print(f"{os.path.basename(src)} {os.path.getsize(src) / 1e6:.0f} MB -> {os.path.getsize(dst) / 1e6:.0f} MB "
      f"in {time.time() - t:.0f} s")
