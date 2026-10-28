"""Сканирует бинарник opencode на строковые константы по регулярке.

Использование: python tools/strscan.py <file> <regex> [--limit N] [--token-len N]
Печатает уникальные совпадения с частотой.
"""
import collections
import re
import sys

path = sys.argv[1]
pattern = sys.argv[2]
limit = 60
for i, arg in enumerate(sys.argv):
    if arg == "--limit":
        limit = int(sys.argv[i + 1])

data = open(path, "rb").read()
rx = re.compile(pattern.encode())
counts = collections.Counter(m.group(0).decode("ascii", "replace") for m in rx.finditer(data))
for text, n in counts.most_common(limit):
    print(f"{n:5}  {text}")
print("total unique:", len(counts))
