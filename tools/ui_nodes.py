"""Печатает узлы UI-дампа: индекс, класс, resource-id, bounds и текст в \\uXXXX.

Использование: python tools\\ui_nodes.py build\\n3.xml [--class Button] [--clickable]
Текст печатается в unicode-escape, чтобы консоль не ломала кириллицу.
"""

import re
import sys
import xml.etree.ElementTree as ET

path = sys.argv[1]
only_class = None
clickable = False
for a in sys.argv[2:]:
    if a.lower().startswith("--class"):
        only_class = sys.argv[sys.argv.index(a) + 1]
    if a == "--clickable":
        clickable = True

tree = ET.parse(path)
for i, node in enumerate(tree.iter("node")):
    cls = node.get("class", "")
    if only_class and only_class.lower() not in cls.lower():
        continue
    if clickable and node.get("clickable") != "true":
        continue
    text = node.get("text", "") or node.get("content-desc", "")
    esc = text.encode("unicode_escape").decode("ascii")
    print(f"{i:3} {cls.split('.')[-1]:14} rid={node.get('resource-id','')} "
          f"bounds={node.get('bounds','')} text={esc[:90]}")
