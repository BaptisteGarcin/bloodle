package demo.app

import demo.core.Person
import kotlin.test.Test
import kotlin.test.assertEquals

class MainTest {
    @Test fun renders() = assertEquals("""["Hello Ada","Hello Ada"]""", render(Person("Ada", 36)))
}
