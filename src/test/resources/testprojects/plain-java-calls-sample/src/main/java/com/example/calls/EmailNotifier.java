package com.example.calls;

/** The implementation the application uses. */
public class EmailNotifier implements Notifier {
    /**
     * Sends a message.
     *
     * @param message text to send
     */
    @Override
    public void send(String message) {
        System.out.println(message);
    }
}
