package demo.core

data class Person(val name: String, val age: Int)

class Greeter {
    fun greet(p: Person): String = "Hello ${p.name}"
}

inline fun <T> twice(block: () -> T): List<T> = listOf(block(), block())
