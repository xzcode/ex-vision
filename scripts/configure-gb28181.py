#!/usr/bin/env python3
"""Create private, opt-in GB28181 bridge configuration; never starts a service."""
import argparse
import ipaddress
import os
from pathlib import Path
import re
import secrets


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--host', required=True, help='Private IPv4 address reachable by cameras')
    parser.add_argument('--image', required=True, help='Reviewed ZLMediaKit image with @sha256 digest')
    parser.add_argument('--server-id', default='34020000002000000001')
    parser.add_argument('--realm', default='3402000000')
    args = parser.parse_args()
    address = ipaddress.IPv4Address(args.host)
    if address.is_unspecified or address.is_multicast or address.is_link_local:
        parser.error('Use a camera-reachable unicast IPv4 address')
    if not re.fullmatch(r'[a-zA-Z0-9./:_-]+@sha256:[a-f0-9]{64}', args.image):
        parser.error('The bridge image must be pinned to its reviewed sha256 digest')
    if not re.fullmatch(r'\d{20}', args.server_id) or not re.fullmatch(r'\d{10,20}', args.realm):
        parser.error('Use a 20-digit server ID and 10–20 digit realm')
    root = Path(__file__).resolve().parent.parent
    directory = root / 'data/gb28181'
    directory.mkdir(parents=True, exist_ok=True, mode=0o700)
    paths = (root / 'deploy/.env.gb28181', directory / 'config.ini')
    if any(p.exists() for p in paths):
        parser.error('Existing GB28181 configuration was preserved; edit it explicitly to rotate credentials')
    secret = secrets.token_urlsafe(36)
    env = f'VISION_GB_ADVERTISED_IP={address}\nVISION_GB_SERVER_ID={args.server_id}\nVISION_GB_REALM={args.realm}\nVISION_GB_BRIDGE_IMAGE={args.image}\nVISION_GB_BRIDGE_SECRET={secret}\n'
    config = f'''[api]
apiDebug=0
secret={secret}
[general]
enableVhost=0
mediaServerId=ex-vision-gb
listen_ip=0.0.0.0
maxStreamWaitMS=15000
[protocol]
enable_rtsp=1
enable_hls=0
enable_hls_fmp4=0
enable_rtmp=0
enable_ts=0
enable_fmp4=0
enable_mp4=0
add_mute_audio=0
auto_close=0
[http]
port=8088
sslport=0
dirMenu=0
allow_origins=
[rtsp]
port=8555
sslport=0
directProxy=0
[rtmp]
port=0
sslport=0
[rtc]
port=0
tcpPort=0
[srt]
port=0
[rtp_proxy]
port=0
port_range=30000-30199
ps_pt=96
timeoutSec=30
dumpDir=
[hook]
enable=0
[shell]
port=0
[onvif]
port=0
'''
    written = []
    try:
        for path, content in zip(paths, (env, config)):
            fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            written.append(path)
            with os.fdopen(fd, 'w', encoding='utf-8') as output:
                output.write(content)
    except BaseException:
        for path in written:
            path.unlink(missing_ok=True)
        raise
    print('Created private GB28181 configuration. No services were started.')


if __name__ == '__main__':
    main()
