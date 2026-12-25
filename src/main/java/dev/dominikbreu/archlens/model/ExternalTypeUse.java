package dev.dominikbreu.archlens.model;

import dev.dominikbreu.archlens.model.ids.ComponentId;
import java.util.Set;
import java.util.TreeSet;

/** Use of a type that a supplied library declares, which is not part of the workspace. */
public class ExternalTypeUse {
    /** Component using the type. */
    public ComponentId componentId;
    /** Qualified name of the library type. */
    public String type;
    /** How the component uses the type, in the vocabulary of {@link Dependency#origins}. */
    public Set<String> origins = new TreeSet<>();

    /** Creates an empty use. */
    public ExternalTypeUse() {}
}
