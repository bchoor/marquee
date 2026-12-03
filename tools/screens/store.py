#!/usr/bin/env python3
"""Reads the app's SQLite store (databases/marquee.db, pulled with adb) for the emulator tests.

store.py DB spot PROFILE ID      -> "ms d" of that spot ("0 1" when none)
store.py DB spots PROFILE        -> every spot of that profile as JSON {key: {p, ms, d, at}}
store.py DB dead MATCH           -> how many dead-source keys match the regex MATCH (as grep did)
store.py DB sql "SELECT ..."     -> the rows, tab-separated
"""
import json
import re
import sqlite3
import sys

db, cmd, *args = sys.argv[1:]
try:
    c = sqlite3.connect(db)
    c.execute("SELECT 1 FROM spots LIMIT 1")
except Exception:
    c = None


def rows(q, a=()):
    return c.execute(q, a).fetchall() if c else []


if cmd == "spot":
    r = rows("SELECT ms, d FROM spots WHERE profile = ? AND key = ?", (args[0], args[1]))
    print(*(r[0] if r else (0, 1)))
elif cmd == "spots":
    print(json.dumps({k: {"p": p, "ms": ms, "d": d, "at": at} for k, p, ms, d, at in rows("SELECT key, p, ms, d, at FROM spots WHERE profile = ?", (args[0],))}))
elif cmd == "dead":
    print(sum(1 for (k,) in rows("SELECT key FROM dead_sources") if re.search(args[0], k)))
elif cmd == "sql":
    for r in rows(args[0]):
        print("\t".join(str(x) for x in r))
