"""Private loopback listener inside the network namespace. No credentials."""

import selectors
import socket
import socketserver
import sys
import threading


class Relay(socketserver.BaseRequestHandler):
    def handle(self):
        with (
            socket.socket(socket.AF_UNIX) as upstream,
            selectors.DefaultSelector() as events,
        ):
            upstream.connect("/run/inference.sock")
            events.register(self.request, selectors.EVENT_READ, upstream)
            events.register(upstream, selectors.EVENT_READ, self.request)
            while True:
                for key, _ in events.select():
                    data = key.fileobj.recv(65536)
                    if not data:
                        return
                    key.data.sendall(data)


class Server(socketserver.ThreadingTCPServer):
    def handle_error(self, *args):
        pass


with Server(("127.0.0.1", 4183), Relay) as server:
    threading.Thread(target=server.serve_forever, daemon=True).start()
    import subprocess

    try:
        result = subprocess.run(sys.argv[1:], check=False)
    finally:
        server.shutdown()
    sys.exit(result.returncode)
