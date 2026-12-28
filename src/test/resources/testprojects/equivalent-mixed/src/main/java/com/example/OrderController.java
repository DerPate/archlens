package com.example;

/** Entry of the sample. */
public class OrderController {
    private final OrderService service;

    /**
     * Creates the sample.
     *
     * @param service sample input
     */
    public OrderController(OrderService service) {
        this.service = service;
    }

    /**
     * Places the first argument as an order.
     *
     * @param args sample input
     */
    public static void main(String[] args) {
        OrderRepository repository = new OrderRepository();
        OrderController controller = new OrderController(new OrderService(repository, new NotificationClient()));
        controller.place(args[0]);
    }

    /**
     * Places an order.
     *
     * @param item sample input
     */
    public void place(String item) {
        service.place(item);
    }
}
