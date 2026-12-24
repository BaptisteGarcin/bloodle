package demo.app

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import demo.core.Person
import demo.text.Words

fun render(p: Person): String = jacksonObjectMapper().writeValueAsString(Words().greetTwice(p))

fun main(args: Array<String>) = println(render(Person(args.firstOrNull() ?: "Ada", 36)))
