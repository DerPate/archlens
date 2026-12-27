package dev.dominikbreu.archlens.extractor.frontend.wire;

import java.nio.charset.StandardCharsets;

/**
 * One message.
 *
 * @param type what the message says
 * @param job id of the job it belongs to, or 0
 * @param body content, depending on the type
 */
public record Frame(Type type, long job, byte[] body) {

    /** Version the worker announces in {@link Type#READY}. */
    public static final String VERSION = "archlens-kotlin/6";

    /** Kinds of messages. Their order is part of the protocol. */
    public enum Type {
        /** Worker: started; the body is the {@link #VERSION}, a space and the compiler's version. */
        READY,
        /** Server: analyze the modules of the {@link Job} in the body. */
        JOB,
        /** Server: stop working on the job. */
        CANCEL,
        /** Server: exit. */
        STOP,
        /** Worker: a part of the results for one module, a {@code ModuleFacts}. */
        FACTS,
        /** Worker: all results were sent and the job's state is gone. */
        DONE,
        /** Worker: the job was given up and its state is gone. */
        CANCELLED,
        /** Worker: the job failed as a whole; the body is the reason. */
        FAILED
    }

    /**
     * Creates a message whose body is text.
     *
     * @param type kind of message
     * @param job job id, or 0
     * @param text body
     * @return the message
     */
    public static Frame text(Type type, long job, String text) {
        return new Frame(type, job, text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Reads the body as text.
     *
     * @return the text
     */
    public String text() {
        return new String(body, StandardCharsets.UTF_8);
    }
}
