"""Serve only behind HTTPS with access logging disabled. Run from a writable private directory."""
from contextlib import closing
import datetime as dt
import json
import sqlite3
from http.server import BaseHTTPRequestHandler, HTTPServer

DB = "activity.sqlite"
DAY = dt.timedelta(days=1)


def aggregate(today, increment=False):
    with closing(sqlite3.connect(DB)) as db, db:
        db.execute("CREATE TABLE IF NOT EXISTS activity(day TEXT PRIMARY KEY, total INTEGER)")
        db.execute("DELETE FROM activity WHERE day < ?", (str(today - DAY),))
        if increment:
            db.execute("INSERT INTO activity VALUES (?, 1) ON CONFLICT(day) DO UPDATE SET total=total+1",
                       (str(today),))
        yesterday = str(today - DAY)
        row = db.execute("SELECT total FROM activity WHERE day=?", (yesterday,)).fetchone()
        return {"day": yesterday, "total": row[0] if row and row[0] >= 10 else None}


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        if self.path != "/active" or self.headers.get("Content-Length") != "0" or "Transfer-Encoding" in self.headers:
            return self.send_error(400)
        aggregate(dt.datetime.now(dt.timezone.utc).date(), True)
        self.send_response(204)
        self.end_headers()

    def do_GET(self):
        if self.path != "/yesterday":
            return self.send_error(404)
        data = json.dumps(aggregate(dt.datetime.now(dt.timezone.utc).date())).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


if __name__ == "__main__":
    HTTPServer(("127.0.0.1", 8042), Handler).serve_forever()
