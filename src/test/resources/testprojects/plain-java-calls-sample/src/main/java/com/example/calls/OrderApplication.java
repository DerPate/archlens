package com.example.calls;

/** Places orders through overloaded and interface methods. */
public class OrderApplication {
    private final OrderPricing pricing = new OrderPricing(2);
    private final Notifier notifier = new EmailNotifier();

    /**
     * Places one order by name and one by id.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        OrderApplication application = new OrderApplication();
        application.placeByName("book");
        application.placeById(42);
    }

    void placeByName(String name) {
        pricing.price(name);
        notifier.send(name);
    }

    void placeById(int id) {
        pricing.price(id);
        pricing.price(id + 1);
    }
}
