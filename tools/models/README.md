# Rebuilding the models

The published models are on Hugging Face ([lucky-pirates/SiliconEar](https://huggingface.co/lucky-pirates/SiliconEar));
the app downloads them from there. This folder is only needed to build a model again (a new model version, other
settings, a new LiteRT or SDK).

## Environment

Linux (WSL works), Python 3.12 in a virtual environment. The versions the published models were built with:

```
torch==2.14.1+cpu  transformers==5.24.1  litert-torch==0.10.0  litert-converter==0.5.0
ai-edge-litert==2.3.0  ai-edge-litert-sdk-google-tensor==2.3.0  ai-edge-quantizer==0.10.1
tensorflow_cpu==2.21.0  torchao==0.18.0  huggingface_hub==2.5.0  librosa
```

`ai-edge-litert-sdk-google-tensor` compiles for the TPU and needs the Google Tensor SDK (available after
registration; it may not be redistributed, and its license does not allow publishing Tensor performance
measurements).

Sources (download with `hf download <id> --local-dir <folder>`): `nvidia/canary-1b-v2`,
`nvidia/parakeet-tdt-0.6b-v3`, `openai/whisper-large-v3-turbo`, `openai/whisper-base`. Together about 8 GB;
a build needs another 10–20 GB for intermediate files.

## Models

| Package | Script | Notes |
|---|---|---|
| `whisper-base-cpu` | `whisper/export_whisper.py` | CPU only |
| `whisper-large-v3-turbo-g5` | `whisper/export_whisper.py` | encoder compiled for the TPU (bfloat16); exported with tanh GELU (the erf form loses too much precision in bfloat16) |
| `parakeet-tdt-0.6b-v3-g5` | `parakeet/export_parakeet.py` | encoder compiled for the TPU (bfloat16), decoder and joint on the CPU |
| `canary-1b-v2-g5` | not in this repository | float LiteRT export (encoder with mask, cross, prefill, step) compiled for the TPU (bfloat16) |
| `canary-1b-v2-cpu`, `canary-1b-v2-cpu-fp16` | `canary/quantize_cpu.py` | the float Canary models before compilation, quantized to int8 or cast to float16 |

Each script writes `model.json` (files with size and SHA-256). Before publishing, check the model in the
debug build (see Debugging in the main README) and compare its text with the original model on a PC.

## Publishing

```
HF_HUB_DISABLE_XET=1 python publish_hf.py <package folder>     # verifies and uploads one package
python publish_hf.py --reindex-dry-run                          # index.json and the card from */model.json
python publish_hf.py --reindex
```

`HF_HUB_DISABLE_XET=1` avoids hanging uploads of large files over a slow network (WSL); a failed upload can
simply be run again.
