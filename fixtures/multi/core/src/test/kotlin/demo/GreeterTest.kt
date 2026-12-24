package demo.core

import kotlin.test.Test
import kotlin.test.assertEquals

class GreeterTest {
    @Test fun greets() = assertEquals("Hello Ada", Greeter().greet(Person("Ada", 36)))
    @Test fun pads() = assertEquals("  x", Pad().left("x"))
}
