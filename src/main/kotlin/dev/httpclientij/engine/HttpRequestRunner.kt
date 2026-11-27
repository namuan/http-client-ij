package dev.httpclientij.engine

import dev.httpclientij.core.FileVariableParseResult
import dev.httpclientij.core.HttpRequest
import dev.httpclientij.core.HttpRequestParser
import dev.httpclientij.core.HttpVariableResolver
import dev.httpclientij.core.RequestParseResult
import dev.httpclientij.core.VariableResolutionResult
import okhttp3.Call
import java.io.InterruptedIOException
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class HttpRequestRunner(
    private val transport: HttpTransport = HttpTransport(),
    private val environmentLoader: HttpEnvironmentLoader = HttpEnvironmentLoader(),
    private val historyRecorder: (HttpHistoryRecord) -> Unit = {}
) {
    private val activeSession = AtomicReference<Session?>()

    fun execute(requests: List<HttpRequest>, progressHandler: (String) -> Unit): String =
        withSession { session -> executeRequests(session, requests, progressHandler) }

    fun executeAt(source: String, offset: Int, progressHandler: (String) -> Unit): String =
        executeAt(source, offset, null, null, null, progressHandler)

    fun executeAt(
        source: String,
        offset: Int,
        requestFilePath: String?,
        projectRoot: String?,
        environmentName: String?,
        progressHandler: (String) -> Unit
    ): String = withSession { session ->
        when (val parsed = HttpRequestParser.parseAt(source, offset)) {
            is RequestParseResult.Failure -> "Cannot run request\n${parsed.message}"
            is RequestParseResult.Success -> {
                val fileVariables = HttpVariableResolver.parseFileVariables(source)
                if (fileVariables is FileVariableParseResult.Failure) {
                    "Cannot run request\n${fileVariables.message}\nSource offset: ${fileVariables.offset}"
                } else {
                    when (val environment = loadSelectedEnvironment(environmentName, requestFilePath, projectRoot)) {
                        is EnvironmentVariablesResult.Failure -> "Cannot run request\n${environment.message}"
                        is EnvironmentVariablesResult.Success -> {
                            val variables = (fileVariables as FileVariableParseResult.Success).variables
                            when (val resolved = HttpVariableResolver.resolve(parsed.request, environment.variables, variables)) {
                                is VariableResolutionResult.Failure -> "Cannot run request\n${resolved.message}"
                                is VariableResolutionResult.Success -> executeRequests(session, listOf(resolved.request), progressHandler)
                            }
                        }
                    }
                }
            }
        }
    }

    fun executeAll(source: String, progressHandler: (String) -> Unit): String =
        executeAll(source, null, null, null, progressHandler)

    fun executeAll(
        source: String,
        requestFilePath: String?,
        projectRoot: String?,
        environmentName: String?,
        progressHandler: (String) -> Unit
    ): String = withSession { session ->
        val results = HttpRequestParser.parseAll(source)
        val failure = results.filterIsInstance<RequestParseResult.Failure>().firstOrNull()
        if (failure != null) {
            return@withSession "Cannot run file; no requests were sent.\n${failure.message}\nSource offset: ${failure.offset}"
        }
        val fileVariables = HttpVariableResolver.parseFileVariables(source)
        if (fileVariables is FileVariableParseResult.Failure) {
            return@withSession "Cannot run file; no requests were sent.\n${fileVariables.message}\nSource offset: ${fileVariables.offset}"
        }
        val environment = loadSelectedEnvironment(environmentName, requestFilePath, projectRoot)
        if (environment is EnvironmentVariablesResult.Failure) {
            return@withSession "Cannot run file; no requests were sent.\n${environment.message}"
        }
        val environmentValues = (environment as EnvironmentVariablesResult.Success).variables
        val fileValues = (fileVariables as FileVariableParseResult.Success).variables
        val requests = results.filterIsInstance<RequestParseResult.Success>().map { it.request }
        val resolvedRequests = mutableListOf<HttpRequest>()
        for ((index, request) in requests.withIndex()) {
            when (val resolved = HttpVariableResolver.resolve(request, environmentValues, fileValues)) {
                is VariableResolutionResult.Failure -> return@withSession "Cannot run file; no requests were sent.\nRequest ${index + 1}: ${resolved.message}"
                is VariableResolutionResult.Success -> resolvedRequests += resolved.request
            }
        }
        executeRequests(session, resolvedRequests, progressHandler)
    }

    fun cancel() {
        activeSession.get()?.let { session ->
            session.cancelled.set(true)
            session.activeCall.get()?.cancel()
        }
    }

    fun dispose() {
        cancel()
        transport.dispose()
    }

    private fun loadSelectedEnvironment(
        environmentName: String?,
        requestFilePath: String?,
        projectRoot: String?
    ): EnvironmentVariablesResult = if (environmentName == null) {
        EnvironmentVariablesResult.Success(emptyMap())
    } else {
        environmentLoader.loadVariables(environmentName, requestFilePath, projectRoot)
    }

    private fun withSession(operation: (Session) -> String): String {
        val session = Session()
        if (!activeSession.compareAndSet(null, session)) {
            return "Another request is running. Cancel it before starting a new request."
        }
        return try {
            operation(session)
        } finally {
            activeSession.compareAndSet(session, null)
        }
    }

    private fun executeRequests(
        session: Session,
        requests: List<HttpRequest>,
        progressHandler: (String) -> Unit
    ): String {
        val output = StringBuilder()
        if (requests.isEmpty()) return "No HTTP requests to run."
        for ((index, request) in requests.withIndex()) {
            if (session.cancelled.get()) {
                appendCancellation(output)
                progressHandler(output.toString())
                return output.toString()
            }
            val requestSnapshot = transport.requestSnapshot(request)
            val requestDetails = transport.formatRequest(requestSnapshot)
            val call = runCatching { transport.newCall(request) }.getOrElse { failure ->
                val message = "Cannot prepare request: ${failure.javaClass.simpleName}"
                recordHistory(requestSnapshot, null, message)
                val result = formatExchange(requestDetails, "RESPONSE\n------\n$message")
                appendResult(output, index, requests.size, request.name, result)
                progressHandler(output.toString())
                return output.toString()
            }
            session.activeCall.set(call)
            if (session.cancelled.get()) call.cancel()
            val started = System.nanoTime()
            var failureMessage: String? = null
            val response = try {
                call.execute().use { result ->
                    val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                    transport.responseSnapshot(result, elapsedMillis).also {
                        recordHistory(requestSnapshot, it, null)
                    }
                }
            } catch (failure: Exception) {
                failureMessage = if (call.isCanceled() || failure is InterruptedIOException) {
                    "Request cancelled."
                } else {
                    "Request failed: ${failure.javaClass.simpleName}"
                }
                recordHistory(requestSnapshot, null, failureMessage)
                null
            } finally {
                session.activeCall.compareAndSet(call, null)
            }
            val responseDetails = response?.let(transport::formatResponse)
                ?: "RESPONSE\n------\n${failureMessage.orEmpty()}"
            val result = formatExchange(requestDetails, responseDetails)
            val withinOutputLimit = appendResult(output, index, requests.size, request.name, result)
            progressHandler(output.toString())
            if (!withinOutputLimit) return output.toString()
            if (session.cancelled.get()) {
                appendCancellation(output)
                progressHandler(output.toString())
                return output.toString()
            }
            if (responseDetails.startsWith("RESPONSE\n------\nRequest failed:")) {
                return output.toString()
            }
        }
        return output.toString()
    }

    private fun recordHistory(
        request: HttpHistoryRequest,
        response: HttpHistoryResponse?,
        error: String?
    ) {
        historyRecorder(
            HttpHistoryRecord(
                recordedAt = Instant.now().toString(),
                request = request,
                response = response,
                error = error
            )
        )
    }

    private fun formatExchange(requestDetails: String, responseDetails: String): String =
        "$requestDetails\n\n$responseDetails"

    private fun appendResult(output: StringBuilder, index: Int, total: Int, name: String?, result: String): Boolean {
        val label = buildString {
            append("Request ").append(index + 1).append('/').append(total)
            if (name != null) append(" — ").append(name)
            append('\n')
        }
        val entry = "$label$result\n\n"
        if (output.length + entry.length > MAX_OUTPUT_LENGTH) {
            val remaining = (MAX_OUTPUT_LENGTH - output.length).coerceAtLeast(0)
            output.append(entry.take(remaining))
            output.append("\n[Run All output limit reached; remaining requests were not run.]")
            return false
        }
        output.append(entry)
        return true
    }

    private fun appendCancellation(output: StringBuilder) {
        if (output.isNotEmpty()) output.append('\n')
        output.append("Execution cancelled. Remaining requests were not run.")
    }

    private class Session {
        val cancelled = AtomicBoolean(false)
        val activeCall = AtomicReference<Call?>()
    }

    private companion object {
        const val MAX_OUTPUT_LENGTH = 65_536
    }
}
