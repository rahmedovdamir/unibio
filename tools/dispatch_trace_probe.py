"""Local OTLP verifier for one gRPC link; no network collector or metrics dependency."""

from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import threading
import time


def fields(data):
    # The OTLP envelope is protobuf. Skip wire types not needed for the path to spans.
    def varint(offset):
        value = 0
        for shift in range(0, 70, 7):
            byte = data[offset]
            offset += 1
            value |= (byte & 127) << shift
            if byte < 128:
                return value, offset
        raise ValueError("Invalid varint")

    offset = 0
    while offset < len(data):
        tag, offset = varint(offset)
        number, wire = tag >> 3, tag & 7
        if wire == 2:
            length, offset = varint(offset)
            end = offset + length
            if end > len(data):
                raise ValueError("Truncated message")
            yield number, data[offset:end]
            offset = end
        elif wire == 0:
            value, offset = varint(offset)
            yield number, value
        elif wire in (1, 5):
            offset += 8 if wire == 1 else 4
        else:
            raise ValueError("Invalid field")


class Collector:
    def __init__(self):
        self.payloads = []
        self.arrivals = 0
        self.cv = threading.Condition()

        def keep(payload):
            with self.cv:
                self.payloads.append(payload)
                self.cv.notify_all()

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def do_POST(self):
                collector.arrivals += 1
                try:
                    if self.path != "/v1/traces":
                        raise ValueError()
                    if self.headers.get("Transfer-Encoding", "").lower() == "chunked":
                        payload = bytearray()
                        while True:
                            chunk = int(self.rfile.readline(64).split(b";", 1)[0], 16)
                            if chunk == 0:
                                self.rfile.readline(64)
                                break
                            if chunk < 0 or len(payload) + chunk > 1048576:
                                raise ValueError()
                            payload += self.rfile.read(chunk)
                            if self.rfile.read(2) != b"\r\n":
                                raise ValueError()
                        keep(bytes(payload))
                    else:
                        size = int(self.headers.get("Content-Length", "0"))
                        if not 0 < size <= 1048576:
                            raise ValueError()
                        keep(self.rfile.read(size))
                except (ValueError, OSError):
                    self.send_error(400)
                    return
                self.send_response(200)
                self.send_header("Content-Type", "application/x-protobuf")
                self.send_header("Content-Length", "0")
                self.end_headers()

        collector = self
        self.httpd = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self.thread.start()

    @property
    def endpoint(self):
        return f"http://127.0.0.1:{self.httpd.server_port}/v1/traces"

    def verify(self, secrets):
        deadline = time.monotonic() + 15
        with self.cv:
            while time.monotonic() < deadline:
                decoded = self.spans()
                send = decoded.get(b"unibio.dispatch.authorize.client")
                receive = decoded.get(b"unibio.dispatch.authorize.server")
                if send and receive:
                    assert send[6] == 3 and receive[6] == 2
                    assert len(send[1]) == 16 and send[1] == receive[1]
                    assert len(send[2]) == 8 and send[2] == receive[4] and send[2] != receive[2]
                    assert 3 not in send and 3 not in receive  # no tracestate
                    assert all(secret.encode() not in payload for payload in self.payloads for secret in secrets if secret)
                    return
                self.cv.wait(timeout=max(0, deadline - time.monotonic()))
        raise AssertionError(f"Correlated OTLP client and server spans not received "
                             f"(requests={self.arrivals}, envelopes={len(self.payloads)}, client={bool(send)}, server={bool(receive)})")

    def spans(self):
        spans = {}
        # ExportTraceServiceRequest.resource_spans -> ResourceSpans.scope_spans -> ScopeSpans.spans.
        for payload in self.payloads:
            for tag, resource in fields(payload):
                if tag != 1:
                    continue
                for field, scope in fields(resource):
                    if field != 2:
                        continue
                    for slot, encoded in fields(scope):
                        if slot == 2:
                            span = dict(fields(encoded))
                            spans[span.get(5)] = span
        return spans

    def close(self):
        self.httpd.shutdown()
        self.httpd.server_close()
        self.thread.join(timeout=3)
