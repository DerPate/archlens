package demo

fun publish(value: String) = value
fun publish(value: Int) = value

fun runProbe() {
    publish("hello")
    publish(42)
    Transport.send()
    Extra.notifyListener()
}
