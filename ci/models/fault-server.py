# Pages for the whole-task test faults, served to the emulator at 10.0.2.2:8766.
# /popup: a newsletter form under a cookie pop-up that blocks it; sign-ups go to /tmp/signups.txt.
# /slow: answers after 6 seconds with a code.
import http.server, time, urllib.parse
POPUP = b"""<!doctype html><meta name=viewport content="width=device-width"><title>Newsletter</title>
<body style="font:18px sans-serif;padding:20px"><h2>Pilot test newsletter</h2>
<form action="/signup" method="get"><label>Email <input name="email" type="email"></label><br><br><button type="submit">Sign up</button></form>
<div id="c" style="position:fixed;inset:0;background:rgba(0,0,0,.6);display:flex;align-items:center;justify-content:center">
<div style="background:#fff;padding:24px;border-radius:12px;max-width:80%"><p>We use cookies to run this site.</p>
<button onclick="document.getElementById('c').remove()">Accept cookies</button></div></div></body>"""
class H(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        u = urllib.parse.urlparse(self.path)
        if u.path.startswith("/slow"):
            time.sleep(6); body = b"<!doctype html><meta name=viewport content='width=device-width'><h2>Your code is 4471</h2>"
        elif u.path.startswith("/signup"):
            q = urllib.parse.parse_qs(u.query); open("/tmp/signups.txt", "a").write(q.get("email", [""])[0] + "\n")
            body = b"<!doctype html><meta name=viewport content='width=device-width'><h2>Thanks, you're signed up.</h2>"
        else:
            body = POPUP
        self.send_response(200); self.send_header("content-type", "text/html; charset=utf-8"); self.end_headers(); self.wfile.write(body)
    def log_message(self, *a): pass
http.server.ThreadingHTTPServer(("0.0.0.0", 8766), H).serve_forever()
