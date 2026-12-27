#!/usr/bin/env python3
"""Fixed local fixture commands only; never accepts a destination, command, or credentials."""
import socketserver
import subprocess
import sys
from pathlib import Path

CONF = sys.argv[1]
PBX = ["sudo", "-n", "-u", sys.argv[2], "sh", "-c",
       'cd "$1" && shift && exec "$@"', "sh",
       str(Path(CONF).parent.parent / "run"), "asterisk", "-C", CONF, "-rx"]


def cli(command, timeout=5):
    return subprocess.run(PBX + [command], stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, check=True, timeout=timeout, text=True).stdout


class Handler(socketserver.StreamRequestHandler):
    def handle(self):
        self.request.settimeout(5)
        line = self.rfile.readline(64).strip()
        try:
            if line == b'registered':
                result = 'OK' if 'dlp-fixture/sip:' in cli('pjsip show contacts') else 'NO'
            elif line == b'originate':
                # CLI can wait until the endpoint answers; acknowledge queueing so Android may accept.
                subprocess.Popen(PBX + ['channel originate PJSIP/dlp-fixture extension inbound@fixture-generator'],
                                 stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                result = 'OK'
            elif line == b'idle':
                result = 'OK' if '0 active channels' in cli('core show channels').lower() else 'NO'
            else:
                result = 'NO'
        except (OSError, subprocess.SubprocessError):
            result = 'NO'
        self.wfile.write((result + '\n').encode('ascii'))


with socketserver.ThreadingTCPServer(('127.0.0.1', 15061), Handler) as server:
    server.serve_forever()
