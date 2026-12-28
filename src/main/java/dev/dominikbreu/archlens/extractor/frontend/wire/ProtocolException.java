package dev.dominikbreu.archlens.extractor.frontend.wire;

import java.io.IOException;

/** The peer sent something that is not part of the protocol, so nothing after it can be trusted. */
public final class ProtocolException extends IOException {
    private static final long serialVersionUID = 1L;

    /**
     * Reports a violation.
     *
     * @param message what was wrong
     */
    public ProtocolException(String message) {
        super(message);
    }
}
