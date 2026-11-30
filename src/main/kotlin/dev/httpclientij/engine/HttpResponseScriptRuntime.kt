package dev.httpclientij.engine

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
    fun execute(script: String, responseStatus: Int, responseBody: Any?): HttpResponseScriptResult {
        val logs = mutableListOf<String>()
        val tests = mutableListOf<HttpResponseScriptTestResult>()
        val pendingTests = mutableListOf<Pair<String, Value>>()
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
                }
            )
        )
        val response = ProxyObject.fromMap(
            mapOf(
                "status" to responseStatus,
                "body" to toGuestValue(responseBody)
            )
        )
        val console = ProxyObject.fromMap(mapOf("log" to logger(logs)))
        val scriptError = try {
            createContext().use { context ->
                val bindings = context.getBindings("js")
                bindings.putMember("client", client)
                bindings.putMember("response", response)
                bindings.putMember("console", console)
                context.eval("js", script)
                pendingTests.forEach { (name, callback) ->
                    val failure = runCatching { callback.execute() }.exceptionOrNull()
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

data class HttpResponseScriptTestResult(val name: String, val passed: Boolean, val message: String?)

data class HttpResponseScriptResult(
    val logs: List<String>,
    val tests: List<HttpResponseScriptTestResult>,
    val error: String?
)
