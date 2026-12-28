package com.example;

/** Places orders. */
public class OrderService {
    private final OrderRepository repository;
    private final NotificationClient client;

    /**
     * Creates the sample.
     *
     * @param repository sample input
     * @param client sample input
     */
    public OrderService(OrderRepository repository, NotificationClient client) {
        this.repository = repository;
        this.client = client;
    }

    /**
     * Places an order.
     *
     * @param item sample input
     */
    public void place(String item) {
        repository.save(item);
        client.send(item);
    }
}
