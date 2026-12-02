#!/usr/bin/env python3
"""Checks capture.sh calls for a step (no PIL needed).
  check.py order <view-tree.xml> a,b,c    the texts are on screen, left to right in that order (_ is a space)
  check.py toprow <view-tree.xml>         the remote is on a list row and no other row of that list starts higher on screen
  check.py edge <view-tree.xml> <raw screencap>
      the first sideways scroller (the season chips) fades out at its right edge, padding strip included:
      the last 12 px hold at most 55% of the colour the unfaded chips just inside it have
"""
import re, struct, sys

def nodes(xml):
    return re.findall(r'<node [^>]*>', open(xml, encoding='utf-8').read())

def order(xml, names):
    nd = nodes(xml)
    xs = []
    for n in names.split(','):
        n = n.replace('_', ' ')
        x = -1
        for d in nd:
            if re.search(r' text="%s"' % re.escape(n), d):
                x = int(re.search(r'bounds="\[(\d+),', d).group(1)); break
        xs.append(x)
    print('ORDER x:', xs)
    return all(x >= 0 for x in xs) and xs == sorted(xs)

def toprow(xml):
    nd = nodes(xml)
    f = next((d for d in nd if ' focused="true"' in d), None)
    if f is None:
        print('TOPROW: nothing focused'); return False
    box = lambda d: [int(v) for v in re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', d).groups()]
    cls = lambda d: re.search(r' class="([^"]*)"', d).group(1)
    fx1, fy1, fx2, fy2 = box(f)
    peers = [box(d)[1] for d in nd if cls(d) == cls(f) and box(d)[0] == fx1 and box(d)[2] == fx2 and box(d)[3] - box(d)[1] == fy2 - fy1]
    desc = re.search(r'content-desc="([^"]*)"', f)
    print('TOPROW: focused %r at y=%d, rows on screen start at %s' % (desc.group(1) if desc else '', fy1, sorted(peers)))
    return len(peers) >= 2 and fy1 == min(peers) and desc is not None and '·' in desc.group(1)

def edge(xml, raw):
    d = next((d for d in nodes(xml) if 'class="android.widget.HorizontalScrollView"' in d), None)
    if d is None:
        print('EDGE: no sideways scroller on screen'); return False
    x1, y1, x2, y2 = [int(v) for v in re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', d).groups()]
    b = open(raw, 'rb').read()
    w, h = struct.unpack('<II', b[:8])
    head = len(b) - w * h * 4
    px = lambda x, y: b[head + (y * w + x) * 4: head + (y * w + x) * 4 + 3]
    ref = px(x2 - 1, y1 + 1)
    rows = range(y1 + 8, y2 - 8)
    def m(x):
        return sum(max(abs(a - c) for a, c in zip(px(x, y), ref)) for y in rows) / max(1, len(rows))
    inside = max(m(x) for x in range(x2 - 80, x2 - 24))
    last = max(m(x) for x in range(x2 - 12, x2))
    print('EDGE: scroller right edge x=%d, chips just inside %.1f, last 12 px %.1f (%.0f%%)' % (x2, inside, last, 100 * last / inside if inside else 0))
    return inside >= 3 and last <= 0.55 * inside

if __name__ == '__main__':
    ok = {'order': lambda: order(sys.argv[2], sys.argv[3]), 'toprow': lambda: toprow(sys.argv[2]), 'edge': lambda: edge(sys.argv[2], sys.argv[3])}[sys.argv[1]]()
    sys.exit(0 if ok else 1)
