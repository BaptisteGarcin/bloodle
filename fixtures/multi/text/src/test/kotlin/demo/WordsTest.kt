package demo.text

import demo.core.Person
import kotlin.test.Test
import kotlin.test.assertEquals

class WordsTest {
    @Test fun splits() = assertEquals(listOf("a", "b"), Words().split("a  b"))
    @Test fun twice() = assertEquals(2, Words().greetTwice(Person("Bo", 1)).size)
}
