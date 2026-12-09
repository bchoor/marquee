# Demo clips from open films

The README's clips are recorded on an emulator from Blender's open movies only, so no copyrighted film, poster or face appears.

| Film | Licence |
| --- | --- |
| Big Buck Bunny (2008), Blender Foundation | CC BY 3.0 |
| Sintel (2010), Blender Foundation | CC BY 3.0 |
| Tears of Steel (2012), Blender Foundation | CC BY 3.0 |
| Elephants Dream (2006), Orange Open Movie Project | CC BY 2.5 |

Posters and backdrops are cut from the films' own frames.

1. `tools/demo/prep.sh ~/marquee-demo` fetches the films (about 4.5 GB) and cuts the art and the live channel's segments.
2. `tools/demo/demo.sh serve ~/marquee-demo` starts the stand-ins: a demo add-on account with a catalog add-on and two stream add-ons (port 8096), and three live channels with three sources each (port 8098, `tools/screens/live-cushion-standin.py`).
3. On a debug build: `demo.sh home`, `demo.sh title openfilm:bbb` or `demo.sh live`, then `demo.sh rec NAME SECONDS` and `demo.sh gif NAME`.
