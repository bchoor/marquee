#!/usr/bin/env python3
"""Rewrites an MKV in place so its front SeekHead no longer names the Cues directly: it names a second SeekHead,
appended at the end of the Segment, and only that one names the Cues (the layout of the streammount F1 file that showed
"None in file", 2026-12-08). Usage: mkv-chain.py <film.mkv>"""
import sys

def vint(b, p):
    first = b[p]; n = 1; mask = 0x80
    while n <= 8 and not first & mask: n += 1; mask >>= 1
    v = first & (0xFF >> n)
    for i in range(1, n): v = (v << 8) | b[p + i]
    return v, n

def eid(b, p):
    first = b[p]; n = 1; mask = 0x80
    while n <= 4 and not first & mask: n += 1; mask >>= 1
    return int.from_bytes(b[p:p + n], 'big'), n

def elem(b, p):
    i, n = eid(b, p); s, m = vint(b, p + n)
    return i, p + n + m, s, n + m  # id, data start, size, header length

def size_field(value, n):
    return ((1 << (7 * n)) | value).to_bytes(n, 'big') if n < 8 else (b'\x01' + value.to_bytes(7, 'big'))

path = sys.argv[1]
b = bytearray(open(path, 'rb').read())
i, d, s, _ = elem(b, 0); assert i == 0x1A45DFA3
seg = d + s
i, segdata, segsize, hl = elem(b, seg); assert i == 0x18538067
sizelen = hl - 4
p = segdata
while True:
    i, d, s, _ = elem(b, p)
    if i == 0x114D9B74: break
    p = d + s
end = d + s; q = d; cues_entry = None
while q < end:
    si, sd, ss, _ = elem(b, q)
    if si == 0x4DBB:
        r = sd; kid = None; posat = None
        while r < sd + ss:
            fi, fd, fs, fhl = elem(b, r)
            if fi == 0x53AB: kid = (int.from_bytes(b[fd:fd + fs], 'big'), fd)
            if fi == 0x53AC: posat = (fd, fs)
            r = fd + fs
        if kid and kid[0] == 0x1C53BB6B: cues_entry = (kid[1], posat)
    q = sd + ss
assert cues_entry, 'no direct Cues entry'
idat, (pd, ps) = cues_entry
cues_rel = int.from_bytes(b[pd:pd + ps], 'big')
# the second SeekHead: one Seek naming the Cues, at the end of the Segment
pos = cues_rel.to_bytes(8, 'big')
seek = b'\x53\xab\x84\x1c\x53\xbb\x6b' + b'\x53\xac\x88' + pos
entry = b'\x4d\xbb' + bytes([0x80 | len(seek)]) + seek
second = b'\x11\x4d\x9b\x74' + bytes([0x80 | len(entry)]) + entry
second_rel = len(b) - segdata
assert second_rel < 1 << (8 * ps), 'SeekPosition field too small'
b[idat:idat + 4] = b'\x11\x4d\x9b\x74'
b[pd:pd + ps] = second_rel.to_bytes(ps, 'big')
if segdata + segsize == len(b):
    b[seg + 4:seg + 4 + sizelen] = size_field(segsize + len(second), sizelen)
b += second
open(path, 'wb').write(b)
print(f"Cues at segment byte {cues_rel}; second SeekHead at segment byte {second_rel} (file byte {second_rel + segdata}); size {len(b)}")
