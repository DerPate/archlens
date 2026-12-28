package com.example

class OrderService(
    private val repository: OrderRepository,
    private val client: NotificationClient,
) {
    fun place(item: String) {
        repository.save(item)
        client.send(item)
    }
}
