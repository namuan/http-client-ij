package dev.httpclientij.engine

import dev.httpclientij.core.HttpHeader
import dev.httpclientij.core.HttpRequest
import org.graalvm.polyglot.Context
import org.graalvm.polyglot.EnvironmentAccess
import org.graalvm.polyglot.HostAccess
import org.graalvm.polyglot.io.IOAccess
import org.graalvm.polyglot.PolyglotAccess
import org.graalvm.polyglot.ResourceLimits
import org.graalvm.polyglot.Value
import org.graalvm.polyglot.proxy.ProxyArray
import org.graalvm.polyglot.proxy.ProxyExecutable
import org.graalvm.polyglot.proxy.ProxyObject

class HttpResponseScriptRuntime {
    fun execute(script: String, responseStatus: Int, responseBody: Any?): HttpResponseScriptResult =
        execute(script, HttpResponseScriptExchange(responseStatus, responseBody))

    fun execute(script: String, exchange: HttpResponseScriptExchange): HttpResponseScriptResult {
        val logs = mutableListOf<String>()
        val tests = mutableListOf<HttpResponseScriptTestResult>()
        val pendingTests = mutableListOf<Pair<String, Value>>()
        var exitRequested = false
        val client = ProxyObject.fromMap(
            mapOf(
                "log" to logger(logs),
                "assert" to ProxyExecutable { arguments ->
                    val passed = arguments.firstOrNull()?.takeIf(Value::isBoolean)?.asBoolean() == true
                    if (!passed) {
                        throw IllegalStateException(arguments.getOrNull(1)?.let(::displayValue) ?: "Assertion failed")
                    }
                    null
                },
                "test" to ProxyExecutable { arguments ->
                    val name = arguments.getOrNull(0)?.let(::displayValue)?.take(MAX_LOG_MESSAGE_LENGTH) ?: "Unnamed test"
                    val callback = arguments.getOrNull(1)
                        ?: throw IllegalArgumentException("client.test requires a callback")
                    if (!callback.canExecute()) throw IllegalArgumentException("client.test callback must be a function")
                    if (pendingTests.size >= MAX_TESTS) throw IllegalStateException("Maximum response handler test count exceeded.")
                    pendingTests += name to callback
                    null
                },
                "exit" to ProxyExecutable {
                    exitRequested = true
                    throw IllegalStateException("Response handler exited.")
                }
            )
        )
        val response = ProxyObject.fromMap(
            mapOf(
                "status" to exchange.responseStatus,
                "body" to toGuestValue(exchange.responseBody),
                "headers" to headersFacade(exchange.responseHeaders),
                "contentType" to ProxyObject.fromMap(
                    mapOf(
                        "mimeType" to exchange.contentType.mimeType,
                        "charset" to exchange.contentType.charset
                    )
                )
            )
        )
        val request = ProxyObject.fromMap(
            mapOf(
                "method" to exchange.request?.method,
                "url" to exchange.request?.url,
                "headers" to headersFacade(exchange.request?.headers.orEmpty()),
                "body" to exchange.request?.body
            )
        )
        val console = ProxyObject.fromMap(mapOf("log" to logger(logs)))
        val scriptError = try {
            createContext().use { context ->
                val bindings = context.getBindings("js")
                bindings.putMember("client", client)
                bindings.putMember("response", response)
                bindings.putMember("request", request)
                bindings.putMember("console", console)
                val evaluationFailure = runCatching { context.eval("js", script) }.exceptionOrNull()
                if (evaluationFailure != null && !exitRequested) throw evaluationFailure
                exitRequested = false
                for ((name, callback) in pendingTests) {
                    val failure = runCatching { callback.execute() }.exceptionOrNull()
                    if (exitRequested) break
                    tests += HttpResponseScriptTestResult(name, failure == null, failure?.message?.take(MAX_LOG_MESSAGE_LENGTH))
                }
            }
            null
        } catch (failure: Exception) {
            (failure.message ?: failure.javaClass.simpleName).take(MAX_LOG_MESSAGE_LENGTH)
        }
        return HttpResponseScriptResult(logs, tests, scriptError)
    }

    private fun createContext(): Context = Context.newBuilder("js")
        .allowAllAccess(false)
        .allowHostAccess(HostAccess.NONE)
        .allowHostClassLookup { false }
        .allowIO(IOAccess.NONE)
        .allowCreateThread(false)
        .allowCreateProcess(false)
        .allowNativeAccess(false)
        .allowEnvironmentAccess(EnvironmentAccess.NONE)
        .allowPolyglotAccess(PolyglotAccess.NONE)
        .resourceLimits(ResourceLimits.newBuilder().statementLimit(MAX_STATEMENTS) { true }.build())
        .build()

    private fun headersFacade(headers: List<HttpHeader>) = ProxyObject.fromMap(
        mapOf(
            "valueOf" to ProxyExecutable { arguments ->
                val name = arguments.firstOrNull()?.takeIf(Value::isString)?.asString()
                headers.firstOrNull { it.name.equals(name, true) }?.value
            },
            "valuesOf" to ProxyExecutable { arguments ->
                val name = arguments.firstOrNull()?.takeIf(Value::isString)?.asString()
                ProxyArray.fromList(headers.filter { it.name.equals(name, true) }.map { it.value })
            }
        )
    )

    private fun logger(logs: MutableList<String>) = ProxyExecutable { arguments ->
        if (logs.size < MAX_LOG_MESSAGES) {
            logs += arguments.joinToString(" ", transform = ::displayValue).take(MAX_LOG_MESSAGE_LENGTH)
        } else if (logs.size == MAX_LOG_MESSAGES) {
            logs += "Additional log messages omitted."
        }
        null
    }

    private fun displayValue(value: Value): String = when {
        value.isNull -> "null"
        value.isString -> value.asString()
        else -> value.toString()
    }

    private fun toGuestValue(value: Any?): Any? = when (value) {
        is Map<*, *> -> ProxyObject.fromMap(value.entries.associate { (key, nested) -> key.toString() to toGuestValue(nested) })
        is List<*> -> ProxyArray.fromList(value.map(::toGuestValue))
        else -> value
    }

    private companion object {
        const val MAX_STATEMENTS = 1_000_000L
        const val MAX_LOG_MESSAGES = 100
        const val MAX_LOG_MESSAGE_LENGTH = 4096
        const val MAX_TESTS = 100
    }
}

data class HttpResponseScriptExchange(
    val responseStatus: Int,
    val responseBody: Any?,
    val responseHeaders: List<HttpHeader> = emptyList(),
    val contentType: HttpResponseScriptContentType = HttpResponseScriptContentType(null, null),
    val request: HttpRequest? = null
)

data class HttpResponseScriptContentType(val mimeType: String?, val charset: String?)

data class HttpResponseScriptTestResult(val name: String, val passed: Boolean, val message: String?)

data class HttpResponseScriptResult(
    val logs: List<String>,
    val tests: List<HttpResponseScriptTestResult>,
    val error: String?
)
