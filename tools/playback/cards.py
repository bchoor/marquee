# Reads a uiautomator dump of the Sources panel (tools/playback/fallback.sh): prints the stand-in cards in the order
# shown, "!" after a letter whose card carries DOWN, "*" after one carrying PLAYING, then "|" and the letter of the focused card ("-" if none).
import re
import sys
import xml.etree.ElementTree as ET

root = ET.parse(sys.argv[1]).getroot()
out, pend, play = [], False, False
for n in root.iter('node'):
    t = n.get('text', '')
    if t == 'DOWN':
        pend = True
    if t == 'PLAYING':
        play = True
    m = re.match(r'standin\.([A-Z])\.', t)
    if m:
        out.append((m.group(1), pend, play))
        pend = play = False
foc = None
for n in root.iter('node'):
    if n.get('focused') == 'true':
        for d in n.iter('node'):
            m = re.match(r'standin\.([A-Z])\.', d.get('text', ''))
            if m:
                foc = m.group(1)
                break
        if foc:
            break
print(' '.join(l + ('!' if u else '') + ('*' if p else '') for l, u, p in out), '|', foc or '-')
