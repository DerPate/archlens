package com.example

class OrderController(private val service: OrderService) {
    fun place(item: String) {
        service.place(item)
    }

    companion object {
        @JvmStatic
        fun main(args: Array<String>) {
            val controller = OrderController(OrderService(OrderRepository(), NotificationClient()))
            controller.place(args[0])
        }
    }
}
