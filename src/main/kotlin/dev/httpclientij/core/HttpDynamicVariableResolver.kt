package dev.httpclientij.core

import java.time.Instant
import java.util.UUID
import kotlin.random.Random

internal object HttpDynamicVariableResolver {
    private const val MAXIMUM_RANDOM_STRING_LENGTH = 65_536
    private val functionPattern = Regex("^" + Regex.escape("\$random.") + "([A-Za-z]+)(?:\\(([^()]*)\\))?$")
    private val integerPattern = Regex("-?[0-9]+")
    private val alphabeticCharacters = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
    private val alphanumericCharacters = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_"
    private val hexadecimalCharacters = "0123456789abcdef"

    fun resolve(expression: String, values: MutableMap<String, String>): String =
        values.getOrPut(expression) { generate(expression) }

    private fun generate(expression: String): String = when (expression) {
        "\$uuid", "\$random.uuid" -> UUID.randomUUID().toString()
        "\$timestamp" -> Instant.now().epochSecond.toString()
        "\$isoTimestamp" -> Instant.now().toString()
        "\$randomInt" -> Random.nextInt(0, 1001).toString()
        "\$random.email" -> "user${randomString(12, alphanumericCharacters)}@example.com"
        else -> generateFunction(expression)
    }

    private fun generateFunction(expression: String): String {
        val match = functionPattern.matchEntire(expression)
            ?: throw IllegalArgumentException("Unsupported dynamic variable: {{$expression}}")
        val function = match.groupValues[1]
        val rawArguments = match.groups[2]?.value
        val arguments = rawArguments?.takeIf(String::isNotBlank)?.split(',')?.map(String::trim).orEmpty()
        return when (function) {
            "integer" -> generateInteger(arguments)
            "float" -> generateFloat(arguments)
            "alphabetic" -> randomString(parseLength("alphabetic", arguments), alphabeticCharacters)
            "alphanumeric" -> randomString(parseLength("alphanumeric", arguments), alphanumericCharacters)
            "hexadecimal" -> randomString(parseLength("hexadecimal", arguments), hexadecimalCharacters)
            else -> throw IllegalArgumentException("Unsupported dynamic variable: {{$expression}}")
        }
    }

    private fun generateInteger(arguments: List<String>): String {
        if (arguments.isEmpty()) return Random.nextInt(0, 1000).toString()
        if (arguments.size != 2 || arguments.any { !integerPattern.matches(it) }) {
            throw IllegalArgumentException("Dynamic variable '\$random.integer' expects two integer parameters or none.")
        }
        val from = arguments[0].toIntOrNull()
            ?: throw IllegalArgumentException("Dynamic integer lower bound is outside the supported range.")
        val to = arguments[1].toIntOrNull()
            ?: throw IllegalArgumentException("Dynamic integer upper bound is outside the supported range.")
        if (from >= to) throw IllegalArgumentException("Dynamic integer lower bound must be less than its upper bound.")
        return Random.nextInt(from, to).toString()
    }

    private fun generateFloat(arguments: List<String>): String {
        if (arguments.isEmpty()) return Random.nextDouble(0.0, 1000.0).toString()
        if (arguments.size != 2) {
            throw IllegalArgumentException("Dynamic variable '\$random.float' expects two numeric parameters or none.")
        }
        val from = arguments[0].toDoubleOrNull()
            ?: throw IllegalArgumentException("Dynamic float bounds must be valid finite numbers.")
        val to = arguments[1].toDoubleOrNull()
            ?: throw IllegalArgumentException("Dynamic float bounds must be valid finite numbers.")
        if (!from.isFinite() || !to.isFinite() || from >= to) {
            throw IllegalArgumentException("Dynamic float lower bound must be finite and less than its upper bound.")
        }
        return Random.nextDouble(from, to).toString()
    }

    private fun parseLength(function: String, arguments: List<String>): Int {
        if (arguments.size != 1 || !integerPattern.matches(arguments.singleOrNull().orEmpty())) {
            throw IllegalArgumentException("Dynamic variable '\$random.$function' expects one positive integer length.")
        }
        val length = arguments.single().toIntOrNull()
            ?: throw IllegalArgumentException("Dynamic variable '\$random.$function' length is outside the supported range.")
        if (length <= 0) throw IllegalArgumentException("Dynamic variable '\$random.$function' length must be greater than zero.")
        if (length > MAXIMUM_RANDOM_STRING_LENGTH) {
            throw IllegalArgumentException("Dynamic variable '\$random.$function' length cannot exceed $MAXIMUM_RANDOM_STRING_LENGTH.")
        }
        return length
    }

    private fun randomString(length: Int, characters: String): String = buildString(length) {
        repeat(length) { append(characters[Random.nextInt(characters.length)]) }
    }
}
