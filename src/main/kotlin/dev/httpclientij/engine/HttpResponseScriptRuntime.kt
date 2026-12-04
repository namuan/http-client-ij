package dev.httpclientij.engine

import dev.httpclientij.core.HttpHeader
import dev.httpclientij.core.HttpRequest
import okhttp3.Cookie
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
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
import java.util.Locale

class HttpResponseScriptRuntime {
    fun execute(script: String, responseStatus: Int, responseBody: Any?): HttpResponseScriptResult =
        execute(script, HttpResponseScriptExchange(responseStatus, responseBody))

    fun execute(script: String, exchange: HttpResponseScriptExchange): HttpResponseScriptResult =
        execute(script, exchange, HttpResponseScriptGlobalState())

    fun execute(
        script: String,
        exchange: HttpResponseScriptExchange,
        globalState: HttpResponseScriptGlobalState
    ): HttpResponseScriptResult {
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
                },
                "global" to globalFacade(globalState)
            )
        )
        val responseCookies = responseCookies(exchange)
        val response = ProxyObject.fromMap(
            mapOf(
                "status" to exchange.responseStatus,
                "body" to toGuestValue(exchange.responseBody),
                "headers" to headersFacade(exchange.responseHeaders),
                "cookies" to ProxyExecutable { ProxyArray.fromList(responseCookies.map(::cookieFacade)) },
                "cookiesByName" to ProxyExecutable { arguments ->
                    val name = arguments.firstOrNull()?.takeIf(Value::isString)?.asString()
                        ?: throw IllegalArgumentException("response.cookiesByName requires a cookie name")
                    ProxyArray.fromList(responseCookies.filter { it.name == name }.map(::cookieFacade))
                },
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

    private fun globalFacade(state: HttpResponseScriptGlobalState) = ProxyObject.fromMap(
        mapOf(
            "get" to ProxyExecutable { arguments -> state.variables[globalVariableName(arguments, "client.global.get")] },
            "set" to ProxyExecutable { arguments ->
                val name = globalVariableName(arguments, "client.global.set")
                val value = arguments.getOrNull(1)
                    ?: throw IllegalArgumentException("client.global.set requires a value")
                state.variables[name] = scalarString(value, "client.global.set")
                null
            },
            "isEmpty" to ProxyExecutable { arguments ->
                state.variables[globalVariableName(arguments, "client.global.isEmpty")].isNullOrEmpty()
            },
            "clear" to ProxyExecutable { arguments ->
                state.variables.remove(globalVariableName(arguments, "client.global.clear"))
                null
            },
            "clearAll" to ProxyExecutable {
                state.variables.clear()
                null
            },
            "headers" to globalHeadersFacade(state)
        )
    )

    private fun globalHeadersFacade(state: HttpResponseScriptGlobalState) = ProxyObject.fromMap(
        mapOf(
            "set" to ProxyExecutable { arguments ->
                val name = arguments.firstOrNull()?.takeIf(Value::isString)?.asString()
                    ?: throw IllegalArgumentException("client.global.headers.set requires a header name")
                if (!HTTP_HEADER_NAME_PATTERN.matches(name)) throw IllegalArgumentException("Invalid global header name")
                val value = arguments.getOrNull(1)
                    ?: throw IllegalArgumentException("client.global.headers.set requires a value")
                val headerValue = scalarString(value, "client.global.headers.set")
                if ('\r' in headerValue || '\n' in headerValue) {
                    throw IllegalArgumentException("Global header values cannot contain line breaks")
                }
                state.headers[name.lowercase(Locale.ROOT)] = HttpHeader(name, headerValue)
                null
            },
            "clear" to ProxyExecutable { arguments ->
                val name = arguments.firstOrNull()?.takeIf(Value::isString)?.asString()
                    ?: throw IllegalArgumentException("client.global.headers.clear requires a header name")
                state.headers.remove(name.lowercase(Locale.ROOT))
                null
            }
        )
    )

    private fun globalVariableName(arguments: Array<out Value>, operation: String): String {
        val name = arguments.firstOrNull()?.takeIf(Value::isString)?.asString()
            ?: throw IllegalArgumentException("$operation requires a variable name")
        if (!GLOBAL_VARIABLE_NAME_PATTERN.matches(name)) throw IllegalArgumentException("Invalid global variable name: $name")
        return name
    }

    private fun scalarString(value: Value, operation: String): String = when {
        value.isString -> value.asString()
        value.isBoolean || value.isNumber -> value.toString()
        value.isNull -> "null"
        else -> throw IllegalArgumentException("$operation supports strings, numbers, booleans, and null; serialize objects with JSON.stringify")
    }

    private fun responseCookies(exchange: HttpResponseScriptExchange): List<Cookie> {
        val url = exchange.request?.url?.toHttpUrlOrNull() ?: return emptyList()
        val headers = Headers.Builder().apply {
            exchange.responseHeaders.filter { it.name.equals("Set-Cookie", true) }
                .forEach { add(it.name, it.value) }
        }.build()
        return Cookie.parseAll(url, headers)
    }

    private fun cookieFacade(cookie: Cookie) = ProxyObject.fromMap(
        mapOf(
            "name" to cookie.name,
            "value" to cookie.value,
            "expiresAt" to cookie.expiresAt,
            "domain" to cookie.domain,
            "path" to cookie.path,
            "secure" to cookie.secure,
            "httpOnly" to cookie.httpOnly,
            "persistent" to cookie.persistent,
            "hostOnly" to cookie.hostOnly
        )
    )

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
        val GLOBAL_VARIABLE_NAME_PATTERN = Regex("[A-Za-z0-9_.-]+")
        val HTTP_HEADER_NAME_PATTERN = Regex("""[!#$%&'*+.^_`|~0-9A-Za-z-]+""")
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

class HttpResponseScriptGlobalState {
    internal val variables = linkedMapOf<String, String>()
    internal val headers = linkedMapOf<String, HttpHeader>()

    internal fun clear() {
        variables.clear()
        headers.clear()
    }
}

data class HttpResponseScriptTestResult(val name: String, val passed: Boolean, val message: String?)

data class HttpResponseScriptResult(
    val logs: List<String>,
    val tests: List<HttpResponseScriptTestResult>,
    val error: String?
)
