package dev.httpclientij.engine

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project

@Service(Service.Level.PROJECT)
class HttpExecutionService(private val project: Project) : Disposable {
    private val runner = HttpRequestRunner(
        transport = HttpTransport(
            ideProxySelector = IdeProxySelector(),
            ideProxyAuthenticator = ideProxyAuthenticator()
        )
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

    fun cancel() {
        runner.cancel()
    }

    override fun dispose() {
        runner.dispose()
    }

    private fun publish(action: () -> Unit) {
        ApplicationManager.getApplication().invokeLater({
            if (!project.isDisposed) action()
        }, ModalityState.any())
    }
}
