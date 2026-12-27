#!/usr/bin/env python3
"""Run the live acceptance checks of docs/kotlin/ACCEPTANCE.md against a packaged ArchLens JAR.

Indexes a checkout of MQTT Discover, which is only read, restarts the server and repeats the queries. Prints
one JSON object and exits with 1 if a check fails. Give libraries as further arguments to check types they
supply. Linux only.

Usage: python3 scripts/check-kotlin-acceptance.py target/archlens.jar PROJECT [LIBRARY.jar ...]
"""

import importlib.util
import json
import sys
import tempfile
import time
from pathlib import Path

sys.dont_write_bytecode = True
spec = importlib.util.spec_from_file_location("bench", Path(__file__).with_name("benchmark-kotlin-indexing.py"))
bench = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bench)

COMPONENTS = [
    "AppGraph",
    "ConnectionManager",
    "SubscriptionManager",
    "MqttConnection",
    "HiveMq3Connection",
    "HiveMq5Connection",
]
RECEIVES = {
    ("mqtt3.publishes", "HiveMq3Connection.kt", 61),
    ("mqtt5.publishes", "HiveMq5Connection.kt", 71),
}
PUBLISHES = {("HiveMq3Connection.kt", 142), ("HiveMq5Connection.kt", 168)}
CALLS = ["configureProviders", "logDirectory", "apply", "AppGraph"]


def tool(server, name, **arguments):
    result = server.call("tools/call", {"name": name, "arguments": arguments})
    if result.get("isError"):
        raise RuntimeError(f"{name}: {result['content'][0]['text']}")
    return result["structuredContent"], result["content"][0]["text"]


def queries(server, libraries):
    """Answers of the ordinary tools, and which of the expected ones are missing."""
    checks = {}
    apps = tool(server, "list_apps")[0]["apps"]
    checks["one Kotlin application"] = [app["properties"].get("technology") for app in apps] == ["kotlin"]

    mains = tool(server, "find_entrypoints", type="MAIN_METHOD", language="kotlin")[0]["entrypoints"]
    lines = [(m["properties"]["sourceFile"].split("/")[-1], m["properties"]["sourceLine"]) for m in mains]
    checks["only the production main"] = lines == [("Main.kt", 40)]

    components = tool(server, "find_components")[0]["components"]
    by_name = {component["name"]: component["id"] for component in components}
    checks["components"] = all(name in by_name for name in COMPONENTS)

    depends = tool(server, "get_component_dependencies", componentId=by_name["SubscriptionManager"])[1]
    checks["SubscriptionManager uses ConnectionManager"] = "ConnectionManager" in depends
    if libraries:
        checks["SubscriptionManager uses CoroutineScope"] = "kotlinx.coroutines.CoroutineScope" in depends

    steps, flow = tool(server, "call_flow", entrypointId=mains[0]["id"])
    checks["calls of main"] = all(name in flow for name in CALLS) and "sequenceDiagram" in flow

    # MQTT 3 and 5 are separate implementations: each receives and publishes on its own.
    consumers = tool(server, "find_entrypoints", type="MESSAGING_CONSUMER")[0]["entrypoints"]
    received = {
        (c["properties"]["path"], c["properties"]["sourceFile"].split("/")[-1], c["properties"]["sourceLine"])
        for c in consumers
    }
    checks["MQTT callbacks"] = received == RECEIVES
    checks["MQTT callbacks forward to the listener"] = len(consumers) == 2 and all(
        "onMessage" in tool(server, "call_flow", entrypointId=c["id"])[1] for c in consumers
    )
    checks["registering is no delivery"] = not any(
        edge["properties"]["fromMethod"] == "<init>" and edge["properties"].get("toMethod") == "onMessage"
        for edge in tool(
            server,
            "query_architecture_graph",
            action="find_edges",
            label="CALLS",
            filters={"fromMethod": "<init>"},
            limit=50000,
        )[0]["edges"]
    )
    paths = tool(server, "trace_data_flow")[0]["paths"]
    sent = {
        (sink["evidence"]["sourceFile"].split("/")[-1], sink["evidence"]["sourceLine"])
        for path in paths
        for sink in path["sinks"]
        if sink["kind"] == "messaging"
    }
    checks["MQTT publishing"] = sent == PUBLISHES
    roots = tool(server, "find_entrypoints", type="UI_ROOT")[0]["entrypoints"]
    events = tool(server, "find_entrypoints", type="UI_EVENT")[0]["entrypoints"]
    checks["Compose UI"] = len(roots) == 1 and len(events) > 50

    view = tool(server, "render_architecture_view")[1]
    checks["architecture view"] = "flowchart" in view and "-->" in view
    summary = tool(server, "query_architecture_graph", action="summary")[0]
    return checks, {
        "nodes": summary["nodeCount"],
        "edges": summary["edgeCount"],
        "components": len(components),
        "callFlowSteps": len(steps["steps"]),
        "viewLines": view.count("\n"),
        "uiEvents": len(events),
        "dataFlowPaths": len(paths),
    }


def main():
    jar, project, libraries = Path(sys.argv[1]).resolve(), Path(sys.argv[2]), sys.argv[3:]
    with tempfile.TemporaryDirectory() as name:
        first = bench.Server(jar, Path(name) / "run")
        times = []
        for _ in range(2):
            started = time.monotonic()
            index = tool(first, "index_workspace", paths=[str(project)], classpath=libraries)[0]
            times.append(round(time.monotonic() - started, 1))
        checks, counts = queries(first, libraries)
        report = tool(first, "get_index_diagnostics")[0]
        memory = bench.snapshot(first)
        first.close()

        # The cache belongs to the working directory, so this has to be the same one.
        restarted = bench.Server(jar, Path(name) / "run")
        reloaded = queries(restarted, libraries)
        checks["same answers after a restart"] = reloaded == (checks, counts)
        restarted.close()
    checks["complete"] = index["status"] == "complete"
    print(
        json.dumps(
            {
                "seconds": times,
                "coverage": index["coverage"],
                "stageMillis": report["stageMillis"],
                "diagnostics": report["diagnosticCount"],
                "counts": counts,
                "processes": memory,
                "failed": [check for check, passed in checks.items() if not passed],
                "passed": [check for check, passed in checks.items() if passed],
            },
            indent=2,
        )
    )
    sys.exit(0 if all(checks.values()) else 1)


if __name__ == "__main__":
    main()
