"""Package an isolated worker, project the mixed fixture and query it over MCP."""

import json
import os
import shutil
import signal
import subprocess
import tempfile
import zipfile
from pathlib import Path

root = Path(__file__).resolve().parent
target = root / "target"
server = root.parents[1] / "target/archlens.jar"
bundle = target / "archlens-m0.jar"


def query(cache_env, cwd):
    proc = subprocess.Popen(
        ["java", "-jar", str(bundle)], cwd=cwd, env=cache_env,
        stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=None, text=True,
    )

    def send(method, params, request_id=None):
        msg = {"jsonrpc": "2.0", "method": method, "params": params}
        if request_id is not None:
            msg["id"] = request_id
        print(json.dumps(msg), file=proc.stdin, flush=True)
        if request_id is not None:
            reply = json.loads(proc.stdout.readline())
            if reply.get("id") != request_id or "error" in reply:
                raise AssertionError(reply)
            return reply["result"]

    def timeout(*_):
        raise TimeoutError("MCP response timed out")

    signal.signal(signal.SIGALRM, timeout)
    signal.alarm(30)
    try:
        send("initialize", {"protocolVersion": "2025-11-25", "capabilities": {},
                            "clientInfo": {"name": "m0", "version": "1"}}, 1)
        send("notifications/initialized", {})
        result = send("tools/call", {"name": "query_architecture_graph",
                      "arguments": {"action": "find_edges", "label": "CALLS"}}, 2)
        if result.get("isError"):
            raise AssertionError(result)
        edges = result["structuredContent"]["edges"]
        if len(edges) != 1:
            raise AssertionError(edges)
        edge = edges[0]
        if (edge["fromId"], edge["toId"], edge["label"]) != ("demo.Calls.kt", "demo.Transport", "CALLS"):
            raise AssertionError(edge)
        props = edge["properties"]
        if (props["fromMethod"], props["toMethod"], props["sourceLine"]) != ("runProbe", "send", 9):
            raise AssertionError(props)
        print("MCP", edges)
        proc.stdin.close()
        if proc.wait(timeout=10):
            raise AssertionError("MCP shutdown failed")
    finally:
        signal.alarm(0)
        if proc.poll() is None:
            proc.kill()
            proc.wait()


with tempfile.TemporaryDirectory() as work:
    subprocess.run(["javac", "-cp", server, "-d", work, root / "StandbyClient.java", root / "AnalysisThread.java", root / "Integration.java"], check=True)
    shutil.copyfile(server, bundle)
    with zipfile.ZipFile(bundle, "a") as jar:
        for name in ("StandbyClient.class", "Integration.class", "AnalysisThread.class"):
            jar.write(Path(work) / name, name)
        jar.write(target / "kotlin-m0.jar", "worker/kotlin-m0.jar")
    full = Path(work) / "full"
    shutil.copytree(root / "fixture", full)
    shutil.copytree(root / "optional", full, dirs_exist_ok=True)
    for embedded in ("standby", "true", "false"):
        env = dict(os.environ, ARCHLENS_CACHE_DIR=str(Path(work) / ("cache-" + embedded)))
        subprocess.run(["java", "-Dprobe.embedded=" + embedded,
                        "-Dprobe.standby=" + str(embedded == "standby").lower(), "-cp", bundle,
                        "Integration", root / "fixture", full],
                       cwd=work, env=env, check=True, timeout=60)
        query(env, work)
    print("Bundle bytes", bundle.stat().st_size)
