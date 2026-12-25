"""Linux stress and parent-pipe lifecycle checks. Run integration.py first."""
import os
from pathlib import Path
import struct
import subprocess
import tempfile
import time

root = Path(__file__).resolve().parent
bundle = root / "target/archlens-m0.jar"
fixture = str(root / "fixture")
with tempfile.TemporaryDirectory() as work:
    subprocess.run(["javac", "-cp", bundle, "-d", work, root / "StandbyTest.java"], check=True)
    subprocess.run(["java", "-cp", os.pathsep.join((work, str(bundle))), "StandbyTest", fixture],
                   cwd=work, timeout=160, check=True)

# Simulate losing the parent pipe without sending the graceful shutdown frame.
for busy in (False, True):
    with subprocess.Popen(["java", "-jar", root / "target/kotlin-m0.jar", "--standby"],
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE) as worker:
        try:
            if worker.stdout.read(6) != b"\x00\x04M0/1":
                raise AssertionError("Handshake failed")
            if busy:
                path = fixture.encode("ascii")
                worker.stdin.write(struct.pack(">qH", 1, len(path)) + path)
                worker.stdin.flush()
                time.sleep(0.5)
            worker.stdin.close()
            status = worker.wait(timeout=10)
            if status != 0:
                raise AssertionError(f"Unclean EOF shutdown: {status}")
            print(f"EOF while busy={busy} terminated pid {worker.pid}")
        finally:
            if worker.poll() is None:
                worker.kill()
