package dev.httpclientij.engine

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import dev.httpclientij.core.HttpRequest
import java.nio.file.Path

@Service(Service.Level.PROJECT)
class HttpExecutionService(private val project: Project) : Disposable {
    private val logger = Logger.getInstance(HttpExecutionService::class.java)
    private val historyStore = project.basePath?.let { HttpRequestHistoryStore(Path.of(it)) }
    private val runner = HttpRequestRunner(
        transport = HttpTransport(
            ideProxySelector = IdeProxySelector(),
            ideProxyAuthenticator = ideProxyAuthenticator()
        ),
        historyRecorder = ::saveHistory,
        saveLiveBodyFiles = true
    )
    private val environmentLoader = HttpEnvironmentLoader()

    fun availableEnvironments(requestFilePath: String?, projectRoot: String?, resultHandler: (EnvironmentLookupResult) -> Unit) {
        ApplicationManager.getApplication().executeOnPooledThread {
            val result = environmentLoader.availableEnvironments(requestFilePath, projectRoot)
            publish({ resultHandler(result) })
        }
    }

    fun execute(
        source: String,
        offset: Int,
        requestFilePath: String?,
        projectRoot: String?,
        environmentName: String?,
        resultHandler: (String) -> Unit
    ) {
        ApplicationManager.getApplication().executeOnPooledThread {
            val result = runner.executeAt(source, offset, requestFilePath, projectRoot, environmentName) { publish({ resultHandler(it) }) }
            publish({ resultHandler(result) })
        }
    }

    fun executeAll(
        source: String,
        requestFilePath: String?,
        projectRoot: String?,
        environmentName: String?,
        resultHandler: (String) -> Unit
    ) {
        ApplicationManager.getApplication().executeOnPooledThread {
            val result = runner.executeAll(source, requestFilePath, projectRoot, environmentName) { publish({ resultHandler(it) }) }
            publish({ resultHandler(result) })
        }
    }

    fun replayHistoryRequest(request: HttpRequest, resultHandler: (String) -> Unit) {
        ApplicationManager.getApplication().executeOnPooledThread {
            val result = runner.execute(listOf(request)) { text -> publish({ resultHandler(text) }) }
            publish({ resultHandler(result) })
        }
    }

    fun loadHistory(resultHandler: (List<HttpHistoryEntry>) -> Unit) {
        ApplicationManager.getApplication().executeOnPooledThread {
            val entries = runCatching { historyStore?.load().orEmpty() }
                .onFailure { logger.warn("Unable to read HTTP request history.", it) }
                .getOrDefault(emptyList())
            publish({ resultHandler(entries) })
        }
    }

    internal fun savedBodyDirectory(): Path? = runner.savedBodyDirectory()

    fun cancel() {
        runner.cancel()
    }

    override fun dispose() {
        runner.dispose()
    }

    private fun saveHistory(record: HttpHistoryRecord) {
        val store = historyStore ?: return
        runCatching { store.save(record) }
            .onFailure { logger.warn("Unable to save HTTP request history.", it) }
    }

    private fun publish(action: () -> Unit) {
        ApplicationManager.getApplication().invokeLater({
            if (!project.isDisposed) action()
        }, ModalityState.any())
    }
}
