#!/usr/bin/env python3
"""Create deployment-only secrets without printing them or replacing existing config."""
import argparse
import os
from pathlib import Path
import secrets


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", default="localhost", help="Browser-visible hostname or LAN address")
    parser.add_argument("--bind", default="127.0.0.1", help="Explicit interface for published web and WebRTC ports")
    parser.add_argument("--port", type=int, default=8090)
    args = parser.parse_args()
    if not 1 <= args.port <= 65535:
        parser.error("port must be between 1 and 65535")
    for value in (args.host, args.bind):
        if not value or any(c not in "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789.:-[]" for c in value):
            parser.error("host and bind must be plain hostnames or IP addresses")
    target = Path(__file__).resolve().parents[1] / "deploy" / ".env"
    host = args.host
    if ":" in host and not host.startswith("["):
        host = f"[{host}]"
    values = {
        "VISION_BIND": args.bind,
        "VISION_PORT": args.port,
        "VISION_PUBLIC_URL": f"http://{host}:{args.port}",
        "VISION_MEDIA_HOST": args.host.strip("[]") if args.host != "localhost" else "127.0.0.1",
        "VISION_SERVER_RECORDING_ENABLED": "false",
        "VISION_DB_PASSWORD": secrets.token_urlsafe(36),
        "VISION_MEDIA_SECRET": secrets.token_urlsafe(48),
        "VISION_SETUP_TOKEN": secrets.token_urlsafe(32),
    }
    try:
        fd = os.open(target, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    except FileExistsError:
        parser.exit(1, f"Existing configuration preserved: {target}\n")
    with os.fdopen(fd, "w", encoding="utf-8") as file:
        file.write("# Private installation configuration. Do not commit.\n")
        file.writelines(f"{key}={value}\n" for key, value in values.items())
    print(f"Created {target}; secrets are stored only in that file.")
    print("Run: docker compose --env-file deploy/.env -f deploy/compose.yml up -d --build")
    print(f"Open {values['VISION_PUBLIC_URL']} and use VISION_SETUP_TOKEN from deploy/.env for first-run setup.")


if __name__ == "__main__":
    main()
