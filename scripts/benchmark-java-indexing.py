#!/usr/bin/env python3
"""Measure Java indexing of a packaged ArchLens JAR on a pinned source tree.

Each run starts a fresh server with an empty cache, indexes the corpus once cold and then warm in the
same process. The corpus is this repository's production source at a fixed revision, so results stay
comparable while the code grows. Runs are sequential. Prints one JSON object. Linux only.

Usage: python3 scripts/benchmark-java-indexing.py target/archlens.jar [--runs 3] [--warm 2]
"""

import argparse
import json
import os
import platform
import re
import statistics
import subprocess
import tempfile
import time
from pathlib import Path

REPOSITORY = Path(__file__).resolve().parent.parent
CORPUS_REVISION = "ecdb198"
HEAP = "-Xmx1g"


class Server:
    """One server process, driven one request at a time as AGENTS.md requires."""

    def __init__(self, jar, directory):
        self.gc_log = directory / "gc.log"
        self.started = time.monotonic()
        self.errors = open(directory / "stderr.log", "w")
        self.process = subprocess.Popen(
            ["java", HEAP, f"-Xlog:gc,gc+heap+exit:file={self.gc_log}", "-jar", str(jar)],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=self.errors,
            cwd=directory,
            env={**os.environ, "ARCHLENS_CACHE_DIR": str(directory / "cache")},
        )
        self.id = 0
        self.call(
            "initialize",
            {
                "protocolVersion": "2025-11-25",
                "capabilities": {},
                "clientInfo": {"name": "benchmark", "version": "1"},
            },
        )
        self.startup = time.monotonic() - self.started
        self.send({"jsonrpc": "2.0", "method": "notifications/initialized", "params": {}})

    def send(self, message):
        self.process.stdin.write((json.dumps(message) + "\n").encode())
        self.process.stdin.flush()

    def call(self, method, params):
        self.id += 1
        self.send({"jsonrpc": "2.0", "id": self.id, "method": method, "params": params})
        line = self.process.stdout.readline()
        if not line:
            raise RuntimeError("server exited; see its stderr.log")
        return json.loads(line)["result"]

    def index(self, corpus):
        start = time.monotonic()
        result = self.call("tools/call", {"name": "index_workspace", "arguments": {"paths": [str(corpus)], "force": True}})
        elapsed = time.monotonic() - start
        if result.get("isError"):
            raise RuntimeError(result["content"][0]["text"])
        counts = {k: v for k, v in result["structuredContent"].items() if k.endswith("Count")}
        return elapsed, counts

    def peak_rss_mib(self):
        status = Path(f"/proc/{self.process.pid}/status").read_text()
        return int(re.search(r"VmHWM:\s+(\d+)", status).group(1)) / 1024

    def close(self):
        self.process.stdin.close()
        self.process.wait(timeout=30)
        self.errors.close()

    def peak_heap_mib(self):
        """Largest heap use seen before a collection or at exit."""
        log = self.gc_log.read_text()
        before = [int(value) for value in re.findall(r"(\d+)M->\d+M\(", log)]
        at_exit = [int(value) / 1024 for value in re.findall(r"used (\d+)K", log)]
        return max(before + at_exit)


def extract_corpus(directory):
    archive = subprocess.run(
        ["git", "-C", str(REPOSITORY), "archive", CORPUS_REVISION, "pom.xml", "src/main"],
        check=True,
        stdout=subprocess.PIPE,
    ).stdout
    corpus = directory / "archlens"
    corpus.mkdir()
    subprocess.run(["tar", "-x", "-C", str(corpus)], input=archive, check=True)
    return corpus


def summary(values):
    return {
        "median": round(statistics.median(values), 2),
        "min": round(min(values), 2),
        "max": round(max(values), 2),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path)
    parser.add_argument("--runs", type=int, default=3)
    parser.add_argument("--warm", type=int, default=2)
    arguments = parser.parse_args()
    jar = arguments.jar.resolve()

    startup, cold, warm, heap, rss, counts = [], [], [], [], [], []
    with tempfile.TemporaryDirectory(prefix="archlens-benchmark-") as temporary:
        root = Path(temporary)
        corpus = extract_corpus(root)
        for run in range(arguments.runs):
            directory = root / f"run-{run}"
            directory.mkdir()
            server = Server(jar, directory)
            startup.append(server.startup)
            for attempt in range(1 + arguments.warm):
                elapsed, found = server.index(corpus)
                (warm if attempt else cold).append(elapsed)
                counts.append(found)
            rss.append(server.peak_rss_mib())
            server.close()
            heap.append(server.peak_heap_mib())
    if any(found != counts[0] for found in counts):
        raise SystemExit(f"index results differ between runs: {counts}")

    java = subprocess.run(["java", "-version"], check=True, capture_output=True, text=True).stderr.splitlines()
    print(
        json.dumps(
            {
                "corpus": CORPUS_REVISION,
                "java": java[1] if len(java) > 1 else java[0],
                "platform": platform.platform(),
                "processors": os.cpu_count(),
                "heapOption": HEAP,
                "jarBytes": jar.stat().st_size,
                "runs": arguments.runs,
                "counts": counts[0],
                "startupSeconds": summary(startup),
                "coldSeconds": summary(cold),
                "warmSeconds": summary(warm),
                "peakHeapMiB": summary(heap),
                "peakRssMiB": summary(rss),
            },
            indent=2,
        )
    )


if __name__ == "__main__":
    main()
