# ADR 0001 — Keep JVM indexing usable offline

**Status** Accepted for the Kotlin indexing design

[Decision index](README.md) · [Supporting evidence](../kotlin/FACTS.md)

## Context

A fresh checkout may lack private dependencies, generated sources or a working build. Users still need to discover declarations and understand which relationships the source establishes. The existing tool accepts project paths, and its response does not quantify unresolved references (F5).

## Decision

Index workspace sources and platform types without requiring network access or build execution. Accept an explicit classpath in the first release. Require explicit permission before any future build-assisted analysis.

Report processing completeness separately from resolution coverage. An offline run that processes every intended file can be complete even when some targets remain unresolved.

## Alternatives considered

- Require a successful build. This supplies richer classpath information but excludes repositories that cannot build locally.
- Guess missing targets from simple names. This increases apparent coverage at the cost of unreliable call paths and impact results.

## Consequences

Callers can inspect partial knowledge without executing project code. Frontends must preserve uncertainty, and consumers must distinguish a missing target from an absent dependency. Classpath availability becomes part of the evidence for a run.

## Verification

Index the same fixture offline and with an explicit classpath. Check that unrelated declarations survive, resolved coverage improves for the supplied dependency and missing types produce no fabricated edges. See [resolution rules](../kotlin/SYMBOL_RESOLUTION.md).
