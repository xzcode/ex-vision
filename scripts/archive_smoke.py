"""Exercise actual ONVIF replay media against explicitly synthetic local fixtures.

The SOAP fixture describes a recording. The RTSP adapter verifies ONVIF replay
headers, then feeds authenticated synthetic video from the existing MediaMTX
fixture. This validates bytes, authentication and process cleanup, not physical
camera archive accuracy or support for arbitrary device recording gaps.
"""
import datetime as dt
import http.server
import socket
import socketserver
import subprocess
import threading
import urllib.parse
import xml.etree.ElementTree as ET


class ReplayFixture:
    def __init__(self, smoke):
        self.smoke = smoke
        self.play_requests = []
        self.failures = []
        self.methods, self.reply_codes = [], []
        self.rtp_bytes = 0
        self.sockets = set()
        self.lock = threading.Lock()
        self.closing = False
        owner = self

        class Rtsp(socketserver.BaseRequestHandler):
            def handle(self):
                upstream = socket.create_connection(("127.0.0.1", smoke.upstream_port), timeout=5)
                self.request.settimeout(15)
                upstream.settimeout(15)
                with owner.lock:
                    owner.sockets.update((self.request, upstream))

                def forward(source, target, request):
                    try:
                        with source.makefile("rb") as stream:
                            while not owner.closing:
                                first = stream.read(1)
                                if not first:
                                    break
                                if first == b"$":
                                    head = stream.read(3)
                                    if len(head) != 3:
                                        break
                                    length = int.from_bytes(head[1:], "big")
                                    body = stream.read(length)
                                    if len(body) != length:
                                        break
                                    target.sendall(first + head + body)
                                    if not request:
                                        owner.rtp_bytes += length
                                    continue
                                first_line = first + stream.readline(8192)
                                if not first_line.endswith(b"\r\n"):
                                    raise AssertionError("Malformed RTSP fixture start line")
                                headers = []
                                for _ in range(64):
                                    line = stream.readline(8192)
                                    if line == b"\r\n":
                                        break
                                    if not line.endswith(b"\r\n") or b":" not in line:
                                        raise AssertionError("Malformed RTSP fixture header")
                                    key, value = line[:-2].split(b":", 1)
                                    headers.append((key.decode("ascii").lower(), value.strip().decode("utf-8")))
                                else:
                                    raise AssertionError("RTSP fixture header limit")
                                values = dict(headers)
                                length = int(values.get("content-length", "0"))
                                if length < 0 or length > 131072:
                                    raise AssertionError("RTSP fixture body limit")
                                body = stream.read(length)
                                if len(body) != length:
                                    break
                                if request:
                                    method = first_line.split(b" ", 1)[0].decode("ascii")
                                    owner.methods.append(method)
                                    if method == "PLAY":
                                        owner.play_requests.append(dict(values))
                                        assert values.get("require") == "onvif-replay"
                                        assert values.get("rate-control") == "no"
                                        assert values.get("range", "").startswith("clock=")
                                    headers = [(key, value) for key, value in headers if key not in ("require", "rate-control", "range")]
                                    if method == "PLAY":
                                        headers.append(("range", "npt=0.000-"))
                                else:
                                    owner.reply_codes.append(first_line.split(b" ", 2)[1].decode("ascii"))
                                    # MediaMTX may advertise its listening port. Keep the fixture's origin opaque.
                                    old = f"127.0.0.1:{smoke.upstream_port}"
                                    new = f"127.0.0.1:{owner.rtsp.server_address[1]}"
                                    headers = [(key, value.replace(old, new)) for key, value in headers]
                                    if values.get("content-type", "").startswith("application/sdp"):
                                        body = body.replace(old.encode(), new.encode())
                                headers = [(key, value) for key, value in headers if key != "content-length"]
                                wire = first_line + b"".join(f"{key}: {value}\r\n".encode() for key, value in headers)
                                target.sendall(wire + f"Content-Length: {len(body)}\r\n\r\n".encode() + body)
                    except OSError:
                        pass
                    except (AssertionError, ValueError) as error:
                        owner.failures.append(str(error))
                    finally:
                        for sock in (source, target):
                            try:
                                sock.shutdown(socket.SHUT_RDWR)
                            except OSError:
                                pass

                response_thread = threading.Thread(target=forward, args=(upstream, self.request, False), daemon=True)
                response_thread.start()
                try:
                    forward(self.request, upstream, True)
                finally:
                    upstream.close()
                    response_thread.join(timeout=2)
                    with owner.lock:
                        owner.sockets.discard(self.request)
                        owner.sockets.discard(upstream)

        class TcpServer(socketserver.ThreadingTCPServer):
            daemon_threads = True
            allow_reuse_address = True

        self.rtsp = TcpServer(("127.0.0.1", 0), Rtsp)
        self.rtsp_thread = threading.Thread(target=self.rtsp.serve_forever, daemon=True)
        self.rtsp_thread.start()

        class Soap(http.server.BaseHTTPRequestHandler):
            def log_message(self, *_args):
                pass

            def do_POST(self):
                length = int(self.headers.get("Content-Length", "0"))
                if length < 1 or length > 65536:
                    self.send_error(400)
                    return
                document = ET.fromstring(self.rfile.read(length))
                envelope_body = document.find("{http://www.w3.org/2003/05/soap-envelope}Body")
                operation = list(envelope_body)[0].tag.split("}")[-1]
                if operation == "GetSystemDateAndTime":
                    body = "<GetSystemDateAndTimeResponse/>"
                elif operation == "GetServices":
                    origin = f"http://127.0.0.1:{owner.soap.server_port}"
                    body = "<GetServicesResponse>" + "".join(
                        f"<Service><Namespace>http://www.onvif.org/ver10/{namespace}/wsdl</Namespace><XAddr>{origin}/{path}</XAddr></Service>"
                        for namespace, path in (("media", "media"), ("search", "search"), ("replay", "replay"))) + "</GetServicesResponse>"
                elif operation == "FindRecordings":
                    body = "<FindRecordingsResponse><SearchToken>synthetic-search</SearchToken></FindRecordingsResponse>"
                elif operation == "GetRecordingSearchResults":
                    body = "<GetRecordingSearchResultsResponse><ResultList><SearchState>Completed</SearchState>" + owner.recording_info() + "</ResultList></GetRecordingSearchResultsResponse>"
                elif operation == "GetRecordingInformation":
                    body = "<GetRecordingInformationResponse>" + owner.recording_info() + "</GetRecordingInformationResponse>"
                elif operation == "GetReplayUri":
                    body = f"<GetReplayUriResponse><Uri>rtsp://127.0.0.1:{owner.rtsp.server_address[1]}/synthetic</Uri></GetReplayUriResponse>"
                elif operation == "EndSearch":
                    body = "<EndSearchResponse/>"
                else:
                    self.send_error(400)
                    return
                response = ('<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"><s:Body>' + body + '</s:Body></s:Envelope>').encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/soap+xml")
                self.send_header("Content-Length", str(len(response)))
                self.end_headers()
                self.wfile.write(response)

        self.soap = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Soap)
        self.soap_thread = threading.Thread(target=self.soap.serve_forever, daemon=True)
        self.soap_thread.start()

    def recording_info(self):
        return "<RecordingInformation><RecordingToken>synthetic-recording</RecordingToken><Source><Name>Synthetic camera archive</Name></Source><EarliestRecording>2001-01-01T00:00:00Z</EarliestRecording><LatestRecording>2099-01-01T00:00:00Z</LatestRecording><RecordingStatus>Recording</RecordingStatus></RecordingInformation>"

    def close(self):
        self.closing = True
        with self.lock:
            for sock in self.sockets:
                try:
                    sock.shutdown(socket.SHUT_RDWR)
                    sock.close()
                except OSError:
                    pass
        for server, thread in ((self.rtsp, self.rtsp_thread), (self.soap, self.soap_thread)):
            server.shutdown()
            server.server_close()
            thread.join(timeout=3)


def verify(smoke):
    fixture = ReplayFixture(smoke)
    camera = None
    try:
        camera = smoke.request("/api/cameras", method="POST", body={
            "name": "Synthetic ONVIF archive", "groupName": "Verification",
            "rtspUrl": f"rtsp://127.0.0.1:{smoke.upstream_port}/synthetic", "subStreamUrl": "",
            "onvifUrl": f"http://127.0.0.1:{fixture.soap.server_port}/device",
            "username": "fixture", "password": smoke.camera_secret, "enabled": True,
            "recordingMode": "OFF", "retentionDays": 1, "timezone": "UTC",
            "scheduleStart": "00:00", "scheduleEnd": "23:59", "scheduleDays": [1, 2, 3, 4, 5, 6, 7]}, expected=(201,))
        base = f"/api/cameras/{camera['id']}/archive"
        catalog = smoke.request(base + "/recordings")
        assert catalog["complete"] and catalog["recordings"][0]["token"] == "synthetic-recording"
        start = dt.datetime.now(dt.timezone.utc).replace(microsecond=0) - dt.timedelta(seconds=5)
        end = start + dt.timedelta(seconds=3)
        ticket = smoke.request(base + "/replay", method="POST", body={
            "recordingToken": "synthetic-recording", "start": start.isoformat(), "end": end.isoformat()})
        assert ticket["url"].startswith(base + "/replay/")
        smoke.request(ticket["url"], expected=(401,), use_session=False, raw=True)
        status, headers, payload = smoke.request(ticket["url"], raw=True)
        assert status == 200 and "video/mp4" in headers.get("Content-Type", "")
        assert len(payload) > 2048 and b"ftyp" in payload[:64], f"Replay produced no MP4; methods={fixture.methods}; statuses={fixture.reply_codes}; fixture_errors={fixture.failures}"
        output = smoke.work / "onvif-replay-fixture.mp4"
        output.write_bytes(payload)
        probe = smoke.probe(output)
        assert probe["streams"][0]["codec_name"] == "h264"
        decode = subprocess.run([smoke.args.ffmpeg, "-hide_banner", "-loglevel", "error", "-i", str(output),
            "-frames:v", "3", "-progress", "pipe:1", "-nostats", "-f", "null", "-"], capture_output=True, timeout=20)
        assert decode.returncode == 0, "Replay output could not be decoded"
        frames = max((int(line.split("=", 1)[1]) for line in decode.stdout.decode().splitlines() if line.startswith("frame=")), default=0)
        assert frames >= 3, "Replay contained fewer than three decodable video frames"
        assert not fixture.failures, fixture.failures
        expected_range = "clock=" + start.strftime("%Y%m%dT%H%M%S.000Z") + "-" + end.strftime("%Y%m%dT%H%M%S.000Z")
        assert fixture.play_requests and fixture.play_requests[0].get("range") == expected_range
        assert fixture.rtp_bytes > 1024
        smoke.request(ticket["url"], expected=(404,), raw=True)
        smoke.check("ONVIF replay clock range produces authenticated decodable MP4 from actual RTSP", bytes=len(payload), framesDecoded=frames)
    finally:
        try:
            if camera:
                smoke.request("/api/cameras/" + camera["id"], method="DELETE", expected=(204, 404))
        finally:
            fixture.close()
