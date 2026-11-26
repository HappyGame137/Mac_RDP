#!/usr/bin/env python3
"""Serve the RDP app's current update over HTTPS."""
import argparse
import json
import re
import shutil
import socket
import ssl
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path


def current_release(directory: Path) -> tuple[dict, Path | None]:
    try:
        metadata = json.loads((directory / "version.json").read_text(encoding="utf-8"))
        code = metadata["versionCode"]
        name = metadata["versionName"]
        notes = metadata["notes"]
        size = metadata["sizeBytes"]
        digest = metadata["sha256"]
        if (type(code) is not int or code < 1 or not isinstance(name, str) or not name
                or not isinstance(notes, str) or type(size) is not int
                or not 0 < size <= 200 * 1024 * 1024
                or not isinstance(digest, str) or not re.fullmatch("[0-9a-f]{64}", digest)):
            return {"available": False}, None
        apk = directory / f"rdp-{code}.apk"
        if not apk.is_file() or apk.stat().st_size != size:
            return {"available": False}, None
    except (OSError, ValueError, KeyError, TypeError):
        return {"available": False}, None

    return {
        "available": True,
        "versionCode": code,
        "versionName": name,
        "notes": notes,
        "sizeBytes": size,
        "sha256": digest,
        "downloadPath": f"/download/{apk.name}",
    }, apk


def handler_for(directory: Path) -> type[BaseHTTPRequestHandler]:
    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            self.respond(send_body=True)

        def do_HEAD(self):
            self.respond(send_body=False)

        def respond(self, send_body):
            release, apk = current_release(directory)
            if self.path == "/v1/app/version":
                payload = json.dumps(release, ensure_ascii=False).encode("utf-8")
                self.headers_for("application/json; charset=utf-8", len(payload))
                if send_body:
                    self.wfile.write(payload)
            elif apk is not None and self.path == release["downloadPath"]:
                try:
                    stream = apk.open("rb")
                except OSError:
                    self.send_error(404)
                    return
                with stream:
                    self.headers_for("application/vnd.android.package-archive", release["sizeBytes"])
                    if send_body:
                        shutil.copyfileobj(stream, self.wfile)
            else:
                self.send_error(404)

        def headers_for(self, media_type, size):
            self.send_response(200)
            self.send_header("Content-Type", media_type)
            self.send_header("Content-Length", str(size))
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.end_headers()

    return Handler


class HttpsServer(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, address, handler, tls):
        self.tls = tls
        self.connection_slots = threading.BoundedSemaphore(16)
        if ":" in address[0]:
            self.address_family = socket.AF_INET6
        super().__init__(address, handler)

    def server_bind(self):
        if self.address_family == socket.AF_INET6:
            dual_stack = self.server_address[0] == "::"
            self.socket.setsockopt(socket.IPPROTO_IPV6, socket.IPV6_V6ONLY, int(not dual_stack))
        super().server_bind()

    def get_request(self):
        client, address = super().get_request()
        try:
            client.settimeout(20)
            return self.tls.wrap_socket(client, server_side=True, do_handshake_on_connect=False), address
        except (OSError, ValueError):
            client.close()
            raise

    def process_request(self, request, client_address):
        if not self.connection_slots.acquire(blocking=False):
            self.shutdown_request(request)
            return
        try:
            super().process_request(request, client_address)
        except BaseException:
            self.connection_slots.release()
            raise

    def process_request_thread(self, request, client_address):
        try:
            super().process_request_thread(request, client_address)
        finally:
            self.connection_slots.release()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--directory", type=Path, required=True)
    parser.add_argument("--bind", default="127.0.0.1")
    parser.add_argument("--port", default=18445, type=int)
    parser.add_argument("--certificate", required=True)
    parser.add_argument("--key", required=True)
    options = parser.parse_args()
    tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    tls.minimum_version = ssl.TLSVersion.TLSv1_2
    tls.load_cert_chain(options.certificate, options.key)
    with HttpsServer((options.bind, options.port), handler_for(options.directory), tls) as server:
        server.serve_forever()


if __name__ == "__main__":
    main()
