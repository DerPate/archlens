package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.model.EntrypointType;

/**
 * What makes a framework run a function it was given.
 *
 * @param type kind of entrypoint the function is
 * @param event what the function waits for, such as {@code Button.onClick}
 */
record Trigger(EntrypointType type, String event) {}
