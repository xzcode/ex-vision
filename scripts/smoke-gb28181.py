#!/usr/bin/env python3
"""Real synthetic SIP device -> RTP/PS -> ZLMediaKit -> MediaMTX -> decoded HLS.

Every process/container is disposable and created by this script. No physical
camera or production service is contacted. Reports include the tested image digest.
"""
import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import secrets
import signal
import socket
import struct
import subprocess
import sys
import tempfile
import threading
import time
import urllib.parse
import urllib.request
import uuid

ROOT = Path(__file__).resolve().parents[1]
DEVICE = '34020000001320000001'
CHANNEL = '34020000001320000002'
SERVER = '34020000002000000001'
REALM = '3402000000'


def load_helpers():
    spec = importlib.util.spec_from_file_location('vision_media_smoke', ROOT / 'scripts/smoke-media.py')
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def free_port(kind=socket.SOCK_STREAM):
    with socket.socket(socket.AF_INET, kind) as s:
        s.bind(('127.0.0.1', 0))
        return s.getsockname()[1]


def sip_message(first, headers, body=''):
    encoded = body.encode('utf-8')
    lines = [first, *[f'{key}: {value}' for key, value in headers.items()], f'Content-Length: {len(encoded)}', '', '']
    return '\r\n'.join(lines).encode('ascii') + encoded


def sip_parse(packet):
    header, body = packet.split(b'\r\n\r\n', 1)
    lines = header.decode('ascii').split('\r\n')
    fields = dict((line.split(':', 1)[0].lower(), line.split(':', 1)[1].strip()) for line in lines[1:])
    assert len(body) == int(fields.get('content-length', '0'))
    return lines[0], fields, body.decode('utf-8')


def mpeg_crc(data):
    value = 0xffffffff
    for byte in data:
        value ^= byte << 24
        for _ in range(8):
            value = ((value << 1) ^ 0x04c11db7) & 0xffffffff if value & 0x80000000 else (value << 1) & 0xffffffff
    return value


def program_stream_map(stream_id):
    # MPEG-2 program_stream_map: one AVC elementary stream. FFmpeg's VOB
    # muxer emits a valid PS/PES stream but does not include a PSM for AVC.
    header = bytes.fromhex('000001bc000ee0ff00000004') + bytes([0x1b, stream_id, 0, 0])
    return header + struct.pack('!I', mpeg_crc(header))


class SyntheticDevice:
    def __init__(self, server_port, password, ffmpeg, work):
        self.socket = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.socket.bind(('127.0.0.1', 0))
        self.socket.settimeout(0.5)
        self.server = ('127.0.0.1', server_port)
        self.password, self.ffmpeg, self.work = password, ffmpeg, work
        self.sequence, self.sessions, self.failures = 10, {}, []
        self.closed = threading.Event()
        self.register()
        self.thread = threading.Thread(target=self.listen, daemon=True)
        self.thread.start()

    def headers(self, method):
        self.sequence += 1
        return {'Via': f'SIP/2.0/UDP 127.0.0.1:{self.socket.getsockname()[1]};rport;branch=z9hG4bK{uuid.uuid4().hex}',
                'From': f'<sip:{DEVICE}@{REALM}>;tag=synthetic', 'To': f'<sip:{SERVER}@{REALM}>',
                'Call-ID': uuid.uuid4().hex, 'CSeq': f'{self.sequence} {method}', 'Max-Forwards': '70',
                'Contact': f'<sip:{DEVICE}@127.0.0.1:{self.socket.getsockname()[1]}>'}

    def register(self):
        uri = f'sip:{REALM}'
        headers = self.headers('REGISTER')
        headers['Expires'] = '3600'
        self.socket.sendto(sip_message(f'REGISTER {uri} SIP/2.0', headers), self.server)
        self.socket.settimeout(10)
        first, response, _ = sip_parse(self.socket.recv(65507))
        assert first.startswith('SIP/2.0 401'), first
        challenge = dict(re.findall(r'(\w+)="([^"]*)"', response['www-authenticate']))
        nc, cnonce, nonce = '00000001', secrets.token_hex(12), challenge['nonce']
        md5 = lambda v: hashlib.md5(v.encode()).hexdigest()
        digest = md5(md5(f'{DEVICE}:{REALM}:{self.password}') + f':{nonce}:{nc}:{cnonce}:auth:' + md5(f'REGISTER:{uri}'))
        headers = self.headers('REGISTER')
        headers['Expires'] = '3600'
        headers['Authorization'] = f'Digest username="{DEVICE}", realm="{REALM}", nonce="{nonce}", uri="{uri}", response="{digest}", qop=auth, nc={nc}, cnonce="{cnonce}"'
        self.socket.sendto(sip_message(f'REGISTER {uri} SIP/2.0', headers), self.server)
        first, _, _ = sip_parse(self.socket.recv(65507))
        assert first.startswith('SIP/2.0 200'), first
        self.socket.settimeout(0.5)

    def respond(self, fields, body='', content_type=''):
        headers = {key: fields[key] for key in ('via', 'from', 'to', 'call-id', 'cseq')}
        if ';tag=' not in headers['to']:
            headers['to'] += ';tag=synthetic-answer'
        headers['Contact'] = f'<sip:{DEVICE}@127.0.0.1:{self.socket.getsockname()[1]}>'
        if content_type:
            headers['Content-Type'] = content_type
        self.socket.sendto(sip_message('SIP/2.0 200 OK', headers, body), self.server)

    def xml_response(self, body):
        headers = self.headers('MESSAGE')
        headers['Content-Type'] = 'Application/MANSCDP+xml'
        self.socket.sendto(sip_message(f'MESSAGE sip:{SERVER}@{REALM} SIP/2.0', headers, body), self.server)

    def listen(self):
        heartbeat = time.monotonic()
        try:
            while not self.closed.is_set():
                try:
                    packet, peer = self.socket.recvfrom(65507)
                except socket.timeout:
                    if time.monotonic() - heartbeat > 30:
                        self.xml_response(f'<Notify><CmdType>Keepalive</CmdType><SN>1</SN><DeviceID>{DEVICE}</DeviceID><Status>OK</Status></Notify>')
                        heartbeat = time.monotonic()
                    continue
                if peer != self.server:
                    continue
                first, fields, body = sip_parse(packet)
                if first.startswith('SIP/2.0'):
                    continue
                method = first.split(' ')[0]
                if method == 'MESSAGE':
                    self.respond(fields)
                    sn = re.search(r'<SN>(.*?)</SN>', body).group(1)
                    if '<CmdType>Catalog</CmdType>' in body:
                        self.xml_response(f'<Response><CmdType>Catalog</CmdType><SN>{sn}</SN><DeviceID>{DEVICE}</DeviceID><SumNum>1</SumNum><DeviceList Num="1"><Item><DeviceID>{CHANNEL}</DeviceID><Name>Synthetic PS camera</Name><Manufacturer>EX Vision fixture</Manufacturer><Status>ON</Status></Item></DeviceList></Response>')
                    elif '<CmdType>RecordInfo</CmdType>' in body:
                        begin = re.search(r'<StartTime>(.*?)</StartTime>', body).group(1)
                        end = re.search(r'<EndTime>(.*?)</EndTime>', body).group(1)
                        self.xml_response(f'<Response><CmdType>RecordInfo</CmdType><SN>{sn}</SN><DeviceID>{CHANNEL}</DeviceID><SumNum>1</SumNum><RecordList Num="1"><Item><DeviceID>{CHANNEL}</DeviceID><Name>Synthetic interval</Name><StartTime>{begin}</StartTime><EndTime>{end}</EndTime><Type>time</Type></Item></RecordList></Response>')
                elif method == 'INVITE':
                    port = int(re.search(r'^m=video (\d+) RTP/AVP 96', body, re.M).group(1))
                    ssrc = int(re.search(r'^y=(\d+)', body, re.M).group(1))
                    assert 'a=recvonly' in body
                    self.sessions.setdefault(fields['call-id'], {'port': port, 'ssrc': ssrc, 'stop': threading.Event(), 'process': None})
                    answer = f'v=0\r\no={DEVICE} 0 0 IN IP4 127.0.0.1\r\ns=Play\r\nc=IN IP4 127.0.0.1\r\nt=0 0\r\nm=video 32000 RTP/AVP 96\r\na=sendonly\r\na=rtpmap:96 PS/90000\r\ny={ssrc:010d}\r\n'
                    self.respond(fields, answer, 'application/sdp')
                elif method == 'ACK':
                    session = self.sessions.get(fields['call-id'])
                    if session and session['process'] is None:
                        session['process'] = False
                        threading.Thread(target=self.publish, args=(session,), daemon=True).start()
                elif method in ('BYE', 'CANCEL'):
                    self.respond(fields)
                    session = self.sessions.pop(fields['call-id'], None)
                    if session:
                        self.stop_session(session)
        except BaseException as error:
            if not self.closed.is_set():
                self.failures.append(str(error))

    def publish(self, session):
        log = (self.work / f'ps-publisher-{session["port"]}.log').open('wb')
        process = subprocess.Popen([self.ffmpeg, '-nostdin', '-hide_banner', '-loglevel', 'error', '-re', '-f', 'lavfi',
            '-i', 'testsrc2=size=320x240:rate=10', '-an', '-c:v', 'libx264', '-preset', 'ultrafast', '-tune', 'zerolatency',
            '-pix_fmt', 'yuv420p', '-bf', '0', '-g', '10', '-keyint_min', '10', '-f', 'vob', 'pipe:1'], stdout=subprocess.PIPE, stderr=log)
        session['process'] = process
        sequence = secrets.randbelow(65536)
        try:
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as rtp:
                first = True
                while not session['stop'].is_set() and not self.closed.is_set():
                    block = process.stdout.read(1200)
                    if not block:
                        break
                    if first:
                        first = False
                        assert block[:4] == bytes.fromhex('000001ba') and block[4] & 0xc0 == 0x40, 'Expected MPEG-2 PS pack'
                        pos = 14 + (block[13] & 7)
                        if block[pos:pos+4] == bytes.fromhex('000001bb'):
                            pos += 6 + int.from_bytes(block[pos+4:pos+6], 'big')
                        stream_id = block[pos+3]
                        assert 0xe0 <= stream_id <= 0xef, 'Expected video PES'
                        block = block[:pos] + program_stream_map(stream_id) + block[pos:]
                    for begin in range(0, len(block), 1200):
                        timestamp = int(time.monotonic()*90000) & 0xffffffff
                        header = struct.pack('!BBHII', 0x80, 96, sequence, timestamp, session['ssrc'])
                        rtp.sendto(header + block[begin:begin+1200], ('127.0.0.1', session['port']))
                        sequence = (sequence+1) & 0xffff
        except BaseException as error:
            if not session['stop'].is_set() and not self.closed.is_set():
                self.failures.append('PS publisher: '+str(error))
        finally:
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=3)
                except subprocess.TimeoutExpired:
                    process.kill()
            log.close()

    @staticmethod
    def stop_session(session):
        session['stop'].set()
        process = session.get('process')
        if process and process.poll() is None:
            process.terminate()

    def close(self):
        self.closed.set()
        for session in list(self.sessions.values()):
            self.stop_session(session)
        self.socket.close()
        self.thread.join(timeout=2)


def bridge_call(base, secret, operation, values=None):
    payload = urllib.parse.urlencode({'secret': secret, **(values or {})}).encode()
    request = urllib.request.Request(base+'/index/api/'+operation, data=payload, headers={'Content-Type': 'application/x-www-form-urlencoded'})
    with urllib.request.urlopen(request, timeout=6) as response:
        result = json.load(response)
    assert result.get('code') == 0, f'Bridge rejected {operation}'
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--image', default='zlmediakit/zlmediakit:master')
    parser.add_argument('--jar', type=Path, default=ROOT/'server/target/vision-server-0.9.0-SNAPSHOT.jar')
    parser.add_argument('--mediamtx', type=Path, default=ROOT/'.tools/mediamtx/mediamtx')
    parser.add_argument('--output', type=Path, default=ROOT/'.artifacts/gb28181-smoke')
    parser.add_argument('--ffmpeg', default='ffmpeg')
    parser.add_argument('--ffprobe', default='ffprobe')
    args = parser.parse_args()
    args.java, args.node, args.ui, args.browser = 'java', 'node', False, False
    args.jar, args.mediamtx, args.output = args.jar.resolve(), args.mediamtx.resolve(), args.output.resolve()
    helpers = load_helpers()
    container = 'ex-vision-gb-fixture-'+uuid.uuid4().hex[:12]
    failure, device, image_identity = None, None, []
    with tempfile.TemporaryDirectory(prefix='ex-vision-gb-') as temporary:
        smoke = helpers.Smoke(args, Path(temporary))
        try:
            smoke.setup_files()
            bridge_secret = secrets.token_urlsafe(36)
            sip_password = secrets.token_urlsafe(24)
            smoke.private_values.extend((bridge_secret, sip_password))
            sip_port, api_port, rtsp_port = free_port(socket.SOCK_DGRAM), free_port(), free_port()
            bridge_api = f'http://127.0.0.1:{api_port}'
            config = smoke.work/'bridge.ini'
            config.write_text(f'''[api]\napiDebug=0\nsecret={bridge_secret}\n[general]\nlisten_ip=127.0.0.1\nmediaServerId=ex-vision-synthetic\n[http]\nport={api_port}\nsslport=0\ndirMenu=0\n[rtsp]\nport={rtsp_port}\nsslport=0\ndirectProxy=0\n[rtmp]\nport=0\nsslport=0\n[protocol]\nenable_rtsp=1\nenable_hls=0\nenable_rtmp=0\nenable_mp4=0\nenable_ts=0\nenable_fmp4=0\nadd_mute_audio=0\n[rtp_proxy]\nport=0\nport_range=30000-30199\nps_pt=96\ntimeoutSec=30\n[rtc]\nport=0\ntcpPort=0\n[srt]\nport=0\n[shell]\nport=0\n[onvif]\nport=0\n''')
            config.chmod(0o600)
            subprocess.run(['docker','pull',args.image],check=True,timeout=240)
            image_identity=json.loads(subprocess.check_output(['docker','image','inspect','--format','{{json .RepoDigests}}',args.image],text=True))
            subprocess.run(['docker','run','-d','--rm','--name',container,'--network','host','--entrypoint','MediaServer','-v',f'{config}:/etc/exvision.ini:ro',args.image,'-c','/etc/exvision.ini'],check=True,capture_output=True,timeout=30)
            smoke.wait('real GB media bridge',lambda:bridge_call(bridge_api,bridge_secret,'getApiList'),timeout=45)
            smoke.env.update({'VISION_AI_ENABLED':'false','VISION_GB_ENABLED':'true','VISION_GB_BIND':'127.0.0.1',
                'VISION_GB_PORT':str(sip_port),'VISION_GB_ADVERTISED_IP':'127.0.0.1','VISION_GB_SERVER_ID':SERVER,
                'VISION_GB_REALM':REALM,'VISION_GB_BRIDGE_API':bridge_api,'VISION_GB_BRIDGE_SECRET':bridge_secret,
                'VISION_GB_BRIDGE_RTSP':f'rtsp://127.0.0.1:{rtsp_port}','VISION_GB_RTP_START':'30000','VISION_GB_RTP_END':'30199'})
            smoke.start('media',[str(args.mediamtx),str(smoke.media_config)])
            smoke.start_backend()
            smoke.request('/api/auth/setup',method='POST',body={'username':'smoke-admin','password':smoke.admin_password,'setupToken':smoke.setup_token},expected=(200,201))
            smoke.request('/api/gb28181/devices',method='PUT',body={'deviceId':DEVICE,'name':'Synthetic GB device','password':sip_password,'enabled':True,'timezone':'UTC'})
            smoke.request('/api/gb28181/devices',expected=(401,),use_session=False)
            device=SyntheticDevice(sip_port,sip_password,args.ffmpeg,smoke.work)
            smoke.check('synthetic SIP device authenticates against actual receiver')
            channels=smoke.request(f'/api/gb28181/devices/{DEVICE}/catalog',method='POST',body={})
            assert channels['channels'][0]['channelId']==CHANNEL
            smoke.check('GB catalog query persists actual UDP response')
            live=smoke.request(f'/api/gb28181/devices/{DEVICE}/channels/{CHANNEL}/play',method='POST',body={})
            smoke.camera_id=live['cameraId']
            camera=next(c for c in smoke.request('/api/cameras') if c['id']==smoke.camera_id)
            assert camera['rtspUrl'].startswith(f'rtsp://127.0.0.1:{rtsp_port}/rtp/exv_')
            camera['recordingMode']='CONTINUOUS'
            smoke.request(f'/api/cameras/{smoke.camera_id}',method='PUT',body=camera)
            stream=smoke.wait('GB PS/RTP pull ready',smoke.online_stream,timeout=70)
            smoke.private_values.append(stream['token'])
            smoke.wait('GB playable authenticated HLS',lambda:smoke.probe(stream['hlsUrl']),timeout=70)
            decoded=subprocess.run([args.ffmpeg,'-nostdin','-hide_banner','-loglevel','error','-i',stream['hlsUrl'],'-an','-frames:v','5','-f','framemd5','pipe:1'],capture_output=True,text=True,timeout=40)
            if decoded.returncode:
                raise AssertionError('GB HLS decoding failed: '+smoke.redact(decoded.stderr[-600:]))
            frames=[line for line in decoded.stdout.splitlines() if line and not line.startswith('#')]
            assert len(frames)==5, 'Expected five genuinely decoded video frames'
            smoke.request(f"http://127.0.0.1:{smoke.hls_port}/{stream['path']}/index.m3u8",expected=(401,),raw=True,use_session=False)
            smoke.check('actual FFmpeg PS over RTP traverses ZLMediaKit RTSP and authenticated MediaMTX HLS',decodedFrames=len(frames))
            segments=smoke.wait('GB recording index',lambda:smoke.query_recordings(),timeout=60)
            _,_,media=smoke.request(f"/api/recordings/{segments[0]['id']}/file",raw=True)
            recorded=smoke.work/'gb-recording.mp4';recorded.write_bytes(media);smoke.probe(recorded)
            smoke.check('GB video records to a valid indexed MP4')
            receiver=bridge_call(bridge_api,bridge_secret,'listRtpServer')
            assert receiver.get('data'), 'Live RTP receiver is missing'
            # Crash simulation preserves the journal but bypasses @PreDestroy.
            process=smoke.processes['server'];os.killpg(process.pid,signal.SIGKILL);process.wait(timeout=10);smoke.processes.pop('server')
            smoke.reset_client();smoke.start_backend()
            smoke.request('/api/auth/login',method='POST',body={'username':'smoke-admin','password':smoke.admin_password})
            smoke.wait('owned RTP receiver cleaned after crash',lambda:not bridge_call(bridge_api,bridge_secret,'listRtpServer').get('data'),timeout=35)
            assert not smoke.request('/api/gb28181/sessions')
            current=next(c for c in smoke.request('/api/cameras') if c['id']==smoke.camera_id)
            assert not current['enabled']
            smoke.check('crash restart retires journaled RTP receiver and disables only its owned camera')
            assert not device.failures, '; '.join(device.failures)
        except BaseException as error:
            failure=error
        finally:
            if device:
                device.close()
            logs=subprocess.run(['docker','logs',container],capture_output=True,text=True,timeout=10)
            (smoke.work/'bridge.log').write_text(logs.stdout+logs.stderr)
            smoke.logs['bridge']=smoke.work/'bridge.log'
            for publisher_log in smoke.work.glob('ps-publisher-*.log'):
                smoke.logs[publisher_log.stem]=publisher_log
            subprocess.run(['docker','rm','-f',container],capture_output=True,timeout=20)
            smoke.finish(failure)
            report_path=args.output/'result.json'
            report=json.loads(report_path.read_text());report.update({'suite':'gb28181-real-media','imageDigests':image_identity,'physicalCameraTested':False})
            report_path.write_text(json.dumps(report,indent=2))
        if failure:
            print('FAIL '+smoke.redact(failure),file=sys.stderr)
            return 1
    return 0


if __name__=='__main__':
    sys.exit(main())
