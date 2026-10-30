"""
Список 2×- или 4×-моделей Phhofm (OpenModelDB; масштаб — первый аргумент, «2x» по умолчанию), обученных на фото (Nomos, BHI, FFHQ, real), быстрых архитектур
(SPAN, Compact, MoSR), без «pretrain». Вход — склеенные JSON-страницы GitHub API releases на stdin.
Печатает «имя URL» по строке.
"""
import json
import re
import sys

text = sys.stdin.read()
decoder = json.JSONDecoder()
releases = []
i = 0
while i < len(text):
    while i < len(text) and text[i].isspace():
        i += 1
    if i >= len(text):
        break
    obj, end = decoder.raw_decode(text, i)
    i = end
    if isinstance(obj, list):
        releases += obj
prefix = sys.argv[1] if len(sys.argv) > 1 else "2x"
seen = set()
for r in releases:
    for a in r.get("assets", []):
        n = a["name"]
        if n in seen or not n.startswith(prefix) or not n.endswith((".pth", ".safetensors")):
            continue
        if re.search(r"(?i)nomos|bhi|ffhq|real", n) and re.search(r"(?i)span|compact|mosr", n) and not re.search(r"(?i)pretrain", n):
            seen.add(n)
            print(n, a["browser_download_url"])
