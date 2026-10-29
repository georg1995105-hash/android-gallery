"""Состав наборов с настоящими парами «с предметом / без» на Hugging Face: поиск, список файлов, размеры."""
import json
import os
import sys

from huggingface_hub import HfApi

out = sys.argv[1]
os.makedirs(out, exist_ok=True)
api = HfApi()
report = {}
for q in ("RORD", "OBER", "RemovalBench", "object removal", "object-removal", "ObjectClear", "OmniEraser", "erase"):
    try:
        found = [d.id for d in api.list_datasets(search=q, limit=40)]
    except Exception as e:  # noqa: BLE001
        found = [f"error {e}"]
    report[q] = found
    print(q, found, flush=True)

details = {}
for repo in sorted({d for v in report.values() for d in v if not d.startswith("error")}):
    try:
        files = list(api.list_repo_tree(repo, repo_type="dataset", recursive=True))
        sizes = [(f.path, getattr(f, "size", 0) or 0) for f in files]
        total = sum(s for _, s in sizes)
        details[repo] = {"files": len(sizes), "total_mb": round(total / 1e6, 1), "sample": [p for p, _ in sizes[:40]]}
        print(repo, details[repo]["files"], details[repo]["total_mb"], "MB", details[repo]["sample"][:15], flush=True)
    except Exception as e:  # noqa: BLE001
        details[repo] = {"error": str(e)[:200]}
with open(os.path.join(out, "probe.json"), "w") as fp:
    json.dump({"search": report, "repos": details}, fp, ensure_ascii=False, indent=1)
