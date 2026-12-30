# SPDX-License-Identifier: GPL-3.0-or-later
import sys
from http.server import BaseHTTPRequestHandler,HTTPServer
import datetime,gzip,subprocess,threading
class Handler(BaseHTTPRequestHandler):
 failed=False
 def do_GET(self):
  if self.path=='/list':
   self.send_response(503 if Handler.failed else 302)
   Handler.failed=True
   self.send_header('Location','/new/index.m3u')
   self.end_headers()
   return
  if self.path=='/new/index.m3u':
   data=b'#EXTM3U\n#EXTINF:-1 tvg-id="signal",Pattern\ntest.m3u8'
  else:
   assert self.path=='/list/epg'
   stamp=lambda m:(datetime.datetime.now(datetime.timezone.utc)+datetime.timedelta(minutes=m)).strftime('%Y%m%d%H%M%S %z')
   data=gzip.compress(f'<tv><programme channel="signal" start="{stamp(-10)}" stop="{stamp(20)}"><title>Test Programme</title></programme></tv>'.encode())
  self.send_response(200)
  self.send_header('Content-Length',str(len(data)))
  self.end_headers()
  self.wfile.write(data)
with HTTPServer(('127.0.0.1',0),Handler) as server:
 threading.Thread(target=server.serve_forever,daemon=True).start()
 subprocess.run([sys.argv[1],str(server.server_port)],check=True)
