"""Run the shaded M0 probe on alternating source sets in one JVM."""

import resource
import shutil
import subprocess
import tempfile
import time
from pathlib import Path

root = Path(__file__).resolve().parent
jar = root / "target/kotlin-m0.jar"
expected = [
    "DECL Calls.kt#publish (value: String)",
    "DECL Calls.kt#publish (value: Int)",
    "DECL Calls.kt#runProbe ()",
    'CALL Calls.kt#runProbe publish("hello") -> demo.publish(kotlin.String)',
    "CALL Calls.kt#runProbe publish(42) -> demo.publish(kotlin.Int)",
    "CALL Calls.kt#runProbe send() -> demo.Transport.send()",
]

with tempfile.TemporaryDirectory() as tmp:
    full = Path(tmp) / "full"
    shutil.copytree(root / "fixture", full)
    shutil.copytree(root / "optional", full, dirs_exist_ok=True)
    inputs = [full, root / "fixture"] * 5 + [full]
    start = time.monotonic()
    # This is a standalone line-oriented probe, independent of the MCP server.
    output = subprocess.run(
        ["java", "-Xmx512m", "-jar", str(jar)],
        input="".join(f"{path}\n" for path in inputs),
        text=True,
        stdout=subprocess.PIPE,
        timeout=45,
        check=True,
    ).stdout
    elapsed = time.monotonic() - start
    lines = iter(output.splitlines())
    for i, path in enumerate(inputs):
        target = "demo.Extra.notifyListener()" if path == full else "UNRESOLVED"
        for want in expected + ["CALL Calls.kt#runProbe notifyListener() -> " + target]:
            actual = next(lines, None)
            if actual != want:
                raise AssertionError(f"scan {i}: expected {want!r}, got {actual!r}")
        marker, duration, heap = next(lines).split()
        if marker != "DONE":
            raise AssertionError(marker)
        print(f"scan {i}: {duration} ms, heap after GC {int(heap) / 2**20:.1f} MiB")
    if list(lines):
        raise AssertionError("Unexpected trailing output")
    rss = resource.getrusage(resource.RUSAGE_CHILDREN).ru_maxrss
    print(f"{elapsed:.2f} s total, peak RSS {rss / 1024:.1f} MiB, JAR {jar.stat().st_size} bytes")
