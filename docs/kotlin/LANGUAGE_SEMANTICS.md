# Kotlin architectural semantics

[Kotlin indexing](../KOTLIN_INDEXING.md) · Design target

These rules describe the target model. The first release captures ownership, identities and basic dependencies and calls. M11–M13 add execution and data-flow behavior as evidence becomes available.

## Components and entrypoints

- Register each named production type as a workspace component, including interfaces, data classes, sealed types, standalone objects, enums and value classes. Keep declaration kind separate from architectural role. Views may filter types by relevance.
- Preserve companion identity for resolution and group companion members under the enclosing component in architecture views.
- Attribute extension functions to their declaring owner and record the receiver separately. For example, `MessageRecord.toJson` declared in `MessageExtensions.kt` belongs to that file.
- Discover every valid production main, including alternatives. Mark a primary entrypoint only when supported by applicable build metadata. Test conflicting desktop and load-test main settings.
- Keep framework detectors separate from generic language analysis. Share detection across frontends where evidence is equivalent, such as Spring annotations. Detect frameworks by name, but not ordinary libraries.

## Properties and dependencies

Record property ownership, constructor origin, mutability, storage, delegation and accessors independently. A top-level property can also be mutable and delegated. Preserve read and write sites and distinguish accessor behavior from direct storage access.

Preserve each dependency's origin across both languages. In `Publisher(private val connection: MqttConnection)`, retain constructor and property evidence. In `publish(message: MessageRecord)`, distinguish the parameter type, construction of a `MessageEncoder` and calls to `encode` and `publish`. Structural dependencies alone do not prove execution.

Represent referenced external types separately from workspace components. Include them in dependency queries and allow diagrams to filter them. Test `CoroutineScope` with and without a supplied classpath. Missing resolution alone cannot establish that a type is external.

## Nested callables and execution

Assign deterministic identities and source locations to lambdas and anonymous functions. Preserve their enclosing callable and registration context. Registering a callback with a client must not by itself imply an immediate call to `listener.onMessage`.

Distinguish synchronous invocation, coroutine launch, suspension, callback registration and execution, stream emission and collection, and event publication and consumption. Only emit execution relationships supported by evidence. Test that a direct `repository.save` call remains distinguishable from the same call inside `scope.launch`.

Since M12 an edge leads from the code that passes a function on to that function:

| Execution | Edge | When the function runs | Examples |
| --- | --- | --- | --- |
| absent | `CALLS` | Before the call returns | `forEach`, `let`, functions of the workspace that call their parameter |
| `suspending` | `CALLS` | Before the call returns, possibly after a suspension | Suspend functions |
| `composed` | `CALLS` | When Compose describes the screen, any number of times | Composable functions, content lambdas |
| `launched` | `CALLS` | On its own, started by the call | `LaunchedEffect` |
| `deferred` | `REGISTERS` | If the result is used | `derivedStateOf`, `snapshotFlow` |
| `registered` | `REGISTERS` | Unknown | `launch`, `collect`, `thread`, operations of sequences and Java streams, callbacks of any library, functions kept in a property |

Functions of the workspace count as what they do with their parameter, across any number of steps. For libraries only the compiler's word counts: a lambda given to an inline function runs in place, and every other function is `registered`. There is deliberately no table of what single libraries do, so an execution may be hidden but is never invented. The price is that calls and values inside coroutines, collected flows, sequences and threads are not followed.

What a library call returns is judged by its signature. A generic function that promises a `T` takes it from what holds or returns a `T`, so `also` returns its receiver and `let` the result of its lambda. If the types do not tell, the result depends on everything the call is given. A delegate such as `lazy` runs the only function that can supply its value.

If a file imports a missing library's package as a whole, such as `androidx.compose.material3.*`, its names stay unresolved and Compose entrypoints behind them are missing. Pass the library in `classpath` to resolve them. Java files may import Kotlin packages and static members as a whole; a name found in several of them is ambiguous.

Frameworks are kept apart from these rules. `ComposeLibrary` names a [Trigger](../../src/main/java/dev/dominikbreu/archlens/extractor/Trigger.java) for a function Compose is given. The trigger follows the function back to where it is written, through any wrapper, and makes that function an entrypoint. The registering code keeps only a `REGISTERS` edge. Its rules use plain names, so they work without Compose on the classpath.
