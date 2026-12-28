package com.example.calls;

/** An implementation nothing uses. */
public class SmsNotifier implements Notifier {
    /**
     * Sends a message.
     *
     * @param message text to send
     */
    @Override
    public void send(String message) {
        System.err.println(message);
    }
}
