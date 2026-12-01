package dev.httpclientij.language

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionInitializationContext
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionProvider
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.patterns.PlatformPatterns
import com.intellij.util.ProcessingContext
import dev.httpclientij.action.HttpRunActionSupport
import dev.httpclientij.core.HttpVariableResolver
import dev.httpclientij.engine.HttpEnvironmentLoader
import java.util.Locale

class HttpCompletionContributor : CompletionContributor() {
    private val environmentLoader = HttpEnvironmentLoader()

    override fun beforeCompletion(context: CompletionInitializationContext) {
        val source = context.file.text
        val offset = context.editor.caretModel.offset
        if (HttpResponseHandlerRegionDetector.findContaining(source, offset) != null) {
            val responseHandlerContext = HttpResponseHandlerCompletionContextDetector.detect(source, offset) ?: return
            context.setReplacementOffset(responseHandlerContext.replacementStart)
            return
        }
        val replacementStart = HttpVariableCompletionContextDetector.detect(source, offset)?.replacementStart
            ?: HttpGraphQlCompletionContextDetector.detect(source, offset)?.replacementStart
            ?: OpenApiBodyCompletionContextDetector.detect(
                source,
                offset,
                context.file.project.getService(OpenApiSpecService::class.java).operations()
            )?.replacementStart
            ?: HttpRequestLineCompletionContextDetector.detect(source, offset)?.replacementStart
            ?: when (val completion = HttpHeaderCompletionContextDetector.detect(source, offset)) {
                is HttpHeaderCompletionContext.HeaderName -> completion.replacementStart
                is HttpHeaderCompletionContext.HeaderValue -> completion.replacementStart
                null -> return
            }
        context.setReplacementOffset(replacementStart)
    }

    init {
        extend(
            CompletionType.BASIC,
            PlatformPatterns.psiElement().withLanguage(HttpLanguage),
            object : CompletionProvider<CompletionParameters>() {
                override fun addCompletions(
                    parameters: CompletionParameters,
                    context: ProcessingContext,
                    result: CompletionResultSet
                ) {
                    val file = parameters.originalFile
                    val source = file.text
                    if (HttpResponseHandlerRegionDetector.findContaining(source, parameters.offset) != null) {
                        HttpResponseHandlerCompletionContextDetector.detect(source, parameters.offset)?.let {
                            addResponseHandlerMembers(it, result)
                        }
                        return
                    }
                    val variableContext = HttpVariableCompletionContextDetector.detect(source, parameters.offset)
                    if (variableContext != null) {
                        addVariableNames(file, source, variableContext, result)
                        return
                    }
                    val graphQlContext = HttpGraphQlCompletionContextDetector.detect(source, parameters.offset)
                    if (graphQlContext != null) {
                        addGraphQlOperations(graphQlContext, result)
                        return
                    }
                    OpenApiBodyCompletionContextDetector.detect(
                        source,
                        parameters.offset,
                        file.project.getService(OpenApiSpecService::class.java).operations()
                    )?.let {
                        addOpenApiBodyExamples(it, result)
                        return
                    }
                    when (val requestLineContext = HttpRequestLineCompletionContextDetector.detect(source, parameters.offset)) {
                        is HttpRequestLineCompletionContext.Method -> addOpenApiMethods(
                            requestLineContext,
                            file.project.getService(OpenApiSpecService::class.java).operations(),
                            result
                        )
                        is HttpRequestLineCompletionContext.Url -> {
                            val operations = file.project.getService(OpenApiSpecService::class.java).operations()
                            if (requestLineContext.queryParameterName) {
                                addOpenApiQueryParameters(requestLineContext, operations, result)
                            } else {
                                addOpenApiUrls(requestLineContext, operations, result)
                            }
                        }
                        null -> when (val completion = HttpHeaderCompletionContextDetector.detect(source, parameters.offset)) {
                            is HttpHeaderCompletionContext.HeaderName -> {
                                val operations = OpenApiOperationMatcher.current(
                                    source,
                                    parameters.offset,
                                    file.project.getService(OpenApiSpecService::class.java).operations()
                                )
                                addHeaderNames(completion, operations, result)
                            }
                            is HttpHeaderCompletionContext.HeaderValue -> {
                                val operations = OpenApiOperationMatcher.current(
                                    source,
                                    parameters.offset,
                                    file.project.getService(OpenApiSpecService::class.java).operations()
                                )
                                addHeaderValues(completion, operations, result)
                            }
                            null -> Unit
                        }
                    }
                }
            }
        )
    }

    private fun addResponseHandlerMembers(
        context: HttpResponseHandlerCompletionContext,
        result: CompletionResultSet
    ) {
        val filtered = result.withPrefixMatcher(context.prefix)
        responseHandlerMembers[context.memberPath].orEmpty().forEach { member ->
            filtered.addElement(
                LookupElementBuilder.create(member)
                    .withTypeText("Response handler API")
            )
        }
    }

    private fun addGraphQlOperations(context: HttpGraphQlCompletionContext, result: CompletionResultSet) {
        val filtered = result.withPrefixMatcher(context.prefix)
        listOf("query", "mutation").forEach { operation ->
            filtered.addElement(
                LookupElementBuilder.create(operation)
                    .withTypeText("GraphQL operation")
            )
        }
    }

    private fun addOpenApiMethods(
        context: HttpRequestLineCompletionContext.Method,
        operations: List<OpenApiOperation>,
        result: CompletionResultSet
    ) {
        val filtered = result.withPrefixMatcher(context.prefix)
        (operations.map { it.method } + "GRAPHQL").distinct().forEach { method ->
            filtered.addElement(
                LookupElementBuilder.create(method)
                    .withTypeText(if (method.equals("GRAPHQL", ignoreCase = true)) "GraphQL request" else "OpenAPI method")
            )
        }
    }

    private fun addOpenApiBodyExamples(
        context: OpenApiBodyCompletionContext,
        result: CompletionResultSet
    ) {
        context.operations.forEach { operation ->
            val example = operation.requestBodyExample ?: return@forEach
            result.addElement(
                LookupElementBuilder.create(example)
                    .withPresentableText("${operation.method} ${operation.path} request example")
                    .withTypeText("OpenAPI request body")
            )
        }
    }

    private fun addOpenApiQueryParameters(
        context: HttpRequestLineCompletionContext.Url,
        operations: List<OpenApiOperation>,
        result: CompletionResultSet
    ) {
        val pathPrefix = context.fullPrefix.substringBefore('?')
        val matchedOperations = OpenApiOperationMatcher.find(context.method, pathPrefix, operations)
        val filtered = result.withPrefixMatcher(context.prefix)
        matchedOperations.flatMap { operation -> operation.parameters }
            .filter { it.location == "query" }
            .distinctBy { it.name }
            .forEach { parameter ->
                filtered.addElement(
                    LookupElementBuilder.create("${parameter.name}=")
                        .withTypeText(if (parameter.required) "Required query parameter" else "OpenAPI query parameter")
                )
            }
    }

    private fun addOpenApiUrls(
        context: HttpRequestLineCompletionContext.Url,
        operations: List<OpenApiOperation>,
        result: CompletionResultSet
    ) {
        val filtered = result.withPrefixMatcher(context.prefix)
        val candidates = operations.asSequence()
            .filter { it.method.equals(context.method, ignoreCase = true) }
            .flatMap { operation ->
                operation.servers.asSequence().mapNotNull { server ->
                    val base = server.trimEnd('/').ifEmpty { "/" }
                    val url = when {
                        base.startsWith("http://", ignoreCase = true) || base.startsWith("https://", ignoreCase = true) -> base + operation.path
                        base.startsWith('/') -> origin(context.prefix)?.let { it + base.removeSuffix("/") + operation.path }
                        else -> null
                    }
                    url?.let { it to operation }
                }
            }
            .distinctBy { it.first }
        candidates.forEach { (url, operation) ->
            filtered.addElement(
                LookupElementBuilder.create(url)
                    .withPresentableText(operation.path)
                    .withTypeText(operation.method)
            )
        }
    }

    private fun origin(url: String): String? {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd <= 0) return null
        val authorityStart = schemeEnd + 3
        val authorityEnd = url.indexOfAny(charArrayOf('/', '?', '#'), authorityStart).let {
            if (it < 0) url.length else it
        }
        if (authorityEnd == authorityStart) return null
        return url.substring(0, authorityEnd)
    }

    private fun addVariableNames(
        file: com.intellij.psi.PsiFile,
        source: String,
        context: HttpVariableCompletionContext,
        result: CompletionResultSet
    ) {
        val filtered = result.withPrefixMatcher(context.prefix)
        if (!context.isDynamic) {
            val fileNames = HttpVariableResolver.fileVariableNames(source)
            val requestFilePath = file.virtualFile?.path
            val environmentName = HttpRunActionSupport.selectedEnvironmentName(file.project, requestFilePath)
            val environmentNames = environmentName?.let {
                environmentLoader.variableNames(it, requestFilePath, file.project.basePath)
            }.orEmpty().filter(variableNamePattern::matches)
            val fileNameSet = fileNames.toSet()
            fileNames.forEach { name -> addVariableCompletion(filtered, name, "File variable", context) }
            environmentNames.filterNot(fileNameSet::contains).forEach { name ->
                addVariableCompletion(filtered, name, "Environment variable", context)
            }
        }
        dynamicVariables.filter { it.startsWith(context.prefix, ignoreCase = true) }.forEach { expression ->
            val insertion = expression + if (context.appendClosingDelimiter) "}}" else ""
            filtered.addElement(
                LookupElementBuilder.create(insertion)
                    .withPresentableText(expression)
                    .withTypeText("Dynamic variable")
            )
        }
    }

    private fun addVariableCompletion(
        result: CompletionResultSet,
        name: String,
        source: String,
        context: HttpVariableCompletionContext
    ) {
        val insertion = name + if (context.appendClosingDelimiter) "}}" else ""
        result.addElement(
            LookupElementBuilder.create(insertion)
                .withPresentableText(name)
                .withTypeText(source)
        )
    }

    private fun addHeaderNames(
        context: HttpHeaderCompletionContext.HeaderName,
        operations: List<OpenApiOperation>,
        result: CompletionResultSet
    ) {
        val filtered = result.withPrefixMatcher(context.prefix)
        val operationHeaders = operations.flatMap { operation ->
            operation.parameters.filter { it.location == "header" }.map { it.name } +
                listOfNotNull(operation.requestBodyContentType?.let { "Content-Type" })
        }
        (headerNames + operationHeaders).distinctBy { it.lowercase(Locale.ROOT) }.forEach { name ->
            val insertion = if (context.appendDelimiter) "$name: " else name
            filtered.addElement(
                LookupElementBuilder.create(insertion)
                    .withPresentableText(name)
                    .withTypeText(if (name in operationHeaders) "OpenAPI operation header" else "HTTP header")
            )
        }
    }

    private fun addHeaderValues(
        context: HttpHeaderCompletionContext.HeaderValue,
        operations: List<OpenApiOperation>,
        result: CompletionResultSet
    ) {
        val operationValues = operations.flatMap { operation ->
            operation.parameters.filter {
                it.location == "header" && it.name.equals(context.name, true)
            }.flatMap { it.enumValues }
        } + operations.mapNotNull { operation ->
            operation.requestBodyContentType?.takeIf { context.name.equals("Content-Type", true) }
        }
        val values = headerValues[context.name.lowercase(Locale.ROOT)].orEmpty() + operationValues
        val filtered = result.withPrefixMatcher(context.prefix)
        values.distinct().forEach { value ->
            filtered.addElement(
                LookupElementBuilder.create(value)
                    .withTypeText(if (value in operationValues) "OpenAPI operation value" else context.name)
            )
        }
    }

    private companion object {
        val variableNamePattern = Regex("[A-Za-z0-9_.-]+")
        val responseHandlerMembers = mapOf(
            "client" to listOf("log", "assert", "test", "exit", "global"),
            "client.global" to listOf("get", "set", "isEmpty", "clear", "clearAll", "headers"),
            "client.global.headers" to listOf("set", "clear"),
            "response" to listOf("status", "body", "headers", "contentType", "cookies", "cookiesByName"),
            "response.headers" to listOf("valueOf", "valuesOf"),
            "response.contentType" to listOf("mimeType", "charset"),
            "request" to listOf("method", "url", "headers", "body"),
            "request.headers" to listOf("valueOf", "valuesOf"),
            "console" to listOf("log")
        )
        val dynamicVariables = listOf(
            "\$uuid",
            "\$random.uuid",
            "\$timestamp",
            "\$isoTimestamp",
            "\$randomInt",
            "\$random.integer",
            "\$random.integer(0, 1000)",
            "\$random.float",
            "\$random.float(0, 1000)",
            "\$random.alphabetic(10)",
            "\$random.alphanumeric(10)",
            "\$random.hexadecimal(10)",
            "\$random.email"
        )
        val headerNames = listOf(
            "Accept",
            "Accept-Encoding",
            "Accept-Language",
            "Authorization",
            "Cache-Control",
            "Connection",
            "Content-Type",
            "Cookie",
            "If-Match",
            "If-None-Match",
            "Origin",
            "Pragma",
            "Range",
            "Referer",
            "User-Agent",
            "X-API-Key",
            "X-GraphQL-Operation-Name",
            "X-GraphQL-Variables",
            "X-HTTP-Method-Override",
            "X-Request-ID"
        )
        val headerValues = mapOf(
            "accept" to listOf("application/json", "application/xml", "text/html", "text/plain", "*/*"),
            "accept-encoding" to listOf("gzip", "deflate", "br"),
            "accept-language" to listOf("en", "en-US"),
            "authorization" to listOf("Bearer", "Basic"),
            "cache-control" to listOf("no-cache", "no-store", "max-age=0"),
            "connection" to listOf("keep-alive", "close"),
            "content-type" to listOf(
                "application/json",
                "application/x-www-form-urlencoded",
                "application/xml",
                "multipart/form-data",
                "text/plain"
            ),
            "pragma" to listOf("no-cache"),
            "x-http-method-override" to listOf("GET", "POST", "PUT", "PATCH", "DELETE")
        )
    }
}
