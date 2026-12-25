package com.example.calls;

/** Offers two overloads of one method and of its constructor. */
public class OrderPricing {
    private final int factor;

    /** Creates pricing without a markup. */
    public OrderPricing() {
        this(1);
    }

    /**
     * Creates pricing with a markup.
     *
     * @param factor price multiplier
     */
    public OrderPricing(int factor) {
        this.factor = factor;
    }

    /**
     * Prices an article by name through a static call.
     *
     * @param name article name
     * @return price
     */
    public int price(String name) {
        return PriceTable.lookup(name) * factor;
    }

    /**
     * Prices an article by id.
     *
     * @param id article id
     * @return price
     */
    public int price(int id) {
        return id * factor;
    }
}
