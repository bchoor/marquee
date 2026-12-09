#!/usr/bin/env bash
# The quick card check (Bikram, 2026-11-29): only criteria C1-C4 of "Polish the Collections and show cards", on the
# emulator, in under 2 minutes. Opens the Middle-earth collection and Breaking Bad straight from adb (debug builds
# export the title page) and reads the view tree (uiautomator) for each criterion:
#   C1  Down to the next film while its details are held back: skeleton bars on the new card, then the real words,
#       and the card is the same height both times
#   C2  a film's title line holds only its title; the next line starts with the year, then the IMDb chip
#   C3b the chosen film's card shows IMDb, RT and Metacritic as its MC chip (scores stubbed: the emulator has no server)
#   C3c the show page's info line shows the IMDb rating
#   C4  UP NEXT sits on the episode's picture, and that episode's plot is as wide as the others
#   C5  every episode row's date line ends with its TMDB score (a debug TMDB season sample: the emulator has no server)
# Debug knobs (setprop debug.marquee.*): slow = seconds to hold each film's details back, omdb = "rt|mc|imdb".
# Results: $OUT/summary.md, screenshots, the view trees; timings go to $OUT/times.txt.
set -u
OUT=${OUT:-cards}
APK=${APK:-app/build/outputs/apk/full/debug/app-full-debug.apk}
P=dev.icaruslab.marquee
A=$P/dev.icaruslab.marquee.marquee.TitleActivity
mkdir -p "$OUT"
t0=$(date +%s)
adb install -r "$APK" >/dev/null
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell setprop debug.marquee.slow 12
adb shell setprop debug.marquee.omdb "'94%|92|8.9'"
dump() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml > "$OUT/$1.xml"; }
# waits up to $2 seconds for text $1 on screen
until_text() { for _ in $(seq 1 "$2"); do dump wait; grep -q "$1" "$OUT/wait.xml" && return 0; sleep 1; done; return 1; }

# the collection: Fellowship is chosen; Down chooses The Two Towers while its details are held back
adb shell am force-stop $P
adb shell am start -n $A --es id mq.middleearth --es type collections --es name "'The Lord of the Rings & The Hobbit'" >/dev/null
until_text "Two Towers" 25 || echo "the collection did not load" > "$OUT/error.txt"
adb shell input keyevent 20
sleep 0.2
adb exec-out screencap -p > "$OUT/c1-loading.png"
dump c1-loading
sleep 13
dump c1-loaded
adb exec-out screencap -p > "$OUT/c1-loaded.png"

# the show page
adb shell am force-stop $P
adb shell am start -n $A --es id tt0903747 --es type series --es name "'Breaking Bad'" >/dev/null
until_text "UP NEXT" 25
sleep 2
dump show
adb exec-out screencap -p > "$OUT/show.png"
adb shell setprop debug.marquee.slow 0
adb shell setprop debug.marquee.omdb "''"
t1=$(date +%s)
echo "test_s=$((t1 - t0))" >> "$OUT/times.txt"

python3 - "$OUT" <<'PY'
import re, sys, xml.etree.ElementTree as ET
out = sys.argv[1]
def tree(n):
    try: return ET.parse(f"{out}/{n}.xml").getroot()
    except Exception: return None
def box(e):
    a = [int(x) for x in re.findall(r"\d+", e.get("bounds", "[0,0][0,0]"))]
    return a if len(a) == 4 else [0, 0, 0, 0]
def card(root, name):
    for e in root.iter("node"):
        if e.get("content-desc") == name and e.get("class", "").endswith("LinearLayout"): return e
def texts(e): return [n for n in e.iter("node") if n.get("text")]
res = []
def check(c, ok, why): res.append((c, ok, why))
TT, FR = "The Lord of the Rings: The Two Towers", "The Lord of the Rings: The Fellowship of the Ring"
a, b = tree("c1-loading"), tree("c1-loaded")
ca, cb = (card(a, TT) if a is not None else None), (card(b, TT) if b is not None else None)
if ca is None or cb is None: check("C1", False, "The Two Towers card not found")
else:
    sk_a = sum(1 for n in ca.iter("node") if n.get("content-desc") == "skeleton")
    sk_b = sum(1 for n in cb.iter("node") if n.get("content-desc") == "skeleton")
    ha, hb = box(ca)[3] - box(ca)[1], box(cb)[3] - box(cb)[1]
    check("C1", sk_a > 0 and sk_b == 0 and ha == hb, f"skeletons while loading {sk_a}, after {sk_b}; card height {ha} px then {hb} px")
fr = card(b, FR) if b is not None else None
if fr is None: check("C2", False, "the Fellowship card not found")
else:
    t = texts(fr)
    title = next((n for n in t if n.get("text").startswith("The Lord")), None)
    year = next((n for n in t if n.get("text") == "2001"), None)
    imdb = next((n for n in t if n.get("text") == "IMDb"), None)
    ok = title is not None and title.get("text") == FR and year is not None and imdb is not None \
        and box(year)[1] > box(title)[1] and box(year)[0] < box(imdb)[0]
    check("C2", ok, f"title line {title.get('text') if title is not None else None!r}; year {'on' if year is not None and title is not None and box(year)[1] > box(title)[1] else 'not on'} line 2, "
          f"{'before' if year is not None and imdb is not None and box(year)[0] < box(imdb)[0] else 'not before'} the IMDb chip")
if cb is None: check("C3b", False, "the chosen card not found")
else:
    w = [n.get("text") for n in texts(cb)]
    check("C3b", "IMDb" in w and any(x.startswith("🍅") for x in w) and "MC" in w, "chosen card shows: " + " | ".join(x for x in w if x in ("IMDb", "MC") or x.startswith("🍅") or x.startswith("Metacritic") or re.fullmatch(r"\d+(\.\d)?", x)))
s = tree("show")
if s is None: check("C3c", False, "no show page"); check("C4", False, "no show page")
else:
    allt = [n for n in s.iter("node") if n.get("text")]
    im = [n.get("text") for n in allt if re.match(r"IMDb \d", n.get("text"))]
    check("C3c", bool(im), f"info line IMDb: {im[0] if im else 'none'}")
    up = next((n for n in allt if n.get("text") == "UP NEXT"), None)
    rows = [e for e in s.iter("node") if e.get("class", "").endswith("LinearLayout") and e.get("focusable") == "true" and any(n.get("text") == "UP NEXT" or re.match(r"E\d+ ", n.get("text") or "") for n in e.iter("node"))]
    if up is None or not rows: check("C4", False, "no UP NEXT row")
    else:
        u = box(up)
        row = next(r for r in rows if box(r)[1] <= u[1] <= box(r)[3])
        def desc(r):
            t = [n for n in r.iter("node") if n.get("text") and n.get("text") != "UP NEXT"]
            return box(t[-1]) if t else [0, 0, 0, 0]
        first = min(box(n)[0] for n in row.iter("node") if n.get("text") and n.get("text") != "UP NEXT")
        other = next((r for r in rows if r is not row), None)
        dw, ow = desc(row)[2] - desc(row)[0], (desc(other)[2] - desc(other)[0]) if other is not None else -1
        check("C4", u[0] < first and dw == ow, f"UP NEXT {'on the picture' if u[0] < first else 'beside the words'}; plot width {dw} px, other episodes {ow} px")
if s is not None:
    eps = [n.get("text") for n in s.iter("node") if re.match(r"\d+ \w{3} \d{4}", n.get("text") or "")]
    scored = [t for t in eps if re.search(r"TMDB \d\.\d$", t)]
    check("C5", bool(eps) and len(scored) == len(eps), f"{len(scored)} of {len(eps)} episode date lines end with a TMDB score" + (f", e.g. '{scored[0]}'" if scored else ""))
with open(f"{out}/summary.md", "w") as f:
    f.write("### Card check\n")
    for c, ok, why in res: f.write(f"- {c} {'PASS' if ok else 'FAIL'}: {why}\n")
print(open(f"{out}/summary.md").read())
sys.exit(0 if all(ok for _, ok, _ in res) else 1)
PY
ok=$?
echo "- test time: $((t1 - t0)) s" | tee -a "$OUT/summary.md"
exit $ok
