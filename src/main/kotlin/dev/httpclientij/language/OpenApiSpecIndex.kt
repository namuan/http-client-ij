package dev.httpclientij.language

import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.google.gson.JsonParser
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.BasicFileAttributes

internal data class OpenApiOperation(
    val method: String,
    val path: String,
    val servers: List<String>
)

internal object OpenApiSpecLoader {
    const val CONFIG_FILE_NAME = "http-client.openapi.json"
    private val methods = setOf("get", "post", "put", "patch", "delete", "head", "options", "trace")
    private val serverVariablePattern = Regex("\\{([^}]+)}")

    fun load(projectRoot: Path): List<OpenApiOperation> = configuredPaths(projectRoot)
        .flatMap(::loadSpec)
        .distinctBy { Triple(it.method, it.path, it.servers) }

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
                OpenApiOperation(method.uppercase(), path, operationServers)
            }
        }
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
