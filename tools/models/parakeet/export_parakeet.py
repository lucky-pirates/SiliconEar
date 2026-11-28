"""Parakeet TDT (nvidia/parakeet-tdt-0.6b-v3) for SiliconEar: encoder on the TPU, decoder and joint on the CPU.

Models (engine "parakeet-tdt" in the app):
  encoder.tflite  log-mel [1, 1000, 128] (10 s) + mask [1, 1000] -> encoder projection [1, 125, 640]
                  (compiled for the TPU with the Google Tensor SDK, see README)
  decoder.tflite  token [1,1], state [2, L, 1, 640] -> [640 + 2·L·640]: output, then the new state   (CPU)
  joint.tflite    encoder frame [1,640], decoder output [1,640] -> [token, duration index]   (CPU)

Usage (Python with torch, transformers, litert-torch, ai-edge-litert, librosa):
  python export_parakeet.py <HF model folder> <output> [export [encoder]] [check <audio>] [manifest [encoder file]]
"""
import json
import os
import sys

import numpy as np
import torch
from transformers import ParakeetFeatureExtractor, ParakeetForTDT

SRC, OUT = sys.argv[1], sys.argv[2]
FRAMES = 1000   # 10 s in 10 ms frames
ENC = 125       # after 8× subsampling
os.makedirs(OUT, exist_ok=True)

model = ParakeetForTDT.from_pretrained(SRC, dtype=torch.float32).eval()
fe = ParakeetFeatureExtractor.from_pretrained(SRC)
cfg = model.config
VOCAB = cfg.vocab_size            # 8193 (including blank)
BLANK = cfg.blank_token_id        # 8192
DURATIONS = list(cfg.durations)   # [0, 1, 2, 3, 4]
HID = cfg.decoder_hidden_size     # 640
LAYERS = model.decoder.lstm.num_layers
MAX_SYMBOLS = 10                  # at most this many tokens per frame (guards against loops)


class Encoder(torch.nn.Module):
    def __init__(self):
        super().__init__()
        self.enc = model.encoder
        self.proj = model.encoder_projector

    def forward(self, features, mask):
        h = self.enc(input_features=features, attention_mask=mask).last_hidden_state
        return self.proj(h)


class Decoder(torch.nn.Module):
    """One step of the prediction network (LSTM) for the last emitted token.

    The state (h, c) is one tensor [2, L, 1, H] and the output one vector [H + 2·L·H] = network output,
    then the new state: the order of outputs in LiteRT doesn't matter.
    """

    def __init__(self):
        super().__init__()
        self.d = model.decoder

    def forward(self, token, state):
        e = self.d.embedding(token.long())                     # [1,1,640]
        out, (h2, c2) = self.d.lstm(e, (state[0], state[1]))
        o = self.d.decoder_projector(out)[0, 0]                # [640]
        return torch.cat([o, h2.reshape(-1), c2.reshape(-1)])


class Joint(torch.nn.Module):
    def __init__(self):
        super().__init__()
        self.j = model.joint

    def forward(self, enc_t, dec):
        logits = self.j.head(self.j.activation(enc_t + dec))[0]  # [VOCAB + len(DURATIONS)]
        tok = torch.argmax(logits[:VOCAB])
        dur = torch.argmax(logits[VOCAB:])
        return torch.stack([tok, dur]).to(torch.int32)          # [token, duration index]


enc_m, dec_m, joint_m = Encoder().eval(), Decoder().eval(), Joint().eval()


def features(audio):
    """Log-mel into fixed 1000 frames + mask of valid frames (like the app: LogMel.kt)."""
    f = fe(audio, sampling_rate=16000, return_tensors="np", return_attention_mask=True)
    x = f.input_features[0][:FRAMES]
    m = f.attention_mask[0][:FRAMES]
    feats = np.zeros((1, FRAMES, x.shape[1]), np.float32)
    mask = np.zeros((1, FRAMES), np.int32)
    feats[0, : len(x)] = x
    mask[0, : len(m)] = m
    return feats, mask


def decode(run_enc, run_dec, run_joint, audio):
    """Greedy TDT like ParakeetTDTGenerationMixin: blank advances at least 1 frame, otherwise by the predicted duration."""
    feats, mask = features(audio)
    enc = run_enc(feats, mask)[0]                          # [125, 640]
    valid = int(np.ceil(mask.sum() / 8))                   # valid frames after subsampling
    valid = min(ENC, max(1, valid))
    state = np.zeros((2, LAYERS, 1, HID), np.float32)

    def step(token, state):
        v = run_dec(np.array([[token]], np.int32), state)
        return v[:HID][None], v[HID:].reshape(2, LAYERS, 1, HID)

    dec, state = step(BLANK, state)
    out, t, symbols = [], 0, 0
    while t < valid:
        td = run_joint(enc[t][None], dec)
        tok, dur = int(td[0]), DURATIONS[int(td[1])]
        if tok == BLANK:
            t += max(1, dur)
            symbols = 0
            continue
        out.append(tok)
        dec, state = step(tok, state)
        symbols += 1
        if dur == 0 and symbols >= MAX_SYMBOLS:
            dur = 1
        if dur > 0:
            symbols = 0
        t += dur
    return out


def torch_runner():
    def run_enc(f, m):
        with torch.no_grad():
            return enc_m(torch.from_numpy(f), torch.from_numpy(m)).numpy()

    def run_dec(t, s):
        with torch.no_grad():
            return dec_m(torch.from_numpy(t), torch.from_numpy(s)).numpy()

    def run_joint(e, d):
        with torch.no_grad():
            return joint_m(torch.from_numpy(e), torch.from_numpy(d)).numpy()

    return run_enc, run_dec, run_joint


def tflite_runner():
    from ai_edge_litert.interpreter import Interpreter

    def load(name):
        it = Interpreter(model_path=os.path.join(OUT, name))
        it.allocate_tensors()
        return it.get_signature_runner()

    e, d, j = load("encoder.tflite"), load("decoder.tflite"), load("joint.tflite")
    one = lambda r: list(r.values())[0]
    return ((lambda f, m: one(e(args_0=f, args_1=m))),
            (lambda t, s: one(d(args_0=t, args_1=s))),
            (lambda en, de: one(j(args_0=en, args_1=de))))


def pieces():
    t = json.load(open(os.path.join(SRC, "tokenizer.json"), encoding="utf-8"))
    vocab = dict(t["model"]["vocab"]) if isinstance(t["model"]["vocab"], dict) else {p: i for i, (p, _) in enumerate(t["model"]["vocab"])}
    for a in t.get("added_tokens", []):
        vocab[a["content"]] = a["id"]
    out = [""] * VOCAB
    for p, i in vocab.items():
        if i < VOCAB:
            out[i] = p.replace("\n", " ")
    return out


def text(ids, vocab):
    return "".join(vocab[i] for i in ids).replace("▁", " ").strip()


def check(path):
    import librosa
    audio, _ = librosa.load(path, sr=16000)
    audio = audio[: FRAMES * 160]
    vocab = pieces()
    f = fe(audio, sampling_rate=16000, return_tensors="pt", return_attention_mask=True)
    with torch.no_grad():
        ref = model.generate(input_features=f.input_features, attention_mask=f.attention_mask)
    seq = ref.sequences[0].tolist() if hasattr(ref, "sequences") else ref[0].tolist()
    print("HF        :", text([i for i in seq if i < BLANK], vocab))
    print("PyTorch   :", text(decode(*torch_runner(), audio), vocab))
    if os.path.exists(os.path.join(OUT, "joint.tflite")):
        print("LiteRT CPU:", text(decode(*tflite_runner(), audio), vocab))


def export(parts):
    import litert_torch
    if "encoder" in parts:
        f = torch.randn(1, FRAMES, 128)
        m = torch.ones(1, FRAMES, dtype=torch.int32)
        m[0, FRAMES * 7 // 10:] = 0
        litert_torch.convert(enc_m, (f, m)).export(os.path.join(OUT, "encoder.tflite"))
    st = torch.zeros(2, LAYERS, 1, HID)
    litert_torch.convert(dec_m, (torch.zeros(1, 1, dtype=torch.int32), st)).export(os.path.join(OUT, "decoder.tflite"))
    litert_torch.convert(joint_m, (torch.randn(1, HID), torch.randn(1, HID))).export(os.path.join(OUT, "joint.tflite"))
    open(os.path.join(OUT, "vocab.txt"), "w", encoding="utf-8").write("\n".join(pieces()))
    np.asarray(fe.mel_filters if hasattr(fe, "mel_filters") else [], dtype=np.float32).tofile(os.path.join(OUT, "mel_filters.bin"))
    print("done:", sorted(os.listdir(OUT)))


def manifest(encoder_file):
    import hashlib
    langs = ["bg", "hr", "cs", "da", "nl", "en", "et", "fi", "fr", "de", "el", "hu", "it", "lv", "lt", "mt", "pl",
             "pt", "ro", "ru", "sk", "sl", "es", "sv", "uk"]
    files = []
    for role, name in [("encoder", encoder_file), ("decoder", "decoder.tflite"), ("joint", "joint.tflite"),
                       ("vocab", "vocab.txt"), ("mel", "mel_filters.bin")]:
        p = os.path.join(OUT, name)
        files.append({"role": role, "name": name, "size": os.path.getsize(p), "sha256": hashlib.sha256(open(p, "rb").read()).hexdigest()})
    m = {
        "format": 1,
        "id": "parakeet-tdt-0.6b-v3-g5",
        "name": "NVIDIA Parakeet TDT 0.6B v3",
        "description": {
            "en": "Fast transcription of 25 European languages with punctuation; recognizes the language itself. Encoder on the TPU.",
            "sk": "Rýchly prepis 25 európskych jazykov s interpunkciou, jazyk rozpozná sám. Enkóder na TPU.",
        },
        "version": "1.0.0",
        "engine": "parakeet-tdt",
        "accelerator": "npu",
        "soc": ["Tensor G5"],
        "runtime": "litert-2.3.0",
        "license": "CC-BY-4.0",
        "attribution": "NVIDIA Parakeet TDT 0.6B v3 (nvidia/parakeet-tdt-0.6b-v3), CC-BY-4.0",
        "sampleRate": 16000,
        "maxSamples": 159840,
        "languageMode": "auto",
        "files": files,
        "languages": {l: 0 for l in langs},
        "parakeet": {"blank": BLANK, "durations": DURATIONS, "layers": LAYERS, "hidden": HID, "frames": FRAMES,
                     "encoderPositions": ENC, "maxSymbols": MAX_SYMBOLS},
    }
    json.dump(m, open(os.path.join(OUT, "model.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=2)
    print("model.json:", m["id"])


if __name__ == "__main__":
    args = sys.argv[3:]
    if "export" in args:
        export(["encoder", "decoder"] if "encoder" in args else ["decoder"])
    if "check" in args:
        check(args[args.index("check") + 1])
    if "manifest" in args:
        manifest(args[args.index("manifest") + 1] if len(args) > args.index("manifest") + 1 else "encoder.tflite")
