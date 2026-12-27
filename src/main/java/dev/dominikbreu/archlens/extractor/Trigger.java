package dev.dominikbreu.archlens.extractor;

import dev.dominikbreu.archlens.model.EntrypointType;

/**
 * What makes a framework run a function it was given.
 *
 * @param type kind of entrypoint the function is
 * @param event what the function waits for, such as {@code Button.onClick}
 * @param topic destination of the messages it receives, or {@code null} if unknown or not about messages
 */
record Trigger(EntrypointType type, String event, String topic) {}
