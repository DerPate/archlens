package com.example.calls;

/** Holds a static call target. */
public class PriceTable {
    /**
     * Looks up a base price.
     *
     * @param name article name
     * @return base price
     */
    public static int lookup(String name) {
        return name.length();
    }
}
