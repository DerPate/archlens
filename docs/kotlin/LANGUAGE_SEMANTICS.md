# Kotlin architectural semantics

[Kotlin indexing](../KOTLIN_INDEXING.md) · Design target

These rules describe the target model. The first release captures ownership, identities and basic dependencies and calls. M11–M13 add execution and data-flow behavior as evidence becomes available.

## Components and entrypoints

- Register each named production type as a workspace component, including interfaces, data classes, sealed types, standalone objects, enums and value classes. Keep declaration kind separate from architectural role. Views may filter types by relevance.
- Preserve companion identity for resolution and group companion members under the enclosing component in architecture views.
- Attribute extension functions to their declaring owner and record the receiver separately. For example, `MessageRecord.toJson` declared in `MessageExtensions.kt` belongs to that file.
- Discover every valid production main, including alternatives. Mark a primary entrypoint only when supported by applicable build metadata. Test conflicting desktop and load-test main settings.
- Keep framework detectors separate from generic language analysis. Share detection across frontends where evidence is equivalent, including Spring annotations and HiveMQ calls.

## Properties and dependencies

Record property ownership, constructor origin, mutability, storage, delegation and accessors independently. A top-level property can also be mutable and delegated. Preserve read and write sites and distinguish accessor behavior from direct storage access.

Preserve each dependency's origin across both languages. In `Publisher(private val connection: MqttConnection)`, retain constructor and property evidence. In `publish(message: MessageRecord)`, distinguish the parameter type, construction of a `MessageEncoder` and calls to `encode` and `publish`. Structural dependencies alone do not prove execution.

Represent referenced external types separately from workspace components. Include them in dependency queries and allow diagrams to filter them. Test `CoroutineScope` with and without a supplied classpath. Missing resolution alone cannot establish that a type is external.

## Nested callables and execution

Assign deterministic identities and source locations to lambdas and anonymous functions. Preserve their enclosing callable and registration context. A HiveMQ `publishes` registration must not by itself imply an immediate call to `listener.onMessage`.

Distinguish synchronous invocation, coroutine launch, suspension, callback registration and execution, stream emission and collection, and event publication and consumption. Only emit execution relationships supported by evidence. Test that a direct `repository.save` call remains distinguishable from the same call inside `scope.launch`.

Since M12 an edge leads from the code that passes a function on to that function:

| Execution | Edge | When the function runs | Examples |
| --- | --- | --- | --- |
| absent | `CALLS` | Before the call returns | `forEach`, `runBlocking`, `StateFlow.update` |
| `suspending` | `CALLS` | Before the call returns, possibly after a suspension | Suspend functions, `withContext`, the code of a cold flow for its collector |
| `composed` | `CALLS` | When Compose describes the screen, any number of times | Composable functions, content lambdas |
| `launched` | `CALLS` | On its own, started by the call | `launch`, `async`, `thread`, `launchIn` on a cold flow, `LaunchedEffect` |
| `collected` | `REGISTERS` | For each value, whenever one arrives | `collect` on a `StateFlow` or a flow of unknown origin |
| `deferred` | `REGISTERS` | If the result is used | `flow { }`, `map` on a flow, `lazy`, comparators, `launch(start = LAZY)` |
| `registered` | `REGISTERS` | Unknown | Callbacks of other libraries, functions kept in a property |

Functions of the workspace count as what they do with their parameter, across any number of steps. `KotlinLibraries` lists what libraries do. Anything it does not know is `registered`, so a missing entry hides an execution but never invents one. Names decide if a library is missing from the classpath, together with the import.

Operations of a sequence or Java stream are `deferred` too, unless the same function goes on to an operation that needs the result, such as `toList` or `forEach`. Then they have run when that returns. A `for` loop over a sequence, or a caller that uses a returned one, is not recognized and leaves them `deferred`.

If a file imports a missing library's package as a whole, `KnownNames` in the worker lists what coroutines, flows, Compose and HiveMQ have in it. Calls found that way are `inferred`. Other names stay unresolved, because they could as well be generated code. Java files may import Kotlin packages and static members as a whole; a name found in several of them is ambiguous.

Frameworks are kept apart from these rules. `ComposeLibrary` and `HiveMqCalls` name a [Trigger](../../src/main/java/dev/dominikbreu/archlens/extractor/Trigger.java) for a function they are given. The trigger follows the function back to where it is written, through any wrapper, and makes that function an entrypoint. The registering code keeps only a `REGISTERS` edge. The rules of `ComposeLibrary` use plain names. Those of `HiveMqCalls` need the values of the surrounding code, so Java would need such values before it can share them.
