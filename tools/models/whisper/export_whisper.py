"""Whisper (openai/whisper-*) for SiliconEar: LiteRT on the CPU with fixed shapes.

Three models (engine "whisper" in the app):
  encoder.tflite  raw audio [1, 480000] float (30 s, 16 kHz) -> hidden states [1, 1500, D]
                  (log-mel features like WhisperFeatureExtractor are part of the model: STFT as a convolution)
  cross.tflite    hidden states -> cross-attention keys and values [L, 2, H, 1500, HD] (once per piece)
  step.tflite     token [1,1], position [1], cache [L, 2, H, T, HD], cross
                  -> next token (argmax over text and <|endoftext|>), most likely language, new cache

Usage (Python with torch, transformers, litert-torch, ai-edge-litert, librosa):
  python export_whisper.py <HF model folder> <output> [export] [check <audio>] [manifest [npu]]
  npu: the manifest expects encoder and cross compiled for Google Tensor G5 (*_bfloat16_Google_Tensor_G5.tflite).
Also writes vocab.txt (tokens in byte-level BPE form) and tokens.json for the manifest.
"""
import json
import os
import sys

import numpy as np
import torch
import torch.nn.functional as F


def _gelu_tanh(x, approximate="none"):
    """GELU in the tanh form, written out by hand.

    The built-in GELU decomposes into `fma`, which the LiteRT converter doesn't know. The exact erf form
    converts, but erf becomes a rational polynomial that loses too much precision in bfloat16 on the
    Tensor TPU (32 encoder layers of it made large-v3-turbo unusable). TANH is a native TPU op and the
    tanh approximation differs from exact GELU by less than 1e-3.
    """
    return 0.5 * x * (1.0 + torch.tanh(0.7978845608028654 * (x + 0.044715 * x * x * x)))


# before the model is created: Transformers stores the function when building the layers
torch.nn.functional.gelu = _gelu_tanh
from transformers import WhisperFeatureExtractor, WhisperForConditionalGeneration  # noqa: E402

SRC, OUT = sys.argv[1], sys.argv[2]
SAMPLES = 480_000  # 30 s
FRAMES = 3000
ENC = 1500
MAX_TOK = 224
NEG = -1e9

os.makedirs(OUT, exist_ok=True)
model = WhisperForConditionalGeneration.from_pretrained(SRC, dtype=torch.float32).eval()
fe = WhisperFeatureExtractor.from_pretrained(SRC)
cfg = model.config
D, L, H = cfg.d_model, cfg.decoder_layers, cfg.decoder_attention_heads
HD = D // H
gen = json.load(open(os.path.join(SRC, "generation_config.json")))
LANGS = gen["lang_to_id"]                          # {"<|en|>": 50259, ...}
LANG_LO, LANG_HI = min(LANGS.values()), max(LANGS.values())
EOT = gen["eos_token_id"]


class Frontend(torch.nn.Module):
    """Log-mel like WhisperFeatureExtractor: Hann 400 (periodic), hop 160, center with reflection, |X|², mel, log10."""

    def __init__(self):
        super().__init__()
        n = torch.arange(400, dtype=torch.float64)
        k = torch.arange(201, dtype=torch.float64)[:, None]
        win = torch.hann_window(400, periodic=True, dtype=torch.float64)
        ang = 2 * np.pi * k * n / 400
        self.register_buffer("re", (torch.cos(ang) * win)[:, None, :].float())   # [201, 1, 400]
        self.register_buffer("im", (-torch.sin(ang) * win)[:, None, :].float())
        self.register_buffer("mel", torch.from_numpy(fe.mel_filters.T).float())  # [80, 201]

    def forward(self, audio):  # [1, 480000]
        x = audio[:, None, :]
        left = torch.flip(x[:, :, 1:201], dims=[2])
        right = torch.flip(x[:, :, -201:-1], dims=[2])
        x = torch.cat([left, x, right], dim=2)               # reflect 200 samples on both sides
        re = F.conv1d(x, self.re, stride=160)                 # [1, 201, 3001]
        im = F.conv1d(x, self.im, stride=160)
        power = (re * re + im * im)[:, :, :FRAMES]            # the last frame is dropped
        mel = torch.matmul(self.mel, power)                   # [1, 80, 3000]
        logm = torch.log10(torch.clamp(mel, min=1e-10))
        logm = torch.maximum(logm, logm.amax(dim=(1, 2), keepdim=True) - 8.0)
        return (logm + 4.0) / 4.0


class Encoder(torch.nn.Module):
    def __init__(self):
        super().__init__()
        self.front = Frontend()
        self.enc = model.model.encoder

    def forward(self, audio):
        return self.enc(input_features=self.front(audio)).last_hidden_state


class Cross(torch.nn.Module):
    def __init__(self):
        super().__init__()
        self.layers = model.model.decoder.layers

    def forward(self, enc):
        out = []
        for l in self.layers:
            a = l.encoder_attn
            k = a.k_proj(enc).view(1, ENC, H, HD).transpose(1, 2)[0]
            v = a.v_proj(enc).view(1, ENC, H, HD).transpose(1, 2)[0]
            out.append(torch.stack([k, v]))
        return torch.stack(out)  # [L, 2, H, 1500, HD]


class Step(torch.nn.Module):
    def __init__(self):
        super().__init__()
        self.dec = model.model.decoder

    def forward(self, token, pos, cache, cross):
        d = self.dec
        idx = torch.arange(MAX_TOK, dtype=torch.int32)
        smask = torch.where(idx < pos, 0.0, NEG)[None].to(torch.float32)
        smask = torch.cat([smask, torch.zeros(1, 1)], dim=1)[:, None, None, :]   # [1,1,1,T+1]
        h = d.embed_tokens(token.long()) + d.embed_positions.weight[pos.long()][None]  # [1,1,D]
        new = []
        for i, l in enumerate(d.layers):
            r = h
            y = l.self_attn_layer_norm(h)
            sa = l.self_attn
            q = sa.q_proj(y).view(1, 1, H, HD).transpose(1, 2)
            k = sa.k_proj(y).view(1, 1, H, HD).transpose(1, 2)
            v = sa.v_proj(y).view(1, 1, H, HD).transpose(1, 2)
            new.append(torch.stack([k[0], v[0]]))
            K = torch.cat([cache[i, 0][None], k], dim=2)
            V = torch.cat([cache[i, 1][None], v], dim=2)
            w = torch.softmax(q @ K.transpose(2, 3) * sa.scaling + smask, dim=-1)
            h = r + sa.out_proj((w @ V).transpose(1, 2).reshape(1, 1, D))
            r = h
            y = l.encoder_attn_layer_norm(h)
            ca = l.encoder_attn
            q = ca.q_proj(y).view(1, 1, H, HD).transpose(1, 2)
            w = torch.softmax(q @ cross[i, 0][None].transpose(2, 3) * ca.scaling, dim=-1)
            h = r + ca.out_proj((w @ cross[i, 1][None]).transpose(1, 2).reshape(1, 1, D))
            r = h
            y = l.final_layer_norm(h)
            h = r + l.fc2(l.activation_fn(l.fc1(y)))
        h = d.layer_norm(h)
        logits = (h @ d.embed_tokens.weight.T)[0, 0]                       # [V]
        nxt = torch.argmax(logits[: EOT + 1])                              # text or <|endoftext|>
        lang = torch.argmax(logits[LANG_LO: LANG_HI + 1]) + LANG_LO        # language detection
        kv = torch.stack(new)                                              # [L,2,H,1,HD]
        hot = (idx == pos).to(torch.float32)[None, None, None, :, None]
        new_cache = cache * (1 - hot) + kv * hot
        return nxt.to(torch.int32)[None], lang.to(torch.int32)[None], new_cache


enc_m, cross_m, step_m = Encoder().eval(), Cross().eval(), Step().eval()


def pad(audio):
    a = np.zeros(SAMPLES, dtype=np.float32)
    a[: min(len(audio), SAMPLES)] = audio[:SAMPLES]
    return a


def decode(run_enc, run_cross, run_step, audio, lang):
    """Greedy transcription through the three parts (like the app). lang=None -> detect the language."""
    sot, transcribe, notimestamps = gen["decoder_start_token_id"], gen["task_to_id"]["transcribe"], gen["no_timestamps_token_id"]
    enc = run_enc(pad(audio)[None])
    cross = run_cross(enc)
    cache = np.zeros((L, 2, H, MAX_TOK, HD), dtype=np.float32)
    nxt, detected, cache = run_step(np.array([[sot]], np.int32), np.array([0], np.int32), cache, cross)
    lang_id = LANGS[f"<|{lang}|>"] if lang else int(detected[0])
    prompt = [sot, lang_id, transcribe, notimestamps]
    pos, tok = 1, None
    for t in prompt[1:]:
        tok, _, cache = run_step(np.array([[t]], np.int32), np.array([pos], np.int32), cache, cross)
        pos += 1
    out = []
    t = int(tok[0])
    while t != EOT and pos < MAX_TOK:
        out.append(t)
        tok, _, cache = run_step(np.array([[t]], np.int32), np.array([pos], np.int32), cache, cross)
        t = int(tok[0])
        pos += 1
    return lang_id, out


def torch_runner():
    def run_enc(a):
        with torch.no_grad():
            return enc_m(torch.from_numpy(a)).numpy()

    def run_cross(e):
        with torch.no_grad():
            return cross_m(torch.from_numpy(e)).numpy()

    def run_step(t, p, c, x):
        with torch.no_grad():
            return [o.numpy() for o in step_m(torch.from_numpy(t), torch.from_numpy(p), torch.from_numpy(c), torch.from_numpy(x))]

    return run_enc, run_cross, run_step


def tflite_runner():
    from ai_edge_litert.interpreter import Interpreter

    def load(name):
        it = Interpreter(model_path=os.path.join(OUT, name))
        it.allocate_tensors()
        return it.get_signature_runner()

    e, c, s = load("encoder.tflite"), load("cross.tflite"), load("step.tflite")
    first = lambda r: list(r.values())[0]

    def run_step(t, p, cache, x):
        r = s(args_0=t, args_1=p, args_2=cache, args_3=x)
        outs = [r[k] for k in sorted(r)]  # output_0 next token, output_1 language, output_2 cache
        return outs

    return (lambda a: first(e(args_0=a))), (lambda x: first(c(args_0=x))), run_step


def check(path):
    import librosa
    from transformers import WhisperTokenizer
    tok = WhisperTokenizer.from_pretrained(SRC)
    audio, _ = librosa.load(path, sr=16000)
    # 1) features: our Frontend vs WhisperFeatureExtractor
    ref = fe(pad(audio), sampling_rate=16000, return_tensors="np").input_features
    with torch.no_grad():
        ours = Frontend()(torch.from_numpy(pad(audio)[None])).numpy()
    print("log-mel max difference:", float(np.abs(ours - ref).max()))
    # 2) transcription with HF generate
    with torch.no_grad():
        ids = model.generate(torch.from_numpy(ref), language="sk", task="transcribe")[0].tolist()
    print("HF        :", tok.decode(ids, skip_special_tokens=True))
    # 3) our parts in PyTorch and in LiteRT
    for name, runner in [("PyTorch", torch_runner()), ("LiteRT", tflite_runner() if os.path.exists(os.path.join(OUT, "step.tflite")) else None)]:
        if runner is None:
            continue
        lang, out = decode(*runner, audio, "sk")
        print(f"{name:10}:", tok.decode(out))
        lang, out = decode(*runner, audio, None)
        print(f"{name:10}: language {tok.convert_ids_to_tokens(lang)} ->", tok.decode(out))


def export():
    import litert_torch
    a = torch.zeros(1, SAMPLES)
    litert_torch.convert(enc_m, (a,)).export(os.path.join(OUT, "encoder.tflite"))
    e = torch.randn(1, ENC, D)
    litert_torch.convert(cross_m, (e,)).export(os.path.join(OUT, "cross.tflite"))
    ss = (torch.zeros(1, 1, dtype=torch.int32), torch.zeros(1, dtype=torch.int32),
          torch.zeros(L, 2, H, MAX_TOK, HD), torch.randn(L, 2, H, ENC, HD))
    litert_torch.convert(step_m, ss).export(os.path.join(OUT, "step.tflite"))
    # vocabulary: tokens in byte-level BPE form (no newline characters), one per line, by id
    t = json.load(open(os.path.join(SRC, "tokenizer.json"), encoding="utf-8"))
    vocab = dict(t["model"]["vocab"])
    for a in t.get("added_tokens", []):
        vocab[a["content"]] = a["id"]
    pieces = [""] * (max(vocab.values()) + 1)
    for p, i in vocab.items():
        pieces[i] = p
    assert not any("\n" in p for p in pieces)
    open(os.path.join(OUT, "vocab.txt"), "w", encoding="utf-8").write("\n".join(pieces))
    langs = {k.strip("<|>"): v for k, v in LANGS.items()}
    json.dump({"languages": langs, "sot": gen["decoder_start_token_id"], "transcribe": gen["task_to_id"]["transcribe"],
               "translate": gen["task_to_id"]["translate"], "notimestamps": gen["no_timestamps_token_id"], "eot": EOT,
               "maxTokens": MAX_TOK}, open(os.path.join(OUT, "tokens.json"), "w"), indent=1)
    print("done:", sorted(os.listdir(OUT)))


def manifest():
    """model.json for SiliconEar (files with size and SHA-256, languages, engine settings)."""
    import hashlib
    size = os.path.basename(os.path.normpath(SRC)).replace("whisper-", "")
    tokens = json.load(open(os.path.join(OUT, "tokens.json")))
    # npu: encoder and cross-attention compiled for the Google Tensor G5 TPU, the small decoder step on the CPU
    npu = "npu" in sys.argv[3:]
    compiled = lambda n: n.replace(".tflite", "_bfloat16_Google_Tensor_G5.tflite") if npu else n
    files = []
    for role, name, acc in [("encoder", compiled("encoder.tflite"), "npu" if npu else "cpu"),
                            ("cross", compiled("cross.tflite"), "npu" if npu else "cpu"),
                            ("step", "step.tflite", "cpu"), ("vocab", "vocab.txt", None)]:
        path = os.path.join(OUT, name)
        h = hashlib.sha256(open(path, "rb").read()).hexdigest()
        f = {"role": role, "name": name, "size": os.path.getsize(path), "sha256": h}
        if acc and npu:
            f["accelerator"] = acc
        files.append(f)
    # turbo has a pruned decoder that wasn't trained for the translate task: offer transcription only
    translate = "turbo" not in size
    m = {
        "format": 1,
        "id": f"whisper-{size}-" + ("g5" if npu else "cpu"),
        "name": f"OpenAI Whisper {size}",
        "description": {
            "en": "Transcription of 99 languages, recognizes the language itself"
                  + (", translation into English" if translate else "")
                  + (". Encoder on the TPU, decoder on the CPU." if npu else ". Runs on the CPU of any phone."),
            "sk": "Prepis 99 jazykov, jazyk rozpozná sám"
                  + (", preklad do angličtiny" if translate else "")
                  + (". Enkóder na TPU, dekodér na CPU." if npu else ". Beží na CPU ľubovoľného telefónu."),
        },
        "version": "1.0.0",
        "engine": "whisper",
        "accelerator": "npu" if npu else "cpu",
        "soc": ["Tensor G5"] if npu else [],
        "runtime": "litert-2.3.0",
        "license": "MIT",
        "attribution": f"OpenAI Whisper {size} (openai/whisper-{size}), MIT",
        "sampleRate": 16000,
        "maxSamples": SAMPLES,
        "minPieceSamples": 20 * 16000,  # the full 30 s window is always processed: cut as late as possible
        "languageMode": "optional",
        "files": files,
        "languages": tokens["languages"],
        "translation": {"into": ["en"]} if translate else {},
        "whisper": {k: tokens[k] for k in ["sot", "transcribe", "translate", "notimestamps", "eot", "maxTokens"]}
                   | {"layers": L, "heads": H, "headDim": HD},
    }
    json.dump(m, open(os.path.join(OUT, "model.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=2)
    print("model.json:", m["id"])


if __name__ == "__main__":
    if "export" in sys.argv[3:]:
        export()
    if "manifest" in sys.argv[3:]:
        manifest()
    if "check" in sys.argv[3:]:
        check(sys.argv[sys.argv.index("check") + 1])
