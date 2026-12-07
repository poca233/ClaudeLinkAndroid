"""Local-only emulator fixture. No credentials and no production defaults.

Run on the development host; the Android emulator reaches it as 10.0.2.2.
It provides a subscription on :18787/sub, HTTP CONNECT on :18080 and
SOCKS5 on :18081. Use only on a trusted development machine.
"""
import http.server
import json
import select
import socket
import socketserver
import struct
import threading
import time

COUNTS = {"http_connect": 0, "socks_connect": 0, "socks_18081": 0, "socks_18082": 0, "subscription": 0}
ENTRY_A_ONLINE = True
SUB = """proxies:
  - name: 测试入口（仅模拟器）
    type: socks5
    server: 10.0.2.2
    port: 18081
  - name: 测试直连代理（仅模拟器）
    type: http
    server: 10.0.2.2
    port: 18080
  - name: 测试链路出口（仅双跳）
    type: http
    server: 127.0.0.1
    port: 18080
"""


def relay(a, b):
    try:
        while True:
            readable, _, _ = select.select([a, b], [], [], 30)
            if not readable:
                break
            for source in readable:
                data = source.recv(65536)
                if not data:
                    return
                (b if source is a else a).sendall(data)
    finally:
        b.close()


class Proxy(http.server.BaseHTTPRequestHandler):
    def do_CONNECT(self):
        host, port = self.path.rsplit(":", 1)
        fixture = getattr(self.server, "entry_name", None)
        if fixture:
            if fixture == "entry_a" and not ENTRY_A_ONLINE:
                self.send_error(502)
                return
            if fixture == "entry_a":
                time.sleep(0.35)
            key = fixture + ("_exit" if int(port) == 18082 else "_health")
            COUNTS[key] = COUNTS.get(key, 0) + 1
        try:
            upstream = socket.create_connection((host.strip("[]"), int(port)), 8)
        except OSError:
            self.send_error(502)
            return
        COUNTS["http_connect"] += 1
        self.send_response(200)
        self.end_headers()
        relay(self.connection, upstream)

    def log_message(self, *_):
        pass


class Socks(socketserver.StreamRequestHandler):
    def handle(self):
        try:
            version, n = self.rfile.read(2)
            if version != 5 or 0 not in self.rfile.read(n):
                self.wfile.write(b"\x05\xff")
                return
            self.wfile.write(b"\x05\x00")
            self.wfile.flush()
            version, command, _, kind = self.rfile.read(4)
            if version != 5 or command != 1:
                return
            if kind == 1:
                host = socket.inet_ntoa(self.rfile.read(4))
            elif kind == 3:
                host = self.rfile.read(self.rfile.read(1)[0]).decode()
            elif kind == 4:
                host = socket.inet_ntop(socket.AF_INET6, self.rfile.read(16))
            else:
                return
            port = struct.unpack("!H", self.rfile.read(2))[0]
            try:
                upstream = socket.create_connection((host, port), 8)
            except OSError:
                self.wfile.write(b"\x05\x05\x00\x01" + b"\x00" * 6)
                return
            COUNTS["socks_connect"] += 1
            COUNTS["socks_" + str(self.server.server_address[1])] += 1
            self.wfile.write(b"\x05\x00\x00\x01\x7f\x00\x00\x01\x00\x00")
            self.wfile.flush()
            relay(self.connection, upstream)
        except (OSError, ValueError, IndexError):
            pass


class Subscription(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        global ENTRY_A_ONLINE
        if self.path in ("/entry-a/on", "/entry-a/off"):
            ENTRY_A_ONLINE = self.path.endswith("/on")
            content = json.dumps({"entry_a_online": ENTRY_A_ONLINE}).encode()
        elif self.path == "/stats":
            content = json.dumps(COUNTS).encode()
        elif self.path in ("/sub", "/partial"):
            COUNTS["subscription"] += 1
            content = (SUB + ("  - {name: unsupported, type: ssr, server: example.com, port: 80}\n" if self.path == "/partial" else "")).encode()
        else:
            self.send_error(404)
            return
        self.send_response(200)
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        self.send_header("Content-Length", str(len(content)))
        self.send_header("subscription-userinfo", "upload=1024; download=2048; total=10737418240; expire=1798761600")
        self.end_headers()
        self.wfile.write(content)

    def log_message(self, *_):
        pass


class SilentProxy(socketserver.BaseRequestHandler):
    def handle(self):
        time.sleep(30)


if __name__ == "__main__":
    socketserver.ThreadingTCPServer.allow_reuse_address = True
    servers = [http.server.ThreadingHTTPServer(("127.0.0.1", 18080), Proxy),
               socketserver.ThreadingTCPServer(("127.0.0.1", 18081), Socks),
               socketserver.ThreadingTCPServer(("127.0.0.1", 18082), Socks),
               socketserver.ThreadingTCPServer(("127.0.0.1", 18083), SilentProxy),
               http.server.ThreadingHTTPServer(("127.0.0.1", 18787), Subscription)]
    for port, name in [(18084, "entry_a"), (18085, "entry_b")]:
        server = http.server.ThreadingHTTPServer(("127.0.0.1", port), Proxy)
        server.entry_name = name
        servers.append(server)
    for server in servers:
        server.daemon_threads = True
        threading.Thread(target=server.serve_forever, daemon=True).start()
    print("Emulator fixtures ready: HTTP 18080, SOCKS 18081, subscription 18787", flush=True)
    try:
        threading.Event().wait()
    finally:
        for server in servers:
            server.shutdown()
