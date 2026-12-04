package dev.httpclientij.engine

import dev.httpclientij.core.FileVariableParseResult
import dev.httpclientij.core.HttpHeader
import dev.httpclientij.core.HttpRequest
import dev.httpclientij.core.HttpResponseAssertion
import dev.httpclientij.core.HttpResponseAssertionData
import dev.httpclientij.core.HttpResponseAssertionEvaluator
import dev.httpclientij.core.HttpResponseAssertionResult
import dev.httpclientij.core.HttpRequestParser
import dev.httpclientij.core.HttpVariableResolver
import dev.httpclientij.core.HttpResponseReferencesResult
import dev.httpclientij.core.HttpResponseVariableData
import dev.httpclientij.core.HttpResponseVariableReference
import dev.httpclientij.core.HttpResponseVariableResolver
import dev.httpclientij.core.HttpResponseVariableValueResult
import dev.httpclientij.core.RequestParseResult
import dev.httpclientij.core.VariableResolutionResult
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import java.io.InterruptedIOException
import java.nio.file.Path
import java.time.Instant
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class HttpExecutionResult(val output: String, val successful: Boolean)

class HttpRequestRunner(
    private val transport: HttpTransport = HttpTransport(),
    private val environmentLoader: HttpEnvironmentLoader = HttpEnvironmentLoader(),
    private val historyRecorder: (HttpHistoryRecord) -> Unit = {},
    private val responseScriptRuntime: HttpResponseScriptRuntime = HttpResponseScriptRuntime(),
    private val saveLiveBodyFiles: Boolean = false
) {
    private val activeSession = AtomicReference<Session?>()
    private val latestBodyFiles = AtomicReference<HttpLiveBodies?>()
    private val disposed = AtomicBoolean(false)
    private val responseScriptGlobalState = HttpResponseScriptGlobalState()

    fun execute(requests: List<HttpRequest>, progressHandler: (String) -> Unit): String =
        withSession("Another request is running. Cancel it before starting a new request.") { session ->
            when (val plan = planRequests(requests, emptyMap(), emptyMap(), responseScriptGlobalState.variables)) {
                is RequestPlanResult.Failure -> plan.message
                is RequestPlanResult.Success -> executeRequests(
                    session,
                    requests,
                    emptyMap(),
                    emptyMap(),
                    plan.plan,
                    progressHandler,
                    true,
                    responseScriptGlobalState = responseScriptGlobalState
                )
            }
        }

    fun executeAt(source: String, offset: Int, progressHandler: (String) -> Unit): String =
        executeAt(source, offset, null, null, null, progressHandler)

    fun executeAt(
        source: String,
        offset: Int,
        requestFilePath: String?,
        projectRoot: String?,
        environmentName: String?,
        progressHandler: (String) -> Unit
    ): String = withSession("Another request is running. Cancel it before starting a new request.") { session ->
        when (val parsed = HttpRequestParser.parseAt(source, offset)) {
            is RequestParseResult.Failure -> "Cannot run request\n${parsed.message}"
            is RequestParseResult.Success -> {
                when (val references = HttpResponseVariableResolver.references(parsed.request)) {
                    is HttpResponseReferencesResult.Failure -> return@withSession "Cannot run request\n${references.message}"
                    is HttpResponseReferencesResult.Success -> if (references.references.isNotEmpty()) {
                        return@withSession "Cannot run request\nResponse references are only available when running the whole file."
                    }
                }
                val fileVariables = HttpVariableResolver.parseFileVariables(source)
                if (fileVariables is FileVariableParseResult.Failure) {
                    "Cannot run request\n${fileVariables.message}\nSource offset: ${fileVariables.offset}"
                } else {
                    when (val environment = loadSelectedEnvironment(environmentName, requestFilePath, projectRoot)) {
                        is EnvironmentVariablesResult.Failure -> "Cannot run request\n${environment.message}"
                        is EnvironmentVariablesResult.Success -> {
                            val variables = (fileVariables as FileVariableParseResult.Success).variables
                            when (val resolved = HttpVariableResolver.resolve(
                                parsed.request,
                                environment.variables,
                                variables,
                                globalVariables = responseScriptGlobalState.variables
                            )) {
                                is VariableResolutionResult.Failure -> "Cannot run request\n${resolved.message}"
                                is VariableResolutionResult.Success -> {
                                    val requests = listOf(parsed.request)
                                    when (val plan = planRequests(
                                        listOf(resolved.request),
                                        environment.variables,
                                        variables,
                                        responseScriptGlobalState.variables
                                    )) {
                                        is RequestPlanResult.Failure -> "Cannot run request\n${plan.message.substringAfter('\n')}"
                                        is RequestPlanResult.Success -> executeRequests(
                                            session,
                                            requests,
                                            environment.variables,
                                            variables,
                                            plan.plan,
                                            progressHandler,
                                            false,
                                            responseScriptGlobalState = responseScriptGlobalState
                                        )
                                    }
                                }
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
    ): String = executeAllDetailed(source, requestFilePath, projectRoot, environmentName, progressHandler).output

    fun executeAllDetailed(
        source: String,
        requestFilePath: String?,
        projectRoot: String?,
        environmentName: String?,
        progressHandler: (String) -> Unit
    ): HttpExecutionResult = withSession(
        HttpExecutionResult("Another request is running. Cancel it before starting a new request.", false)
    ) { session ->
        responseScriptGlobalState.clear()
        val results = HttpRequestParser.parseAll(source)
        val failure = results.filterIsInstance<RequestParseResult.Failure>().firstOrNull()
        if (failure != null) {
            return@withSession HttpExecutionResult(
                "Cannot run file; no requests were sent.\n${failure.message}\nSource offset: ${failure.offset}",
                false
            )
        }
        val fileVariables = HttpVariableResolver.parseFileVariables(source)
        if (fileVariables is FileVariableParseResult.Failure) {
            return@withSession HttpExecutionResult(
                "Cannot run file; no requests were sent.\n${fileVariables.message}\nSource offset: ${fileVariables.offset}",
                false
            )
        }
        val environment = loadSelectedEnvironment(environmentName, requestFilePath, projectRoot)
        if (environment is EnvironmentVariablesResult.Failure) {
            return@withSession HttpExecutionResult("Cannot run file; no requests were sent.\n${environment.message}", false)
        }
        val environmentValues = (environment as EnvironmentVariablesResult.Success).variables
        val fileValues = (fileVariables as FileVariableParseResult.Success).variables
        val requests = results.filterIsInstance<RequestParseResult.Success>().map { it.request }
        when (val plan = planRequests(requests, environmentValues, fileValues)) {
            is RequestPlanResult.Failure -> HttpExecutionResult(plan.message, false)
            is RequestPlanResult.Success -> {
                val status = RunStatus()
                val output = executeRequests(
                    session,
                    requests,
                    environmentValues,
                    fileValues,
                    plan.plan,
                    progressHandler,
                    true,
                    status,
                    responseScriptGlobalState
                )
                HttpExecutionResult(output, !status.failed)
            }
        }
    }

    internal fun savedBodyDirectory(): Path? = latestBodyFiles.get()?.savedDirectory

    fun cancel() {
        activeSession.get()?.let { session ->
            session.cancelled.set(true)
            session.activeCall.get()?.cancel()
        }
    }

    fun dispose() {
        disposed.set(true)
        cancel()
        latestBodyFiles.getAndSet(null)?.close()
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

    private fun planRequests(
        requests: List<HttpRequest>,
        environmentVariables: Map<String, String>,
        fileVariables: Map<String, String>,
        globalVariables: Map<String, String> = emptyMap()
    ): RequestPlanResult {
        val referencesByIndex = mutableListOf<List<HttpResponseVariableReference>>()
        for ((index, request) in requests.withIndex()) {
            when (val references = HttpResponseVariableResolver.references(request)) {
                is HttpResponseReferencesResult.Failure -> return RequestPlanResult.Failure(
                    "Cannot run file; no requests were sent.\nRequest ${index + 1}: ${references.message}"
                )
                is HttpResponseReferencesResult.Success -> referencesByIndex += references.references
            }
        }
        for ((index, references) in referencesByIndex.withIndex()) {
            for (reference in references) {
                val matches = requests.withIndex().filter { it.value.name == reference.requestName }
                if (matches.isEmpty()) {
                    return RequestPlanResult.Failure(
                        "Cannot run file; no requests were sent.\nRequest ${index + 1}: Unknown named request '${reference.requestName}'."
                    )
                }
                if (matches.size > 1) {
                    return RequestPlanResult.Failure(
                        "Cannot run file; no requests were sent.\nRequest ${index + 1}: Request name '${reference.requestName}' is ambiguous."
                    )
                }
                if (matches.single().index >= index) {
                    return RequestPlanResult.Failure(
                        "Cannot run file; no requests were sent.\nRequest ${index + 1}: Response reference '${reference.requestName}' must refer to an earlier request."
                    )
                }
            }
        }
        for ((index, request) in requests.withIndex()) {
            val responseValues = referencesByIndex[index].associate { reference ->
                val wholeUrl = request.url.startsWith("{{${reference.expression}}}")
                reference.expression to if (wholeUrl) "https://example.test" else "response-value"
            }
            when (val resolved = HttpVariableResolver.resolve(
                request,
                environmentVariables,
                fileVariables,
                responseValues,
                globalVariables,
                allowUnresolvedVariables = requests.take(index).any { it.responseHandler != null }
            )) {
                is VariableResolutionResult.Failure -> return RequestPlanResult.Failure(
                    "Cannot run file; no requests were sent.\nRequest ${index + 1}: ${resolved.message}"
                )
                is VariableResolutionResult.Success -> if (referencesByIndex[index].isEmpty()) {
                    when (val prepared = HttpGraphQlRequestAdapter.prepare(resolved.request)) {
                        is HttpGraphQlPreparationResult.Failure -> return RequestPlanResult.Failure(
                            "Cannot run file; no requests were sent.\nRequest ${index + 1}: ${prepared.message}"
                        )
                        is HttpGraphQlPreparationResult.Prepared -> Unit
                    }
                }
            }
        }
        val lastReferenceIndex = mutableMapOf<String, Int>()
        val bodyReferences = mutableSetOf<String>()
        for ((index, references) in referencesByIndex.withIndex()) {
            references.forEach { reference ->
                lastReferenceIndex[reference.requestName] = index
                if (reference.source == HttpResponseVariableReference.Source.BODY) bodyReferences += reference.requestName
            }
        }
        return RequestPlanResult.Success(RequestPlan(referencesByIndex, lastReferenceIndex, bodyReferences))
    }

    private fun <T> withSession(busyResult: T, operation: (Session) -> T): T {
        val session = Session(HttpLiveBodies(saveLiveBodyFiles))
        if (disposed.get() || !activeSession.compareAndSet(null, session)) {
            return busyResult
        }
        return try {
            latestBodyFiles.getAndSet(session.bodies)?.close()
            if (disposed.get()) {
                latestBodyFiles.getAndSet(null)?.close()
                return busyResult
            }
            operation(session)
        } finally {
            activeSession.compareAndSet(session, null)
        }
    }

    private fun executeRequests(
        session: Session,
        requests: List<HttpRequest>,
        environmentVariables: Map<String, String>,
        fileVariables: Map<String, String>,
        plan: RequestPlan,
        progressHandler: (String) -> Unit,
        includeAssertionSummary: Boolean,
        runStatus: RunStatus? = null,
        responseScriptGlobalState: HttpResponseScriptGlobalState = this.responseScriptGlobalState
    ): String {
        val output = StringBuilder()
        val responseDataByName = mutableMapOf<String, HttpResponseVariableData>()
        val assertionSummary = mutableListOf<AssertionSummaryEntry>()
        fun finish(): String {
            if (includeAssertionSummary && assertionSummary.isNotEmpty()) {
                val passed = assertionSummary.count { it.result.passed }
                val failed = assertionSummary.size - passed
                output.append("\nASSERTION SUMMARY\n-----------------\n")
                output.append("$passed passed, $failed failed\n")
                assertionSummary.filterNot { it.result.passed }.forEach { entry ->
                    output.append("Request ").append(entry.index + 1)
                    entry.requestName?.let { output.append(" — ").append(it) }
                    output.append(" — ").append(entry.result.expression)
                    entry.result.detail?.let { output.append(" — ").append(it) }
                    output.append('\n')
                }
            }
            return output.toString()
        }
        if (requests.isEmpty()) {
            runStatus?.failed = true
            return "No HTTP requests to run."
        }
        for ((index, request) in requests.withIndex()) {
            if (session.cancelled.get()) {
                runStatus?.failed = true
                appendCancellation(output)
                progressHandler(output.toString())
                return finish()
            }
            val references = plan.referencesByIndex[index]
            val resolvedResponseValues = linkedMapOf<String, String>()
            for (reference in references) {
                val data = responseDataByName[reference.requestName]
                    ?: run {
                        appendPreparationFailure(
                            output,
                            index,
                            requests.size,
                            request,
                            "Response from '${reference.requestName}' is unavailable; the dependent request was not sent.",
                            progressHandler
                        )
                        runStatus?.failed = true
                        return finish()
                    }
                when (val value = HttpResponseVariableResolver.resolve(reference, data)) {
                    is HttpResponseVariableValueResult.Failure -> {
                        appendPreparationFailure(
                            output,
                            index,
                            requests.size,
                            request,
                            "${value.message} The dependent request was not sent.",
                            progressHandler
                        )
                        runStatus?.failed = true
                        return finish()
                    }
                    is HttpResponseVariableValueResult.Success -> resolvedResponseValues[reference.expression] = value.value
                }
            }
            plan.lastReferenceIndex.filterValues { it == index }.keys.forEach { responseDataByName.remove(it) }
            val requestWithGlobalHeaders = applyGlobalHeaders(request, responseScriptGlobalState.headers.values)
            val resolvedRequest = when (val resolved = HttpVariableResolver.resolve(
                requestWithGlobalHeaders,
                environmentVariables,
                fileVariables,
                resolvedResponseValues,
                responseScriptGlobalState.variables
            )) {
                is VariableResolutionResult.Failure -> {
                    appendPreparationFailure(
                        output,
                        index,
                        requests.size,
                        request,
                        "${resolved.message} The dependent request was not sent.",
                        progressHandler
                    )
                    runStatus?.failed = true
                    return finish()
                }
                is VariableResolutionResult.Success -> resolved.request
            }
            val transportRequest = when (val prepared = HttpGraphQlRequestAdapter.prepare(resolvedRequest)) {
                is HttpGraphQlPreparationResult.Failure -> {
                    appendPreparationFailure(output, index, requests.size, request, prepared.message, progressHandler)
                    runStatus?.failed = true
                    return finish()
                }
                is HttpGraphQlPreparationResult.Prepared -> prepared.request
            }
            val hasGlobalState = responseScriptGlobalState.variables.isNotEmpty() || responseScriptGlobalState.headers.isNotEmpty()
            val displayRequest = when {
                hasGlobalState -> request
                references.isEmpty() -> transportRequest
                else -> (HttpGraphQlRequestAdapter.prepare(request) as? HttpGraphQlPreparationResult.Prepared)?.request ?: request
            }
            val requestSnapshot = transport.requestSnapshot(displayRequest)
            val requestDetails = transport.formatLiveRequest(displayRequest, requestSnapshot, session.bodies)
            val call = runCatching { transport.newCall(transportRequest) }.getOrElse { failure ->
                runStatus?.failed = true
                val message = "Cannot prepare request: ${failure.javaClass.simpleName}"
                recordHistory(requestSnapshot, null, message)
                val result = formatExchange(requestDetails, "RESPONSE\n------\n$message")
                appendResult(output, index, requests.size, request.name, result)
                progressHandler(output.toString())
                return finish()
            }
            session.activeCall.set(call)
            if (session.cancelled.get()) call.cancel()
            val started = System.nanoTime()
            var failureMessage: String? = null
            var capturedResponseData: Pair<String, HttpResponseVariableData>? = null
            var responseHandlerData: HttpResponseVariableData? = null
            var responseAssertionResults = emptyList<HttpResponseAssertionResult>()
            var liveResponse: String? = null
            val response = try {
                call.execute().use { result ->
                    val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                    val snapshot = transport.responseSnapshot(result, elapsedMillis)
                    val requestName = request.name
                    val hasResponseHandler = request.responseHandler != null
                    val needsResponseData = hasResponseHandler || request.assertions.isNotEmpty() ||
                        requestName != null && plan.lastReferenceIndex[requestName]?.let { it > index } == true
                    val responseData = if (needsResponseData) {
                        transport.responseVariableData(
                            result,
                            hasResponseHandler || request.assertions.any { it is HttpResponseAssertion.Json } ||
                                requestName?.let { it in plan.bodyReferenceNames } == true
                        )
                    } else {
                        null
                    }
                    if (hasResponseHandler) responseHandlerData = responseData
                    if (responseData != null && request.assertions.isNotEmpty()) {
                        responseAssertionResults = HttpResponseAssertionEvaluator.evaluate(
                            request.assertions,
                            HttpResponseAssertionData(result.code, responseData.headers, responseData.body, responseData.bodyTooLarge)
                        )
                        assertionSummary += responseAssertionResults.map { AssertionSummaryEntry(index, request.name, it) }
                    }
                    recordHistory(requestSnapshot, snapshot, null, responseAssertionResults)
                    if (requestName != null && needsResponseData && plan.lastReferenceIndex[requestName]?.let { it > index } == true) {
                        capturedResponseData = requestName to responseData!!
                    }
                    liveResponse = transport.formatLiveResponse(result, snapshot, session.bodies)
                    snapshot
                }
            } catch (failure: Exception) {
                runStatus?.failed = true
                failureMessage = when {
                    session.cancelled.get() -> "Request cancelled."
                    failure is InterruptedIOException -> "Request timed out (${failure.javaClass.simpleName})."
                    else -> "Request failed: ${failure.javaClass.simpleName}"
                }
                recordHistory(requestSnapshot, null, failureMessage)
                null
            } finally {
                session.activeCall.compareAndSet(call, null)
            }
            capturedResponseData?.let { (name, data) -> responseDataByName[name] = data }
            val responseDetails = liveResponse
                ?: "RESPONSE\n------\n${failureMessage.orEmpty()}"
            if (responseAssertionResults.any { !it.passed }) runStatus?.failed = true
            val responseScriptResult = request.responseHandler?.let { script ->
                if (response == null) {
                    HttpResponseScriptResult(emptyList(), emptyList(), "Response unavailable; handler was not run.")
                } else {
                    runResponseHandler(
                        script,
                        response.statusCode,
                        responseHandlerData,
                        transportRequest,
                        responseScriptGlobalState
                    )
                }
            }
            if (responseScriptResult?.error != null || responseScriptResult?.tests?.any { !it.passed } == true) {
                runStatus?.failed = true
            }
            val result = formatExchange(requestDetails, responseDetails, responseAssertionResults, responseScriptResult)
            appendResult(output, index, requests.size, request.name, result)
            progressHandler(output.toString())
            if (session.cancelled.get()) {
                runStatus?.failed = true
                appendCancellation(output)
                progressHandler(output.toString())
                return finish()
            }
            if (responseDetails.startsWith("RESPONSE\n------\nRequest failed:")) {
                runStatus?.failed = true
                if (index + 1 < requests.size) {
                    output.append("Remaining requests were not run because the response was unavailable.\n")
                    progressHandler(output.toString())
                }
                return finish()
            }
        }
        return finish()
    }

    private fun recordHistory(
        request: HttpHistoryRequest,
        response: HttpHistoryResponse?,
        error: String?,
        assertions: List<HttpResponseAssertionResult> = emptyList()
    ) {
        historyRecorder(
            HttpHistoryRecord(
                recordedAt = Instant.now().toString(),
                request = request,
                response = response,
                error = error,
                assertions = assertions
            )
        )
    }

    private fun formatExchange(
        requestDetails: String,
        responseDetails: String,
        assertions: List<HttpResponseAssertionResult> = emptyList(),
        responseScript: HttpResponseScriptResult? = null
    ): String = buildString {
        append(requestDetails).append("\n\n").append(responseDetails)
        if (assertions.isNotEmpty()) {
            append("\n\nASSERTIONS\n----------\n")
            assertions.forEach { assertion ->
                append(if (assertion.passed) "PASS " else "FAIL ").append(assertion.expression)
                assertion.detail?.let { append(" — ").append(it) }
                append('\n')
            }
        }
        responseScript?.let { script ->
            append("\n\nRESPONSE HANDLER\n----------------\n")
            if (script.logs.isEmpty() && script.tests.isEmpty() && script.error == null) {
                append("Completed with no logs or tests.\n")
            }
            script.logs.forEach { append("LOG: ").append(it).append('\n') }
            if (script.tests.isNotEmpty()) {
                val passed = script.tests.count { it.passed }
                append("TESTS: ").append(passed).append(" passed, ")
                    .append(script.tests.size - passed).append(" failed\n")
                script.tests.forEach { test ->
                    append(if (test.passed) "PASS: " else "FAIL: ").append(test.name)
                    test.message?.let { append(" — ").append(it) }
                    append('\n')
                }
            }
            script.error?.let { append("SCRIPT ERROR: ").append(it).append('\n') }
        }
    }

    private fun runResponseHandler(
        script: String,
        responseStatus: Int,
        responseData: HttpResponseVariableData?,
        request: HttpRequest,
        globalState: HttpResponseScriptGlobalState
    ): HttpResponseScriptResult {
        if (responseData == null) {
            return HttpResponseScriptResult(emptyList(), emptyList(), "Response data is unavailable; handler was not run.")
        }
        if (responseData.bodyTooLarge) {
            return HttpResponseScriptResult(emptyList(), emptyList(), "Response body exceeds the 1 MiB handler limit; script was not run.")
        }
        if (responseData.bodyCaptureFailed) {
            return HttpResponseScriptResult(emptyList(), emptyList(), "Response body could not be read; script was not run.")
        }
        val contentType = responseData.headers.firstOrNull { it.name.equals("Content-Type", true) }?.value
        val parsedContentType = contentType?.toMediaTypeOrNull()
        return responseScriptRuntime.execute(
            script,
            HttpResponseScriptExchange(
                responseStatus = responseStatus,
                responseBody = responseScriptBody(responseData.body, contentType),
                responseHeaders = responseData.headers,
                contentType = HttpResponseScriptContentType(
                    parsedContentType?.let { "${it.type}/${it.subtype}" },
                    parsedContentType?.charset()?.name()
                ),
                request = request
            ),
            globalState
        )
    }

    private fun applyGlobalHeaders(
        request: HttpRequest,
        globalHeaders: Collection<HttpHeader>
    ): HttpRequest {
        if (globalHeaders.isEmpty()) return request
        val explicitNames = request.headers.map { it.name.lowercase(Locale.ROOT) }.toSet()
        val addedHeaders = globalHeaders.filterNot { it.name.lowercase(Locale.ROOT) in explicitNames }
        return request.copy(headers = request.headers + addedHeaders)
    }

    private fun responseScriptBody(body: String?, contentType: String?): Any? {
        if (body == null) return null
        val mediaType = contentType?.substringBefore(';')?.trim()?.lowercase()
        if (mediaType != "application/json" && mediaType != "text/json" && mediaType?.endsWith("+json") != true) {
            return body
        }
        val json = runCatching { JsonParser.parseString(body) }.getOrNull() ?: return body
        return json.toScriptValue()
    }

    private fun JsonElement.toScriptValue(): Any? = when {
        isJsonNull -> null
        isJsonObject -> asJsonObject.entrySet().associate { it.key to it.value.toScriptValue() }
        isJsonArray -> asJsonArray.map { it.toScriptValue() }
        isJsonPrimitive -> asJsonPrimitive.run {
            when {
                isBoolean -> asBoolean
                isNumber -> asString.toLongOrNull() ?: asString.toDoubleOrNull() ?: asString
                else -> asString
            }
        }
        else -> null
    }

    private fun appendResult(output: StringBuilder, index: Int, total: Int, name: String?, result: String): Boolean {
        if (output.length >= MAX_DISPLAY_LENGTH) return false
        val label = buildString {
            append("Request ").append(index + 1).append('/').append(total)
            if (name != null) append(" — ").append(name)
            append('\n')
        }
        val entry = "$label$result\n\n"
        val remaining = MAX_DISPLAY_LENGTH - output.length
        if (entry.length >= remaining) {
            output.append(entry, 0, remaining)
            output.append("\n[Live output limit reached; remaining requests will still run.]\n")
        } else {
            output.append(entry)
        }
        return true
    }

    private fun appendPreparationFailure(
        output: StringBuilder,
        index: Int,
        total: Int,
        request: HttpRequest,
        message: String,
        progressHandler: (String) -> Unit
    ): String {
        val requestDetails = transport.formatRequest(transport.requestSnapshot(request))
        val result = formatExchange(requestDetails, "RESPONSE\n------\nCannot prepare request: $message")
        appendResult(output, index, total, request.name, result)
        progressHandler(output.toString())
        return output.toString()
    }

    private fun appendCancellation(output: StringBuilder) {
        if (output.isNotEmpty()) output.append('\n')
        output.append("Execution cancelled. Remaining requests were not run.")
    }

    private class RunStatus(var failed: Boolean = false)

    private data class AssertionSummaryEntry(
        val index: Int,
        val requestName: String?,
        val result: HttpResponseAssertionResult
    )

    private data class RequestPlan(
        val referencesByIndex: List<List<HttpResponseVariableReference>>,
        val lastReferenceIndex: Map<String, Int>,
        val bodyReferenceNames: Set<String>
    )

    private sealed interface RequestPlanResult {
        data class Success(val plan: RequestPlan) : RequestPlanResult
        data class Failure(val message: String) : RequestPlanResult
    }

    private class Session(val bodies: HttpLiveBodies) {
        val cancelled = AtomicBoolean(false)
        val activeCall = AtomicReference<Call?>()
    }

    private companion object {
        const val MAX_DISPLAY_LENGTH = 4 * 1024 * 1024
    }
}
