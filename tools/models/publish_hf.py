"""Uploads SiliconEar models to the Hugging Face Hub (a model repository).

Each folder must contain model.json and all files it lists (size and SHA-256 are verified
before uploading). The model is uploaded to <id>/, index.json at the repository root is added to or
updated, and README.md (the repository card) is generated with the models' licenses and attribution.

Login (once):   hf auth login          (a token with write access)
Usage:          python publish_hf.py <folder> [<folder> ...] [--repo lucky-pirates/SiliconEar] [--dry-run]
"""
import argparse
import hashlib
import json
import os
import sys
import tempfile

from huggingface_hub import HfApi, hf_hub_download
from huggingface_hub.errors import EntryNotFoundError, RepositoryNotFoundError

p = argparse.ArgumentParser()
p.add_argument("folders", nargs="+")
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

if a.dry_run:
    sys.exit(0)

api.create_repo(a.repo, repo_type="model", exist_ok=True)

# the current index (if any)
try:
    index = json.load(open(hf_hub_download(a.repo, "index.json", repo_type="model", force_download=True), encoding="utf-8"))
except (EntryNotFoundError, RepositoryNotFoundError):
    index = {"format": 1, "models": []}

for folder, m in manifests:
    allow = [f["name"] for f in m["files"]] + ["model.json"]
    print(f"uploading {m['id']} …")
    api.upload_folder(folder_path=folder, path_in_repo=m["id"], repo_id=a.repo, repo_type="model",
                      allow_patterns=allow, commit_message=f"{m['id']} {m['version']}")
    index["models"] = [x for x in index["models"] if x["id"] != m["id"]] + [m]

index["models"].sort(key=lambda x: x["id"])

lines = [
    "---", "license: apache-2.0", "tags: [speech-recognition, litert, android, siliconear]", "---", "",
    "# SiliconEar models", "",
    "Speech-to-text models prepared for SiliconEar, an Android app",
    "that transcribes speech on the phone (LiteRT; NPU models are compiled for Google Tensor G5).",
    "The app downloads `index.json` and the files of the chosen model from this repository.", "",
    "The converted models in this repository are published under the Apache 2.0 license. They are derived",
    "from the original models below; the attribution and license terms of the originals apply as well",
    "(see the original model cards).", "",
    "| Model | Runs on | Original license | Original |", "|---|---|---|---|",
]
for m in index["models"]:
    where = "CPU (any arm64 phone)" if m.get("accelerator") == "cpu" else "TPU (" + ", ".join(m.get("soc", [])) + ")"
    lines.append(f"| `{m['id']}` | {where} | {m.get('license', '')} | {m.get('attribution', '')} |")
lines += ["", "The models were converted from the originals without retraining (export scripts: `tools/models` in the app repository)."]

with tempfile.TemporaryDirectory() as d:
    json.dump(index, open(os.path.join(d, "index.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    open(os.path.join(d, "README.md"), "w", encoding="utf-8").write("\n".join(lines) + "\n")
    api.upload_folder(folder_path=d, repo_id=a.repo, repo_type="model", commit_message="index")
print("done:", ", ".join(m["id"] for m in index["models"]))
