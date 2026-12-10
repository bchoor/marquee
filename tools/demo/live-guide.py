#!/usr/bin/env python3
"""The Live TV tour's guide (XMLTV, gzipped): every channel in the demo playlist, from an hour ago to 12 hours ahead,
its programmes the open films, so each channel shows what's on now and next; on now is always the film the channel's
picture comes from (the first in its list)
(Bikram, 2026-12-09: "something that actually has a schedule as well, so we know like what's playing currently").
Usage: live-guide.py OUT.xml.gz"""
import gzip, sys, time
from xml.sax.saxutils import escape

FILMS = {"bbb": ("Big Buck Bunny", 10, 2008), "sintel": ("Sintel", 15, 2010), "tos": ("Tears of Steel", 12, 2012), "ed": ("Elephants Dream", 11, 2006)}
# tvg-id: (channel name, the films it runs, in turn)
CHANNELS = {"open1": ("Open Movies 1", ["tos", "sintel", "bbb"]), "open2": ("Open Movies 2", ["tos", "sintel", "ed"]),
            "open3": ("Open Movies 3", ["tos", "bbb", "ed"]), "bunny": ("Bunny Toons", ["bbb", "sintel"]),
            "sintel": ("Dragon Tales", ["sintel", "bbb"]), "dream": ("Dream Machine", ["ed", "bbb"]),
            "robots": ("Robot Watch", ["tos", "ed"]), "machines": ("Machine Hour", ["ed", "tos"]),
            "classic": ("Archive Classics", ["bbb", "ed"]), "fantasy": ("Archive Fantasy", ["sintel", "tos"]),
            "future": ("Future Loop", ["tos", "sintel"])}

def stamp(t): return time.strftime("%Y%m%d%H%M%S +0000", time.gmtime(t))

def main(out):
    now = time.time()
    lines = ['<?xml version="1.0" encoding="UTF-8"?>', '<tv generator-info-name="marquee-demo">']
    for cid, (name, _) in CHANNELS.items():
        lines.append('<channel id="%s"><display-name>%s</display-name></channel>' % (cid, escape(name)))
    def prog(cid, key, t):
        # half-hour slots, so the guide's titles fit: the film twice (they run 10 to 15 minutes)
        title, mins, year = FILMS[key]; length = 30 * 60
        lines.append('<programme start="%s" stop="%s" channel="%s"><title>%s</title><sub-title>%s</sub-title></programme>'
                     % (stamp(t), stamp(t + length), cid, escape(title), "Blender open movie (%d), shown twice" % year))
        return length
    for n, (cid, (_, films)) in enumerate(CHANNELS.items()):
        # the channel's own film began 5 to 26 minutes ago (channels differ); what came before it, then what follows
        t = now - 60 * (5 + 8 * (n % 3)); t -= t % 300
        back = t
        for i in range(1, 4):
            key = films[-i % len(films)]; back -= 30 * 60; prog(cid, key, back)
        i = 0
        while t < now + 12 * 3600:
            t += prog(cid, films[i % len(films)], t); i += 1
    lines.append("</tv>")
    with gzip.open(out, "wt", encoding="utf-8") as f: f.write("\n".join(lines) + "\n")

main(sys.argv[1])
