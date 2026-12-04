package dev.httpclientij.core

import java.net.URI
import java.util.Locale

sealed interface FileVariableParseResult {
    data class Success(val variables: Map<String, String>) : FileVariableParseResult
    data class Failure(val message: String, val offset: Int) : FileVariableParseResult
}

sealed interface VariableResolutionResult {
    data class Success(val request: HttpRequest) : VariableResolutionResult
    data class Failure(val message: String) : VariableResolutionResult
}

object HttpVariableResolver {
    private val declarationPattern = Regex("^[ \\t]*@([A-Za-z0-9_.-]+)[ \\t]*=[ \\t]*(.*)$")
    private val separatorPattern = Regex("^\\s*###(?:\\s+.*)?$")
    private val placeholderPattern = Regex("\\{\\{([^{}]*)}}")
    private val variableNamePattern = Regex("[A-Za-z0-9_.-]+")

    fun fileVariableNames(source: String): List<String> {
        val names = linkedSetOf<String>()
        var readingPreamble = true
        for (line in source.splitToSequence('\n')) {
            val text = line.removeSuffix("\r")
            val trimmed = text.trimStart()
            when {
                separatorPattern.matches(text) -> readingPreamble = true
                !readingPreamble || text.isBlank() || trimmed.startsWith('#') || trimmed.startsWith("//") -> Unit
                declarationPattern.matches(text) -> {
                    val declaration = declarationPattern.matchEntire(text) ?: continue
                    names += declaration.groupValues[1]
                }
                else -> readingPreamble = false
            }
        }
        return names.toList()
    }

    fun parseFileVariables(source: String): FileVariableParseResult {
        val variables = linkedMapOf<String, String>()
        var offset = 0
        var readingPreamble = true
        for (line in source.splitToSequence('\n')) {
            val text = line.removeSuffix("\r")
            val trimmed = text.trimStart()
            when {
                separatorPattern.matches(text) -> readingPreamble = true
                !readingPreamble || text.isBlank() || trimmed.startsWith('#') || trimmed.startsWith("//") -> Unit
                declarationPattern.matches(text) -> {
                    val declaration = declarationPattern.matchEntire(text) ?: continue
                    val name = declaration.groupValues[1]
                    if (variables.containsKey(name)) {
                        return FileVariableParseResult.Failure("Duplicate file variable: $name", offset)
                    }
                    variables[name] = declaration.groupValues[2].trimEnd()
                }
                else -> readingPreamble = false
            }
            offset += line.length + 1
        }
        return FileVariableParseResult.Success(variables)
    }

    fun resolve(
        request: HttpRequest,
        environmentVariables: Map<String, String>,
        fileVariables: Map<String, String>,
        responseVariables: Map<String, String> = emptyMap(),
        globalVariables: Map<String, String> = emptyMap(),
        allowUnresolvedVariables: Boolean = false
    ): VariableResolutionResult {
        val variables = environmentVariables + globalVariables + fileVariables
        val dynamicValues = mutableMapOf<String, String>()
        return try {
            val url = substitute(request.url, variables, responseVariables, emptyList(), dynamicValues, allowUnresolvedVariables)
            val uri = runCatching { URI(url) }.getOrNull()
            if (DEFERRED_VARIABLE_VALUE !in url &&
                (uri == null || uri.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https") || uri.host.isNullOrBlank())
            ) {
                throw ResolutionFailure("Variable resolution produced an invalid HTTP URL.")
            }
            val headers = request.headers.map { header ->
                val value = substitute(header.value, variables, responseVariables, emptyList(), dynamicValues, allowUnresolvedVariables)
                if ('\r' in value || '\n' in value) {
                    throw ResolutionFailure("Variable resolution introduced a line break in a header.")
                }
                header.copy(value = value)
            }
            val body = request.body?.let { substitute(it, variables, responseVariables, emptyList(), dynamicValues, allowUnresolvedVariables) }
            VariableResolutionResult.Success(request.copy(url = url, headers = headers, body = body))
        } catch (failure: ResolutionFailure) {
            VariableResolutionResult.Failure(failure.message ?: "Variable resolution failed.")
        }
    }

    private fun substitute(
        value: String,
        variables: Map<String, String>,
        responseVariables: Map<String, String>,
        chain: List<String>,
        dynamicValues: MutableMap<String, String>,
        allowUnresolvedVariables: Boolean
    ): String {
        val output = StringBuilder()
        var cursor = 0
        for (match in placeholderPattern.findAll(value)) {
            output.append(value, cursor, match.range.first)
            val name = match.groupValues[1].trim()
            when (val responseReference = HttpResponseVariableResolver.parse(name)) {
                is HttpResponseVariableReferenceResult.Failure -> throw ResolutionFailure(responseReference.message)
                is HttpResponseVariableReferenceResult.Success -> {
                    output.append(responseVariables[responseReference.reference.expression] ?: throw ResolutionFailure("Unresolved response reference: {{$name}}"))
                }
                HttpResponseVariableReferenceResult.NotReference -> {
                    if (name.startsWith("$")) {
                        val dynamicValue = try {
                            HttpDynamicVariableResolver.resolve(name, dynamicValues)
                        } catch (failure: IllegalArgumentException) {
                            throw ResolutionFailure(failure.message ?: "Invalid dynamic variable.")
                        }
                        output.append(dynamicValue)
                    } else {
                        if (!variableNamePattern.matches(name)) {
                            throw ResolutionFailure("Invalid variable reference.")
                        }
                        output.append(resolveVariable(name, variables, responseVariables, chain, dynamicValues, allowUnresolvedVariables))
                    }
                }
            }
            cursor = match.range.last + 1
        }
        output.append(value, cursor, value.length)
        val resolved = output.toString()
        if ("{{" in resolved || "}}" in resolved) {
            throw ResolutionFailure("Malformed variable reference.")
        }
        return resolved
    }

    private fun resolveVariable(
        name: String,
        variables: Map<String, String>,
        responseVariables: Map<String, String>,
        chain: List<String>,
        dynamicValues: MutableMap<String, String>,
        allowUnresolvedVariables: Boolean
    ): String {
        if (name in chain) throw ResolutionFailure("Circular variable reference: ${chain.plus(name).joinToString(" → ")}")
        val value = variables[name] ?: if (allowUnresolvedVariables) return DEFERRED_VARIABLE_VALUE else throw ResolutionFailure("Unresolved variable: $name")
        return substitute(value, variables, responseVariables, chain + name, dynamicValues, allowUnresolvedVariables)
    }

    private class ResolutionFailure(message: String) : RuntimeException(message)

    private const val DEFERRED_VARIABLE_VALUE = "__deferred_global_value__"
}
