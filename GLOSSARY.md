# ArchLens

ArchLens describes application architecture from evidence in a workspace.

## Language

**Mixed-language application**:
One application with production sources in both Java and Kotlin. Its dependencies and calls can cross the language boundary in either direction.

**Analysis coverage**:
The extent to which ArchLens examined the intended sources and resolved their relationships. Discovering every file alone does not establish complete coverage.

**Confirmed relationship**:
An architectural connection whose evidence establishes the stated target. A confirmed call to an interface alone does not establish which implementation runs.

**Inferred relationship**:
An architectural connection supported by indirect evidence that leaves the target uncertain.

**Ambiguous reference**:
A reference with multiple plausible targets and insufficient evidence to select one.

**Unresolved reference**:
A reference for which ArchLens cannot identify any reliable target.

**Callable identity**:
What distinguishes a function, method or constructor from other declarations, including overloads and extension functions. Java and Kotlin references to the same declaration share one identity.

**Source owner**:
The declaration or file that groups a callable in an architecture view. A top-level Kotlin function belongs to its source file, even when Java callers use a generated class name.

**Workspace component**:
An architectural element declared in the indexed production sources. Its declaration kind describes how it is defined and its architectural role describes its responsibility.

**External type**:
A referenced type supplied outside the indexed production sources. An **unresolved reference** alone does not establish that the type is external.

**Dependency origin**:
The source construct that establishes a dependency, such as a constructor parameter, property, instantiation or invocation. A pair of components may have several dependency origins.

**Index snapshot**:
The architecture and coverage information produced by one indexing run for a workspace.

**Active snapshot**:
The **index snapshot** used by default for a workspace. A newer partial result can exist while an earlier complete snapshot remains active.
