"""Печатает окрестности вхождения подстроки в файл(ы) с жёстким лимитом на строку.

Использование: python tools/near.py <needle> <file-or-glob> [--before N] [--after N] [--max N]
"""
import glob
import sys

needle = sys.argv[1]
target = sys.argv[2]
before = after = 120
maxhits = 6
args = sys.argv[3:]
for i, a in enumerate(args):
    if a == "--before":
        before = int(args[i + 1])
    if a == "--after":
        after = int(args[i + 1])
    if a == "--max":
        maxhits = int(args[i + 1])

hits = 0
for path in glob.glob(target):
    data = open(path, "r", encoding="utf-8", errors="replace").read()
    start = 0
    while hits < maxhits:
        i = data.find(needle, start)
        if i < 0:
            break
        start = i + len(needle)
        hits += 1
        snippet = data[max(0, i - before): i + len(needle) + after]
        snippet = snippet.replace("\n", "\\n")
        print(f"-- [{path}] @{i}")
        print(snippet)
        print()
print("hits:", hits)
