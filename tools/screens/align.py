#!/usr/bin/env python3
"""Alignment gate over uiautomator dumps (capture.sh's .xml files).

For every view group whose visible children sit side by side (no horizontal overlap, vertical overlap),
the children must share one centre line: max centre spread <= 1 px. Children stacked in a column must
share one left edge (or one centre, for centred columns) within 1 px. Prints every miss and exits 1
when there is any, so the build fails.
Usage: align.py screens/*.xml
"""
import re, sys, xml.etree.ElementTree as ET

def box(n):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
    return tuple(map(int, m.groups())) if m else None

def name(n):
    t = n.get("text") or n.get("content-desc") or n.get("resource-id") or n.get("class", "").rsplit(".", 1)[-1]
    return t[:30]

def visible(c):
    b = box(c)
    return b and b[2] > b[0] and b[3] > b[1]

misses = []
for path in sys.argv[1:]:
    try:
        root = ET.parse(path).getroot()
    except Exception as e:
        misses.append(f"{path}: unreadable ({e})"); continue
    for parent in root.iter("node"):
        kids = [c for c in parent if c.tag == "node" and visible(c)]
        if len(kids) < 2: continue
        bs = [box(c) for c in kids]
        side = all(bs[i][2] <= bs[i + 1][0] + 1 for i in range(len(bs) - 1)) and \
            all(min(a[3], b[3]) > max(a[1], b[1]) for a, b in zip(bs, bs[1:]))
        stack = all(bs[i][3] <= bs[i + 1][1] + 1 for i in range(len(bs) - 1))
        if side and not parent.get("scrollable") == "true":
            cy = [(b[1] + b[3]) / 2 for b in bs]
            if max(cy) - min(cy) > 1:
                misses.append(f"{path}: row '{name(parent)}' centres differ by {max(cy) - min(cy):.0f}px: " +
                              ", ".join(f"{name(c)}@{(b[1] + b[3]) // 2}" for c, b in zip(kids, bs)))
        elif stack and len(kids) >= 2:
            lefts = [b[0] for b in bs]; cx = [(b[0] + b[2]) / 2 for b in bs]
            if max(lefts) - min(lefts) > 1 and max(cx) - min(cx) > 1:
                misses.append(f"{path}: column '{name(parent)}' left edges differ by {max(lefts) - min(lefts)}px: " +
                              ", ".join(f"{name(c)}@{b[0]}" for c, b in zip(kids, bs)))
for m in misses: print(m)
print(f"alignment: {len(misses)} misses in {len(sys.argv) - 1} screens")
sys.exit(1 if misses else 0)
