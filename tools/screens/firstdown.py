"""Reads the first-Down trace (tools/screens/firstdown.sh): for each Down, what the app's main thread did
from the key press until the next frame was drawn. Writes <out>/summary.md."""
import re, sys
from perfetto.trace_processor import TraceProcessor
out = sys.argv[1]
tp = TraceProcessor(trace=f"{out}/trace.pftrace")
q = lambda s: list(tp.query(s))
main = q("select utid from thread join process using(upid) where process.name like 'com.bchoor.marquee%' and thread.tid = process.pid")
utid = main[0].utid
keys = q(f"select s.ts, s.name from slice s join thread_track t on s.track_id = t.id where t.utid = {utid} and s.name like 'mq.key 20 %' order by s.ts")
draws = q("select ts, dur from slice where name = 'mq.keyToDraw' order by ts")
films = q(f"select s.ts from slice s join thread_track t on s.track_id = t.id where t.utid = {utid} and s.name = 'mq.paintFilms' order by s.ts")
lines = ["### First Down check", ""]
for n, k in enumerate(keys):
    wait = int(re.search(r"wait=(\d+)ms", k.name).group(1))
    press = k.ts - wait * 1_000_000
    d = next((d for d in draws if d.ts >= k.ts - 5_000_000), None)
    end = d.ts + d.dur if d else k.ts
    ms = lambda x: x / 1e6
    label = "cold" if n == 0 else "warm"
    lines.append(f"**Down {n + 1} ({label})**: press to drawn frame {ms(end - press):.0f} ms; waited for the main thread {wait} ms")
    lines.append("")
    # main-thread run time in the window
    run = q(f"select sum(min(ts + dur, {end}) - max(ts, {press})) as t from sched where utid = {utid} and ts < {end} and ts + dur > {press}")[0].t or 0
    lines.append(f"Main thread running {ms(run):.0f} ms of the {ms(end - press):.0f} ms")
    lines.append("")
    lines.append("| starts (ms after press) | took (ms) | main-thread work (top level) | inside it |")
    lines.append("|---|---|---|---|")
    top = q(f"""select s.id, s.ts, s.dur, s.name from slice s join thread_track t on s.track_id = t.id
               where t.utid = {utid} and s.depth = 0 and s.ts < {end} and s.ts + s.dur > {press} order by s.ts""")
    for s in top:
        if s.dur < 2_000_000: continue
        kids = q(f"""select d.name, sum(d.dur) as t, count(*) as c from descendant_slice({s.id}) d
                    where d.name like 'mq.%' or d.name like 'RV %' or d.name in ('inflate','traversal','measure','layout','draw','Choreographer#doFrame','animation','input')
                    group by d.name order by t desc limit 6""")
        inside = ", ".join(f"{x.name} {ms(x.t):.0f} ms" + (f" x{x.c}" if x.c > 1 else "") for x in kids)
        lines.append(f"| {ms(s.ts - press):.0f} | {ms(s.dur):.0f} | {s.name[:60]} | {inside} |")
    lines.append("")
    if n == 0 and films:
        before = [f for f in films if f.ts < press]
        lines.append(f"Film list repainted {len(before)} times before this press (from the page opening), "
                     f"{len([f for f in films if press <= f.ts <= end])} times between the press and the drawn frame")
        lines.append("")
open(f"{out}/summary.md", "w").write("\n".join(lines) + "\n")
print("\n".join(lines))
