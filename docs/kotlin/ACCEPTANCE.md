# MQTT Discover acceptance record

[Kotlin indexing](../KOTLIN_INDEXING.md) · First release checks passed in M10

## Assessment workspaces

| Workspace | Path | HEAD at assessment |
| --- | --- | --- |
| ArchLens | `/home/dominik/archlens` | `84fcea6` |
| MQTT Discover | `/mnt/c/Users/domin/git/mqtt-discover` | `2e61ec0` |

Windows location is `C:\Users\domin\git\mqtt-discover`. Run commands from ArchLens in WSL using Java 25 and Maven. Check local changes before starting.

## Baseline

MQTT Discover is a single-module Kotlin/JVM 2.4.21 Compose Desktop application targeting Java 25. It uses Gradle Kotlin DSL, plugin aliases in `gradle/libs.versions.toml`, and HiveMQ MQTT 3 and 5 clients. The desktop main class is `app.mqttdiscover.MainKt`. Other Gradle tasks specify load-test main classes, so selecting the first mainClass assignment would pick the wrong entrypoint.

The existing packaged JAR exceeded a 30-second timeout on the Windows checkout. The cause was not established. A local copy of the real sources and Gradle configuration without build output completed successfully. The MCP results were:

| Measurement | Observed |
| --- | --- |
| Production Kotlin files | 202 |
| Tracked Kotlin files outside production | 165 test, 7 loadtest, 1 loadtestTest |
| list_apps | mqtt-discover, unknown technology and packaging |
| Components, entrypoints, interfaces, runtime flows | 0 each |
| query_architecture_graph summary | 1 Application vertex, 0 edges |

This measured an existing JAR. Rebuild before comparing changes. File counts may change with the external checkout.

## Live acceptance checks

Rebuild with `mvn package`. Use the sequential MCP handshake in [AGENTS.md](../../AGENTS.md) for every run. Run the JAR by absolute path in a temporary working directory to isolate the cache. Use subprocess.Popen with stderr inherited or sent to a file. Send initialize, notifications/initialized, then one request at a time. Inspect structuredContent and check isError. Pass workspaceId when returned.

Try the real checkout first. To reproduce the smaller Linux-local baseline use:

```bash
project=/mnt/c/Users/domin/git/mqtt-discover
snapshot="$(mktemp -d)/mqtt-discover"
mkdir -p "$snapshot"
cp -r "$project"/{src,gradle,build.gradle.kts,settings.gradle.kts,gradle.properties} "$snapshot/"
find "$snapshot/src/main" -type f -name '*.kt' | wc -l
```

Pass the absolute checkout or snapshot directory in the paths array of index_workspace. Keep the external checkout out of automated tests. Use small independent fixtures for regression coverage.

| MCP check | Expected evidence by M10 unless marked later |
| --- | --- |
| list_apps and query_architecture_graph summary | One Kotlin/JVM application with components and relationships |
| find_entrypoints | Production Main.kt main() at line 40 in the measured checkout, excluding load-test runners |
| find_components | AppGraph, ConnectionManager, SubscriptionManager, MqttConnection and both HiveMQ implementations |
| get_component_dependencies | SubscriptionManager depends on ConnectionManager and, with the appropriate explicit classpath, CoroutineScope |
| call_flow | main calls Logging.configureProviders, ConfigLocation.logDirectory, DisplayScale.apply and constructs AppGraph |
| find_entrypoints and call_flow | M13 — HiveMq5Connection.kt client.publishes callback at line 71 forwards a MessageRecord to listener.onMessage |
| trace_data_flow | M13 — Outbound publish reaches client.publish at line 168 in HiveMq5Connection.kt. Check MQTT 3 separately |
| render_architecture_view | A usable architecture diagram backed by graph queries |

All checks pass, see [M10](#m10-release-gate) and [M13](#m13-frameworks). `scripts/check-kotlin-acceptance.py` runs them.

## Run record

For each run record both revisions, dirty working trees, platform, filesystem, classpath mode, JAR build, elapsed time, memory, discovered and failed files, graph counts, diagnostics and the evidence for each check. Recheck source locations when the external revision changes. Keep timeouts as separate observations. A Linux-local success does not explain a Windows-mount timeout.

## M0 worker only

On 2026-12-25 the [worker](../../experiments/kotlin-m0/README.md) scanned MQTT Discover at HEAD `2e61ec0` using Java 25, a 512 MiB heap limit, no project classpath and a fresh JVM per run. Both inputs contained the same production Kotlin source tree.

| Input | Process wall time | FILE rows | CALL rows |
| --- | ---: | ---: | ---: |
| Windows mount, src/main/kotlin | 18.95 s | 202 | 130 |
| Linux-local copy under /tmp | 11.08 s | 202 | 130 |

Maximum child RSS across both runs was approximately 557 MiB. The counts cover files and zero-parameter member targets found inside top-level functions. They do not measure total call coverage. These single observations exclude build detection, the parent JVM, projection and MCP. The original full-checkout timeout remains unexplained.

## Repeated source scans with Kotlin 2.5.0

Using the Windows-mounted production source directory from the earlier run, the isolated benchmark processed five requests in one JVM with a 512 MiB heap limit. Scan times were 26.05, 19.33, 19.62, 15.52 and 15.14 seconds. Heap after requested collection rose from 23.99 to 24.15 MiB. All five runs emitted 3,542 CALL lines and the JVM exited normally.

These lines include unresolved call expressions inside top-level functions. The earlier worker count covered only selected resolved targets. These counts use different definitions. Concurrent diagnostic work also limits timing comparisons.

## Standby worker comparison

M0 on Java 25 with Kotlin 2.5.0 and a 512 MiB child heap limit. [Benchmark](../../experiments/kotlin-m0/benchmark.py) ran the same source root in three fresh processes followed by three jobs in one standby process. Output matched byte for byte within each comparison.

| Source root | Fresh processes (seconds) | First standby job | Warm jobs |
| --- | --- | --- | --- |
| Mixed fixture | 3.75, 4.30, 4.33 | 4.23 s | 0.35 s, 0.28 s |
| MQTT Discover, Windows-mounted production Kotlin | 26.95, 30.18, 26.90 | 32.24 s | 19.21 s, 16.69 s |

The MQTT warm mean was 17.95 s versus 28.01 s fresh, about 36% lower. Across all three requests including startup the totals were 68.14 s and 84.04 s respectively. Fresh calls include process shutdown. Standby measurements end at receipt of the complete result. Some tests ran concurrently. These small samples cover worker extraction only and cannot establish production budgets.

The small fixture worker still used 390,876 KiB RSS after two idle seconds. This is a process reading, not live heap. Evaluate idle eviction on representative projects before choosing a default.

## M2 discovery

On 2026-12-25 the packaged server registered MQTT Discover as one application with technology `kotlin` and packaging `jar`. Discovery at `2e61ec0`, extracted with `git archive`, lists 202 production Kotlin files, all below `src/main`. The other 173 tracked Kotlin files are excluded. No Spoon model is built. Components and entrypoints stayed at zero until [M6](#m6-declarations).

| `index_workspace` on the Windows-mounted checkout at `92c3b57` | Observed |
| --- | ---: |
| After routing, before the descriptor fix | 27.5 s, 28.1 s |
| After the descriptor fix | 5.4 s |

Stack samples attributed about 85% of the slower runs to `PersistenceTopologyExtractor`, which walked `.git`, `build` and `site/node_modules` in search of XML descriptors. It now prunes these directories. This walk is a likely contributor to the 30-second timeout in the [baseline](#baseline). The original run was not reproduced. Remaining time is mostly file system access during discovery.

## M6 declarations

On 2026-12-25 the packaged server indexed the Windows-mounted checkout at `92c3b57` without a classpath and without changing it. It found 572 components and one entrypoint: `main` in `src/main/kotlin/app/mqttdiscover/Main.kt` line 40, marked primary through the Compose Desktop `mainClass`.

| `index_workspace` | Time | Server RSS | Worker RSS |
| --- | ---: | ---: | ---: |
| Second call | 23.1 s | 335 MiB | 796 MiB |
| Third call | 21.9 s | 336 MiB | 855 MiB |

## M10 release gate

On 2026-12-25 the packaged server passed every check due by M10 against `92c3b57`, before and after a restart. The Linux-local copy came from `git archive`. The checkout was only read.

```sh
python3 scripts/check-kotlin-acceptance.py target/archlens.jar /mnt/c/Users/domin/git/mqtt-discover
python3 scripts/check-kotlin-acceptance.py target/archlens.jar "$snapshot" kotlinx-coroutines-core-jvm-1.11.0.jar
```

| Measurement | Windows mount | Linux-local | Linux-local with coroutines |
| --- | ---: | ---: | ---: |
| First index, including worker start | 47.9 s | 26.7 s | 30.5 s |
| Second index | 30.2 s | 11.5 s | 13.9 s |
| Of it, analyzing Kotlin | 23.0 s | 10.0 s | 12.3 s |
| Of it, finding sources | 4.1 s | 0.02 s | 0.03 s |
| Kotlin files processed | 202 of 202 | 202 of 202 | 202 of 202 |
| Components / nodes / edges | 572 / 615 / 6,560 | 572 / 615 / 6,560 | 572 / 638 / 6,754 |
| References resolved | 22,096 | 22,096 | 23,178 |
| Inferred / ambiguous / unresolved | 231 / 477 / 5,817 | 231 / 477 / 5,817 | 204 / 393 / 4,906 |
| Server / worker RSS after the second index | 520 / 944 MiB | 500 / 892 MiB | 760 / 912 MiB |

Storage changes the time but not the graph. Each figure is one run.

### Residual risks

- A client that gives a call less than about a minute can time out on the first index of a project of this size on a Windows mount. Progress is reported, but not every client extends its limit. A second call is faster, because the worker is then running.
- `render_architecture_view` shows up to 500 components by default. For this project that is a diagram of 2,940 lines. `maxNodes: 18` gave a readable one.
- About a fifth of the references stay unresolved without libraries, mostly Compose and HiveMQ. Calls through them are missing from the graph, and `get_index_diagnostics` reports the count.
- The [worker budgets](COMPATIBILITY.md#m10-check-against-the-worker-budgets) were raised in M10 and are at the edge of what is acceptable.
- Only Linux under WSL2 was tested. The server has not been run natively on Windows or macOS.
- MCP clients were simulated at protocol level for four protocol versions. No third-party client was driven.
- The worker's dependencies are not covered by Dependabot, the dependency check or the SBOM of the main build.

## M13 frameworks

On 2026-12-27 the packaged server passed every check of the script, including those for M13, against the same revision `92c3b57`. The checkout was only read. "With libraries" adds coroutines, Compose and HiveMQ JARs.

| Check | Result |
| --- | --- |
| MQTT 5 callback | `MESSAGING_CONSUMER`, HiveMq5Connection.kt line 71, `mqtt5.publishes`; `call_flow` reaches `onMessage` |
| MQTT 3 callback | The same for HiveMq3Connection.kt line 61, `mqtt3.publishes` |
| Registration | No call from either constructor to `onMessage`, only `REGISTERS` edges to the callbacks |
| MQTT 5 and 3 publishing | A click handler's values reach `client.publish` at HiveMq5Connection.kt line 168 and HiveMq3Connection.kt line 142. Both are `ambiguous`, because `MqttConnection` has three implementations |
| Compose | One `UI_ROOT`, the content of `application`; 115 `UI_EVENT` entrypoints without libraries, 120 with |

| Measurement | Windows mount | Linux-local | Linux-local with libraries |
| --- | ---: | ---: | ---: |
| First index, including worker start | 52.6 s | 34.0 s | 33.8 s |
| Second index | 34.1 s | 17.2 s | 18.8 s |
| Of it, analyzing Kotlin | 22.7 s | 10.8 s | 10.2 s |
| Nodes / edges | 8,796 / 26,250 | 8,796 / 26,250 | 9,043 / 26,527 |
| Data-flow paths | 76 | 76 | 79 |
| Server / worker RSS after the second index | 967 / 982 MiB | 959 / 928 MiB | 941 / 910 MiB |

Analysis takes as long as in M10. The remaining increase comes from the graph, which now has 130 entrypoints with their flows instead of one. Together the two processes need up to 1,949 MiB for this project, about 480 MiB more than in M10. Each figure is one run.
