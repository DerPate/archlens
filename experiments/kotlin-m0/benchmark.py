"""Compare one-shot and standby execution on a trusted ASCII source directory."""
import struct
import subprocess
import sys
import time
from pathlib import Path

root = str(Path(sys.argv[1]).resolve())
path = root.encode("ascii")
command = ["java", "-Xmx512m", "-jar", "target/kotlin-m0.jar"]
expected = None
for i in range(3):
    start = time.monotonic()
    facts = subprocess.check_output(command + ["--worker", root], timeout=90)
    print("fresh", i, time.monotonic() - start, flush=True)
    if expected is not None and facts != expected:
        raise AssertionError("Inconsistent facts")
    expected = facts

start = time.monotonic()
with subprocess.Popen(command + ["--standby"], stdin=subprocess.PIPE, stdout=subprocess.PIPE) as worker:
    try:
        if worker.stdout.read(6) != b"\x00\x04M0/1":
            raise AssertionError("Handshake failed")
        for i in range(1, 4):
            worker.stdin.write(struct.pack(">qH", i, len(path)) + path)
            worker.stdin.flush()
            job, size = struct.unpack(">qi", worker.stdout.read(12))
            if job != i or worker.stdout.read(size) != expected:
                raise AssertionError("Standby output mismatch")
            print("standby", i, worker.pid, time.monotonic() - start, flush=True)
            start = time.monotonic()
        status = Path(f"/proc/{worker.pid}/status")
        if status.exists():
            time.sleep(2)
            print("After 2s idle", [s for s in status.read_text().splitlines()
                                    if s.startswith(("VmRSS:", "VmHWM:", "Threads:"))])
        worker.stdin.write(bytes(8))
        worker.stdin.flush()
        if worker.wait(timeout=10):
            raise AssertionError("Worker shutdown failed")
    finally:
        if worker.poll() is None:
            worker.kill()
