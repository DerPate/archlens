package com.example.calls;

/** Has two implementations, only one of which is used. */
public interface Notifier {
    /**
     * Sends a message.
     *
     * @param message text to send
     */
    void send(String message);
}
