package dev.httpclientij.language

import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import dev.httpclientij.core.HttpRequestParser
import dev.httpclientij.core.RequestParseResult
import com.google.gson.Gson
import com.google.gson.JsonParser
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.BasicFileAttributes

internal data class OpenApiOperation(
    val method: String,
    val path: String,
    val servers: List<String>,
    val parameters: List<OpenApiParameter> = emptyList(),
    val requestBodyContentType: String? = null,
    val requestBodyExample: String? = null,
    val requestBodyProperties: List<String> = emptyList()
)

internal data class OpenApiParameter(
    val name: String,
    val location: String,
    val required: Boolean,
    val enumValues: List<String>,
    val sampleValue: String
)

internal object OpenApiSpecLoader {
    const val CONFIG_FILE_NAME = "http-client.openapi.json"
    private val methods = setOf("get", "post", "put", "patch", "delete", "head", "options", "trace")
    private val serverVariablePattern = Regex("\\{([^}]+)}")

    fun load(projectRoot: Path): List<OpenApiOperation> = configuredPaths(projectRoot)
        .flatMap(::loadSpec)
        .distinct()

    fun fingerprint(projectRoot: Path): String = (listOf(projectRoot.resolve(CONFIG_FILE_NAME)) + configuredPaths(projectRoot))
        .distinct()
        .joinToString("|") { path ->
            val attributes = runCatching { Files.readAttributes(path, BasicFileAttributes::class.java) }.getOrNull()
            "$path:${attributes?.lastModifiedTime()}:${attributes?.size()}"
        }

    private fun configuredPaths(projectRoot: Path): List<Path> {
        val configPath = projectRoot.resolve(CONFIG_FILE_NAME)
        if (!Files.isRegularFile(configPath)) return emptyList()
        val root = runCatching { JsonParser.parseString(Files.readString(configPath)).asJsonObject }.getOrNull()
            ?: return emptyList()
        val specs = root.getAsJsonArray("specs") ?: return emptyList()
        return specs.mapNotNull { element ->
            if (!element.isJsonPrimitive || !element.asJsonPrimitive.isString) return@mapNotNull null
            val configuredPath = runCatching { Paths.get(element.asString) }.getOrNull() ?: return@mapNotNull null
            if (configuredPath.isAbsolute) configuredPath.normalize() else projectRoot.resolve(configuredPath).normalize()
        }.distinct()
    }

    private fun loadSpec(path: Path): List<OpenApiOperation> {
        if (!Files.isRegularFile(path)) return emptyList()
        val content = runCatching { Files.readString(path) }.getOrNull() ?: return emptyList()
        val document = runCatching {
            when (path.fileName.toString().substringAfterLast('.', "").lowercase()) {
                "json" -> JsonParser.parseString(content).asJsonObject.entrySet().associate { it.key to jsonValue(it.value) }
                "yaml", "yml" -> Yaml(SafeConstructor(LoaderOptions())).load<Any?>(content)
                else -> null
            }
        }.getOrNull() as? Map<*, *> ?: return emptyList()
        return parseDocument(document)
    }

    private fun parseDocument(document: Map<*, *>): List<OpenApiOperation> {
        val version = document["openapi"] as? String ?: return emptyList()
        if (!version.startsWith("3.")) return emptyList()
        val globalServers = servers(document["servers"]).ifEmpty { listOf("/") }
        val paths = document["paths"] as? Map<*, *> ?: return emptyList()
        return paths.entries.flatMap { (pathValue, pathItemValue) ->
            val path = pathValue as? String ?: return@flatMap emptyList()
            if (!path.startsWith('/')) return@flatMap emptyList()
            val pathItem = pathItemValue as? Map<*, *> ?: return@flatMap emptyList()
            val pathServers = servers(pathItem["servers"]).ifEmpty { globalServers }
            pathItem.entries.mapNotNull { (methodValue, operationValue) ->
                val method = (methodValue as? String)?.lowercase() ?: return@mapNotNull null
                if (method !in methods || operationValue !is Map<*, *>) return@mapNotNull null
                val operationServers = servers(operationValue["servers"]).ifEmpty { pathServers }
                val parameters = parseParameters(pathItem["parameters"], document) +
                    parseParameters(operationValue["parameters"], document)
                val mergedParameters = parameters.associateBy { it.location to it.name }.values.toList()
                val (contentType, example, properties) = requestBody(operationValue["requestBody"], document)
                OpenApiOperation(
                    method = method.uppercase(),
                    path = path,
                    servers = operationServers,
                    parameters = mergedParameters,
                    requestBodyContentType = contentType,
                    requestBodyExample = example,
                    requestBodyProperties = properties
                )
            }
        }
    }

    private fun parseParameters(value: Any?, document: Map<*, *>): List<OpenApiParameter> =
        (value as? List<*>).orEmpty().mapNotNull { rawParameter ->
            val parameter = resolveReference(rawParameter, document) as? Map<*, *> ?: return@mapNotNull null
            val name = parameter["name"] as? String ?: return@mapNotNull null
            val location = parameter["in"] as? String ?: return@mapNotNull null
            if (location !in setOf("path", "query", "header")) return@mapNotNull null
            val schema = resolveReference(parameter["schema"], document) as? Map<*, *> ?: emptyMap<Any, Any>()
            val enumValues = (schema["enum"] as? List<*>).orEmpty().mapNotNull(::primitiveString)
            val sampleValue = listOfNotNull(
                primitiveString(schema["example"]),
                primitiveString(schema["default"]),
                enumValues.firstOrNull()
            ).firstOrNull() ?: when (schema["type"] as? String) {
                "integer", "number" -> "1"
                "boolean" -> "true"
                else -> "value"
            }
            OpenApiParameter(
                name = name,
                location = location,
                required = parameter["required"] == true || location == "path",
                enumValues = enumValues,
                sampleValue = sampleValue
            )
        }

    private fun requestBody(value: Any?, document: Map<*, *>): Triple<String?, String?, List<String>> {
        val requestBody = resolveReference(value, document) as? Map<*, *> ?: return Triple(null, null, emptyList())
        val content = requestBody["content"] as? Map<*, *> ?: return Triple(null, null, emptyList())
        val selected = content.entries.firstOrNull { (type, _) ->
            (type as? String)?.equals("application/json", true) == true
        } ?: content.entries.firstOrNull()
        val contentType = selected?.key as? String ?: return Triple(null, null, emptyList())
        val mediaType = selected.value as? Map<*, *> ?: return Triple(contentType, null, emptyList())
        val schema = resolveReference(mediaType["schema"], document) as? Map<*, *>
        val properties = schema?.let { schemaProperties(it, document).keys.mapNotNull { key -> key as? String } }.orEmpty()
        val example = mediaType["example"]
            ?: (mediaType["examples"] as? Map<*, *>)?.values?.firstOrNull()?.let { exampleObject ->
                (resolveReference(exampleObject, document) as? Map<*, *>)?.get("value")
            }
            ?: schema?.get("example")
            ?: schema?.get("default")
            ?: schema?.let { generatedExample(it, document) }
        return Triple(contentType, example?.let { Gson().toJson(it) }, properties)
    }

    private fun schemaProperties(schema: Map<*, *>, document: Map<*, *>): Map<*, *> {
        val resolved = resolveReference(schema, document) as? Map<*, *> ?: return emptyMap<Any, Any>()
        val properties = linkedMapOf<Any?, Any?>()
        (resolved["allOf"] as? List<*>).orEmpty().forEach { part ->
            val partSchema = resolveReference(part, document) as? Map<*, *> ?: return@forEach
            properties.putAll(schemaProperties(partSchema, document))
        }
        (resolved["properties"] as? Map<*, *>)?.let(properties::putAll)
        return properties
    }

    private fun generatedExample(schema: Map<*, *>, document: Map<*, *>): Any? {
        val resolved = resolveReference(schema, document) as? Map<*, *> ?: return null
        (resolved["enum"] as? List<*>)?.firstOrNull()?.let { return it }
        val properties = schemaProperties(resolved, document)
        if (properties.isNotEmpty() || resolved["type"] == "object") {
            return properties.entries.associate { (name, propertySchema) ->
                name.toString() to generatedExample(
                    resolveReference(propertySchema, document) as? Map<*, *> ?: emptyMap<Any, Any>(),
                    document
                )
            }
        }
        return when (resolved["type"] as? String) {
            "array" -> listOf(generatedExample(resolveReference(resolved["items"], document) as? Map<*, *> ?: emptyMap<Any, Any>(), document))
            "integer" -> 0
            "number" -> 0
            "boolean" -> false
            "string" -> when (resolved["format"] as? String) {
                "date" -> "2025-01-01"
                "date-time" -> "2025-01-01T00:00:00Z"
                "email" -> "user@example.com"
                "uuid" -> "00000000-0000-4000-8000-000000000000"
                else -> "string"
            }
            else -> null
        }
    }

    private fun resolveReference(value: Any?, document: Map<*, *>, references: Set<String> = emptySet()): Any? {
        val map = value as? Map<*, *> ?: return value
        val reference = map["\$ref"] as? String ?: return map
        if (!reference.startsWith("#/") || reference in references) return null
        val resolved = reference.removePrefix("#/").split('/').fold(document as Any?) { current, segment ->
            val key = segment.replace("~1", "/").replace("~0", "~")
            (current as? Map<*, *>)?.get(key)
        }
        return resolveReference(resolved, document, references + reference)
    }

    private fun primitiveString(value: Any?): String? = when (value) {
        is String -> value
        is Number, is Boolean -> value.toString()
        else -> null
    }

    private fun servers(value: Any?): List<String> = (value as? List<*>).orEmpty().mapNotNull { entry ->
        val server = entry as? Map<*, *> ?: return@mapNotNull null
        val url = server["url"] as? String ?: return@mapNotNull null
        val variables = server["variables"] as? Map<*, *>
        val resolved = serverVariablePattern.replace(url) { match ->
            val variable = variables?.get(match.groupValues[1]) as? Map<*, *>
            variable?.get("default") as? String ?: match.value
        }
        if (serverVariablePattern.containsMatchIn(resolved)) null else resolved
    }

    private fun jsonValue(value: com.google.gson.JsonElement): Any? = when {
        value.isJsonNull -> null
        value.isJsonObject -> value.asJsonObject.entrySet().associate { it.key to jsonValue(it.value) }
        value.isJsonArray -> value.asJsonArray.map(::jsonValue)
        value.asJsonPrimitive.isBoolean -> value.asBoolean
        value.asJsonPrimitive.isNumber -> value.asNumber
        else -> value.asString
    }
}

internal data class OpenApiBodyCompletionContext(
    val replacementStart: Int,
    val operations: List<OpenApiOperation>
)

internal object OpenApiBodyCompletionContextDetector {
    fun detect(source: String, offset: Int, operations: List<OpenApiOperation>): OpenApiBodyCompletionContext? {
        val request = (HttpRequestParser.parseAt(source, offset) as? RequestParseResult.Success)
            ?.request ?: return null
        val bodyStart = request.bodyStartOffset ?: return null
        if (offset < bodyStart || source.substring(bodyStart, offset).isNotBlank()) return null
        val matched = OpenApiOperationMatcher.find(request.method, request.url, operations)
            .filter { it.requestBodyExample != null }
        return matched.takeIf { it.isNotEmpty() }?.let { OpenApiBodyCompletionContext(bodyStart, it) }
    }
}

internal object OpenApiOperationMatcher {
    private val requestLinePattern = Regex("""^\s*([!#$%&'*+.^_`|~0-9A-Za-z-]+)[ \t]+([^\s]+)(?:[ \t]+HTTP/1\.1)?$""")
    private val separatorPattern = Regex("""^\s*###(?:\s+.*)?$""")
    private val ignoredLinePattern = Regex("""^\s*(?:#|//|@[A-Za-z0-9_.-]+\s*=).*$""")
    private val variablePattern = Regex("""\{\{[^{}]*}}""")
    private val pathParameterPattern = Regex("""\{[^{}]+}""")

    fun current(source: String, offset: Int, operations: List<OpenApiOperation>): List<OpenApiOperation> {
        if (offset !in 0..source.length) return emptyList()
        val beforeCaret = source.substring(0, offset)
        val allLines = beforeCaret.lines()
        val separatorIndex = allLines.indexOfLast { separatorPattern.matches(it) }
        val section = allLines.drop(separatorIndex + 1)
        val requestLine = section.firstOrNull { it.isNotBlank() && !ignoredLinePattern.matches(it) } ?: return emptyList()
        val match = requestLinePattern.matchEntire(requestLine.trim()) ?: return emptyList()
        return find(match.groupValues[1], match.groupValues[2], operations)
    }

    fun find(method: String, url: String, operations: List<OpenApiOperation>): List<OpenApiOperation> {
        val parsedUrl = runCatching { URI(variablePattern.replace(url.substringBefore('?'), "placeholder")) }.getOrNull()
            ?: return emptyList()
        val requestPath = parsedUrl.rawPath?.ifEmpty { "/" } ?: return emptyList()
        return operations.filter { operation ->
            operation.method.equals(method, true) && operation.servers.any { server ->
                val serverPath = runCatching { URI(server).rawPath.orEmpty() }.getOrDefault("")
                val expectedPath = serverPath.trimEnd('/') + operation.path
                val matchPattern = buildString {
                    append('^')
                    var position = 0
                    pathParameterPattern.findAll(expectedPath).forEach { parameter ->
                        append(Regex.escape(expectedPath.substring(position, parameter.range.first)))
                        append("[^/]+")
                        position = parameter.range.last + 1
                    }
                    append(Regex.escape(expectedPath.substring(position)))
                    append('$')
                }
                runCatching { Regex(matchPattern).matches(requestPath) }.getOrDefault(false)
            }
        }
    }
}

@Service(Service.Level.PROJECT)
class OpenApiSpecService(private val project: Project) {
    @Volatile
    private var cachedFingerprint = ""

    @Volatile
    private var cachedOperations = emptyList<OpenApiOperation>()

    @Synchronized
    internal fun operations(): List<OpenApiOperation> {
        val projectRoot = project.basePath?.let(Paths::get) ?: return emptyList()
        val fingerprint = OpenApiSpecLoader.fingerprint(projectRoot)
        if (fingerprint != cachedFingerprint) {
            cachedOperations = OpenApiSpecLoader.load(projectRoot)
            cachedFingerprint = fingerprint
        }
        return cachedOperations
    }
}
