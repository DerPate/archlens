#!/usr/bin/env python3
"""Measure Kotlin indexing of a packaged ArchLens JAR: latency, memory and threads of both processes.

One server indexes a workspace many times, as an agent does while editing. The workspace is generated,
so it is the same everywhere: a module with Kotlin and a few Java files. Alternatively give --project.
Afterwards the retained heap is read, which forces a collection and therefore stays out of the timed
part. Finally several servers index at once. Prints one JSON object. Linux only.

Usage: python3 scripts/benchmark-kotlin-indexing.py target/archlens.jar [--jobs 100] [--files 200]
"""

import argparse
import json
import os
import re
import statistics
import subprocess
import tempfile
import threading
import time
from pathlib import Path

SOURCE = """package bench.p{group}

import java.time.Instant

data class Order{n}(val id: String, val at: Instant, val lines: List<Line{n}>)

data class Line{n}(val product: String, var amount: Int)

interface Repository{n} {{
    fun find(id: String): Order{n}?
    fun save(order: Order{n})
}}

class OrderService{n}(private val repository: Repository{n}) {{
    private val seen = mutableMapOf<String, Instant>()

    fun place(id: String, amounts: Map<String, Int>): Order{n} {{
        val lines = amounts.entries.filter {{ it.value > 0 }}.map {{ Line{n}(it.key, it.value) }}
        val order = Order{n}(id, Instant.now(), lines)
        repository.save(order)
        seen[id] = order.at
        return order
    }}

    fun total(id: String): Int = repository.find(id)?.lines?.sumOf {{ it.amount }} ?: 0

    companion object {{
        fun create(repository: Repository{n}) = OrderService{n}(repository)
    }}
}}

fun Order{n}.describe(): String = lines.joinToString {{ line -> "${{line.product}}: ${{line.amount}}" }}
"""


def generate(root, files):
    for n in range(files):
        group = n // 20
        directory = root / f"src/main/kotlin/bench/p{group}"
        directory.mkdir(parents=True, exist_ok=True)
        (directory / f"Orders{n}.kt").write_text(SOURCE.format(n=n, group=group))
    directory = root / "src/main/java/bench/web"
    directory.mkdir(parents=True)
    for n in range(files // 20):
        (directory / f"Controller{n}.java").write_text(
            f"package bench.web;\npublic class Controller{n} {{\n"
            f"    private final bench.p{n}.OrderService{n * 20} service;\n"
            f"    Controller{n}(bench.p{n}.OrderService{n * 20} service) {{ this.service = service; }}\n"
            f"    int total(String id) {{ return service.total(id); }}\n}}\n"
        )


def status(pid):
    """Current RSS in MiB and thread count, or zeros once the process is gone."""
    try:
        text = Path(f"/proc/{pid}/status").read_text()
        rss = re.search(r"VmRSS:\s+(\d+)", text)
        return (int(rss[1]) / 1024 if rss else 0, int(re.search(r"Threads:\s+(\d+)", text)[1]))
    except (FileNotFoundError, ProcessLookupError):
        return (0, 0)


class Server:
    """One server process, driven one request at a time as AGENTS.md requires."""

    def __init__(self, jar, directory, options=()):
        directory.mkdir(exist_ok=True)
        started = time.monotonic()
        self.errors = open(directory / "stderr.log", "w")
        self.process = subprocess.Popen(
            ["java", "-Xmx1g", *options, "-jar", str(jar)],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=self.errors,
            cwd=directory,
            env={**os.environ, "ARCHLENS_CACHE_DIR": str(directory / "cache")},
        )
        self.id = 0
        client = {"name": "benchmark", "version": "1"}
        self.call("initialize", {"protocolVersion": "2025-11-25", "capabilities": {}, "clientInfo": client})
        self.startup = time.monotonic() - started
        self.send({"jsonrpc": "2.0", "method": "notifications/initialized", "params": {}})

    def send(self, message):
        self.process.stdin.write((json.dumps(message) + "\n").encode())
        self.process.stdin.flush()

    def call(self, method, params):
        self.id += 1
        self.send({"jsonrpc": "2.0", "id": self.id, "method": method, "params": params})
        return json.loads(self.process.stdout.readline())["result"]

    def index(self, project):
        started = time.monotonic()
        result = self.call("tools/call", {"name": "index_workspace", "arguments": {"paths": [str(project)], "force": True}})
        elapsed = time.monotonic() - started
        text = result["content"][0]["text"]
        if result.get("isError") or "Warning" in text:
            raise RuntimeError(text)
        return elapsed, result["structuredContent"]

    def worker(self):
        children = Path(f"/proc/{self.process.pid}/task/{self.process.pid}/children").read_text().split()
        for task in Path(f"/proc/{self.process.pid}/task").iterdir():
            try:
                children += (task / "children").read_text().split()
            except FileNotFoundError:
                pass  # The thread ended meanwhile.
        return int(children[0])

    def close(self):
        self.process.stdin.close()
        self.process.wait(timeout=30)
        self.errors.close()


class Peak(threading.Thread):
    """Samples the summed RSS of processes and keeps the highest value."""

    def __init__(self, pids):
        super().__init__(daemon=True)
        self.pids, self.value, self.done = pids, 0, threading.Event()

    def run(self):
        while not self.done.wait(0.05):
            self.value = max(self.value, sum(status(pid)[0] for pid in self.pids()))


def snapshot(server):
    parent, child = status(server.process.pid), status(server.worker())
    return {
        "serverRssMiB": round(parent[0]),
        "workerRssMiB": round(child[0]),
        "serverThreads": parent[1],
        "workerThreads": child[1],
    }


def retained(pid):
    """Heap still in use after a full collection, in MiB."""
    subprocess.run(["jcmd", str(pid), "GC.run"], check=True, capture_output=True)
    histogram = subprocess.run(["jcmd", str(pid), "GC.class_histogram"], check=True, capture_output=True, text=True)
    return round(int(re.search(r"^Total\s+\d+\s+(\d+)", histogram.stdout, re.M)[1]) / 2**20, 1)


def summary(values):
    ordered = sorted(values)
    return {
        "median": round(statistics.median(ordered), 2),
        "p95": round(ordered[int(len(ordered) * 0.95) - 1], 2),
        "max": round(ordered[-1], 2),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("jar", type=Path)
    parser.add_argument("--jobs", type=int, default=100)
    parser.add_argument("--files", type=int, default=200, help="generated Kotlin files")
    parser.add_argument("--project", type=Path, help="index this directory instead, which is only read")
    parser.add_argument("--concurrent", type=int, default=3, help="servers in the last part")
    parser.add_argument("--idle", type=float, default=10, help="seconds to wait before the idle reading")
    options = parser.parse_args()
    jar = options.jar.resolve()

    with tempfile.TemporaryDirectory() as name:
        directory = Path(name)
        project = options.project
        if project is None:
            project = directory / "project"
            generate(project, options.files)
        report = {"jobs": options.jobs, "jarBytes": jar.stat().st_size}

        server = Server(jar, directory / "one")
        report["startupSeconds"] = round(server.startup, 2)
        first = []

        def both():
            return [server.process.pid] + first

        peak = Peak(both)
        peak.start()
        times, points = [], {}
        for job in range(1, options.jobs + 1):
            elapsed, counts = server.index(project)
            times.append(elapsed)
            if not first:
                first.append(server.worker())
            elif server.worker() != first[0]:
                raise RuntimeError("The worker was replaced")
            if job in (1, 10, options.jobs):
                points[f"afterJob{job}"] = snapshot(server)
        peak.done.set()
        report["counts"] = {key: value for key, value in counts.items() if key != "workspaceId"}
        report["firstJobSeconds"] = round(times[0], 2)
        report["secondJobSeconds"] = round(times[1], 2)
        report["laterJobSeconds"] = summary(times[10:] or times[1:])
        report["peakCombinedRssMiB"] = round(peak.value)
        time.sleep(options.idle)
        points["idle"] = snapshot(server)
        report["processes"] = points
        report["retainedHeapMiB"] = {"server": retained(server.process.pid), "worker": retained(first[0])}
        started = time.monotonic()
        server.close()
        report["shutdownSeconds"] = round(time.monotonic() - started, 2)

        servers = [Server(jar, directory / f"many{n}") for n in range(options.concurrent)]
        durations = []

        def index(target):
            durations.append(target.index(project)[0])

        threads = [threading.Thread(target=index, args=(target,)) for target in servers]
        for thread in threads:
            thread.start()
        for thread in threads:
            thread.join()
        report["concurrentServers"] = {
            "servers": options.concurrent,
            "slowestFirstJobSeconds": round(max(durations), 2),
            "summedRssMiB": round(sum(sum(status(pid)[0] for pid in (s.process.pid, s.worker())) for s in servers)),
        }
        for target in servers:
            target.close()
    print(json.dumps(report, indent=2))


if __name__ == "__main__":
    main()
