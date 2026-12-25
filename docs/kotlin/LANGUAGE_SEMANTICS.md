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
