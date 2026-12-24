package demo.text

import com.google.common.base.Splitter
import demo.core.Greeter
import demo.core.Person
import demo.core.twice

class Words {
    fun split(s: String): List<String> = Splitter.on(' ').omitEmptyStrings().splitToList(s)
    fun greetTwice(p: Person): List<String> = twice { Greeter().greet(p) }
}
