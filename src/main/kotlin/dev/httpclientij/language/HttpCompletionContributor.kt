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
import java.util.Locale

class HttpCompletionContributor : CompletionContributor() {
    override fun beforeCompletion(context: CompletionInitializationContext) {
        val completion = HttpHeaderCompletionContextDetector.detect(
            context.file.text,
            context.editor.caretModel.offset
        ) ?: return
        context.setReplacementOffset(
            when (completion) {
                is HttpHeaderCompletionContext.HeaderName -> completion.replacementStart
                is HttpHeaderCompletionContext.HeaderValue -> completion.replacementStart
            }
        )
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
                    when (val completion = HttpHeaderCompletionContextDetector.detect(parameters.originalFile.text, parameters.offset)) {
                        is HttpHeaderCompletionContext.HeaderName -> addHeaderNames(completion, result)
                        is HttpHeaderCompletionContext.HeaderValue -> addHeaderValues(completion, result)
                        null -> Unit
                    }
                }
            }
        )
    }

    private fun addHeaderNames(context: HttpHeaderCompletionContext.HeaderName, result: CompletionResultSet) {
        val filtered = result.withPrefixMatcher(context.prefix)
        headerNames.forEach { name ->
            val insertion = if (context.appendDelimiter) "$name: " else name
            filtered.addElement(
                LookupElementBuilder.create(insertion)
                    .withPresentableText(name)
                    .withTypeText("HTTP header")
            )
        }
    }

    private fun addHeaderValues(context: HttpHeaderCompletionContext.HeaderValue, result: CompletionResultSet) {
        val values = headerValues[context.name.lowercase(Locale.ROOT)].orEmpty()
        val filtered = result.withPrefixMatcher(context.prefix)
        values.forEach { value ->
            filtered.addElement(LookupElementBuilder.create(value).withTypeText(context.name))
        }
    }

    private companion object {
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
