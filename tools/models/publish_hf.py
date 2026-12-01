"""Uploads SiliconEar models to the Hugging Face Hub (a model repository).

Each folder must contain model.json and all files it lists (size and SHA-256 are verified
before uploading). The model is uploaded to <id>/, index.json at the repository root is added to or
updated from all model.json files in the repository, and README.md (the repository card) is generated with the models' licenses and attribution.

Login (once):   hf auth login          (a token with write access)
Usage:          python publish_hf.py <folder> [<folder> ...] [--repo lucky-pirates/SiliconEar] [--dry-run]
                python publish_hf.py --reindex          (rebuild index.json and README.md only)
"""
import argparse
import hashlib
import json
import os
import sys
import tempfile

from huggingface_hub import HfApi, hf_hub_download

p = argparse.ArgumentParser()
p.add_argument("folders", nargs="*")
p.add_argument("--reindex", action="store_true", help="only rebuild index.json and the card from the repository")
p.add_argument("--reindex-dry-run", action="store_true", help="print the card without uploading anything")
p.add_argument("--repo", default="lucky-pirates/SiliconEar")
p.add_argument("--dry-run", action="store_true")
a = p.parse_args()
api = HfApi()


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


manifests = []
for folder in a.folders:
    m = json.load(open(os.path.join(folder, "model.json"), encoding="utf-8"))
    for f in m["files"]:
        path = os.path.join(folder, f["name"])
        if not os.path.isfile(path):
            sys.exit(f"{m['id']}: missing {f['name']}")
        if os.path.getsize(path) != f["size"]:
            sys.exit(f"{m['id']}: {f['name']} is {os.path.getsize(path)} B, manifest says {f['size']} B")
        if sha256(path) != f["sha256"]:
            sys.exit(f"{m['id']}: {f['name']} – checksum doesn't match the manifest")
    print(f"verified: {m['id']} ({sum(f['size'] for f in m['files']) / 1e9:.2f} GB, {len(m['files'])} files)")
    manifests.append((folder, m))

if not manifests and not (a.reindex or a.reindex_dry_run):
    sys.exit("no model folders given (use --reindex to rebuild only the index and card)")
if a.dry_run:
    sys.exit(0)

if manifests:
    api.create_repo(a.repo, repo_type="model", exist_ok=True)

for folder, m in manifests:
    allow = [f["name"] for f in m["files"]] + ["model.json"]
    print(f"uploading {m['id']} …")
    api.upload_folder(folder_path=folder, path_in_repo=m["id"], repo_id=a.repo, repo_type="model",
                      allow_patterns=allow, commit_message=f"{m['id']} {m['version']}")

# index.json and the card are rebuilt from the manifests in the repository, so an upload that stopped
# halfway (or --reindex) leaves no model out.
models = []
files = set(api.list_repo_files(a.repo, repo_type="model"))
for path in sorted(f for f in files if f.count("/") == 1 and f.endswith("/model.json")):
    m = json.load(open(hf_hub_download(a.repo, path, repo_type="model", force_download=True), encoding="utf-8"))
    missing = [f["name"] for f in m["files"] if f"{m['id']}/{f['name']}" not in files]
    if missing:
        print(f"skipping {m['id']}: missing in the repository: {', '.join(missing)}")
        continue
    models.append(m)
index = {"format": 1, "models": models}


def runs_on(m):
    if m.get("accelerator") == "cpu":
        return "CPU, any arm64 phone"
    soc = ", ".join(m.get("soc", []))
    # Canary runs whole on the TPU; Parakeet and Whisper keep their decoder on the CPU.
    return f"TPU ({soc})" if m.get("engine") == "canary-v2" else f"encoder on the TPU ({soc}), decoder on the CPU"


def languages(m):
    n = len(m.get("languages", {}))
    mode = "detected automatically" if m.get("languageMode") == "auto" else "chosen or detected" if m.get("engine") == "whisper" else "chosen"
    return f"{n} ({mode})"


lines = [
    "---", "license: apache-2.0", "library_name: litert", "pipeline_tag: automatic-speech-recognition",
    "tags: [speech-recognition, litert, android, siliconear, google-tensor]", "---", "",
    "# SiliconEar models", "",
    "Speech-to-text models prepared for [SiliconEar](https://github.com/lucky-pirates/SiliconEar), an Android",
    "app that transcribes speech on the phone and offers it to other apps (recognition service, dictation",
    "dialog, voice keyboard, file transcription). Models run with LiteRT; TPU models are compiled ahead of",
    "time for Google Tensor G5 (Pixel 10 series) and don't run on other chips.",
    "The app downloads `index.json` and the files of the chosen model from this repository.", "",
    "| Model | Runs on | Size | Languages | Original license |", "|---|---|---|---|---|",
]
for m in models:
    size = sum(f["size"] for f in m["files"]) / 1e9
    lines.append(f"| {m['name']} (`{m['id']}`) | {runs_on(m)} | {size:.1f} GB | {languages(m)} | {m.get('license', '')} |")
for m in models:
    lines += ["", f"## {m['id']}", "", m.get("description", {}).get("en", ""), "",
              f"- **Original:** {m.get('attribution', '')}",
              f"- **Runs on:** {runs_on(m)}",
              f"- **Languages:** {', '.join(sorted(m.get('languages', {})))}",
              f"- **Files:** " + ", ".join(f"`{f['name']}`" for f in m["files"]) + " (sizes and SHA-256 in `model.json`)"]
lines += ["", "## License", "",
          "The converted models in this repository are published under the Apache 2.0 license. They are derived",
          "from the original models above, converted without retraining (export scripts: `tools/models` in the",
          "app repository); the attribution and license terms of the originals apply as well (see their model cards)."]

if a.reindex_dry_run:
    print("\n".join(lines))
    sys.exit(0)

with tempfile.TemporaryDirectory() as d:
    json.dump(index, open(os.path.join(d, "index.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    open(os.path.join(d, "README.md"), "w", encoding="utf-8").write("\n".join(lines) + "\n")
    api.upload_folder(folder_path=d, repo_id=a.repo, repo_type="model", commit_message="index")
print("done:", ", ".join(m["id"] for m in models))
