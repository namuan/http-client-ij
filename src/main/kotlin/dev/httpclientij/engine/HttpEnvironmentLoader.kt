package dev.httpclientij.engine

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

sealed interface EnvironmentLookupResult {
    data class Success(val names: List<String>) : EnvironmentLookupResult
    data class Failure(val message: String) : EnvironmentLookupResult
}

sealed interface EnvironmentVariablesResult {
    data class Success(val variables: Map<String, String>) : EnvironmentVariablesResult
    data class Failure(val message: String) : EnvironmentVariablesResult
}

class HttpEnvironmentLoader {
    fun availableEnvironments(requestFilePath: String?, projectRoot: String?): EnvironmentLookupResult {
        val paths = locateFiles(requestFilePath, projectRoot)
            ?: return EnvironmentLookupResult.Success(emptyList())
        return try {
            val public = readEnvironmentFile(paths.publicFile, PUBLIC_FILE_NAME)
            val private = readEnvironmentFile(paths.privateFile, PRIVATE_FILE_NAME)
            EnvironmentLookupResult.Success((public.keys + private.keys).distinct().sorted())
        } catch (failure: EnvironmentFileFailure) {
            EnvironmentLookupResult.Failure(failure.message ?: "Cannot read environment files.")
        } catch (_: Exception) {
            EnvironmentLookupResult.Failure("Cannot read environment files.")
        }
    }

    fun variableNames(
        environmentName: String,
        requestFilePath: String?,
        projectRoot: String?
    ): List<String> {
        val paths = locateFiles(requestFilePath, projectRoot) ?: return emptyList()
        return try {
            val public = readEnvironmentFile(paths.publicFile, PUBLIC_FILE_NAME)[environmentName]
            val private = readEnvironmentFile(paths.privateFile, PRIVATE_FILE_NAME)[environmentName]
            (variableNames(public) + variableNames(private)).distinct().sorted()
        } catch (_: EnvironmentFileFailure) {
            emptyList()
        } catch (_: IOException) {
            emptyList()
        }
    }

    fun loadVariables(
        environmentName: String,
        requestFilePath: String?,
        projectRoot: String?
    ): EnvironmentVariablesResult {
        val paths = locateFiles(requestFilePath, projectRoot)
            ?: return EnvironmentVariablesResult.Failure("The request file has no project directory.")
        return try {
            val public = readEnvironmentFile(paths.publicFile, PUBLIC_FILE_NAME)
            val private = readEnvironmentFile(paths.privateFile, PRIVATE_FILE_NAME)
            val publicValues = public[environmentName]
            val privateValues = private[environmentName]
            if (publicValues == null && privateValues == null) {
                return EnvironmentVariablesResult.Failure("Environment '$environmentName' was not found.")
            }
            val values = linkedMapOf<String, String>()
            if (publicValues != null) values.putAll(readVariables(publicValues, PUBLIC_FILE_NAME))
            if (privateValues != null) values.putAll(readVariables(privateValues, PRIVATE_FILE_NAME))
            EnvironmentVariablesResult.Success(values)
        } catch (failure: EnvironmentFileFailure) {
            EnvironmentVariablesResult.Failure(failure.message ?: "Cannot read environment files.")
        } catch (_: Exception) {
            EnvironmentVariablesResult.Failure("Cannot read environment files.")
        }
    }

    private fun locateFiles(requestFilePath: String?, projectRoot: String?): EnvironmentFiles? {
        if (requestFilePath == null) return null
        val request = runCatching { Path.of(requestFilePath).toAbsolutePath().normalize() }.getOrNull() ?: return null
        val directory = if (Files.isDirectory(request)) request else request.parent ?: return null
        val root = projectRoot?.let { runCatching { Path.of(it).toAbsolutePath().normalize() }.getOrNull() } ?: directory
        if (!directory.startsWith(root)) return null
        return EnvironmentFiles(
            publicFile = findNearestFile(directory, root, PUBLIC_FILE_NAME),
            privateFile = findNearestFile(directory, root, PRIVATE_FILE_NAME)
        )
    }

    private fun findNearestFile(directory: Path, root: Path, name: String): Path? {
        var current: Path? = directory
        while (current != null && current.startsWith(root)) {
            val candidate = current.resolve(name)
            if (Files.isRegularFile(candidate)) return candidate
            if (current == root) break
            current = current.parent
        }
        return null
    }

    private fun readEnvironmentFile(path: Path?, name: String): Map<String, JsonObject> {
        if (path == null) return emptyMap()
        if (Files.size(path) > MAX_ENV_FILE_SIZE) throw EnvironmentFileFailure("$name exceeds the 1 MB size limit.")
        val root = runCatching { JsonParser.parseString(Files.readString(path)) }.getOrElse {
            throw EnvironmentFileFailure("Malformed JSON in $name.")
        }
        if (!root.isJsonObject) throw EnvironmentFileFailure("$name must contain a JSON object.")
        return root.asJsonObject.entrySet().associate { (environment, value) ->
            if (!value.isJsonObject) throw EnvironmentFileFailure("Environment '$environment' in $name must be an object.")
            environment to value.asJsonObject
        }
    }

    private fun variableNames(environment: JsonObject?): List<String> =
        environment?.entrySet()?.filter { it.value.isJsonPrimitive }?.map { it.key }.orEmpty()

    private fun readVariables(environment: JsonObject, fileName: String): Map<String, String> =
        environment.entrySet().associate { (name, value) ->
            if (!value.isJsonPrimitive) throw EnvironmentFileFailure("Environment values in $fileName must be strings, numbers, or booleans.")
            name to primitiveValue(value)
        }

    private fun primitiveValue(value: JsonElement): String = value.asJsonPrimitive.asString

    private data class EnvironmentFiles(val publicFile: Path?, val privateFile: Path?)

    private class EnvironmentFileFailure(message: String) : RuntimeException(message)

    private companion object {
        const val PUBLIC_FILE_NAME = "http-client.env.json"
        const val PRIVATE_FILE_NAME = "http-client.private.env.json"
        const val MAX_ENV_FILE_SIZE = 1_048_576L
    }
}
