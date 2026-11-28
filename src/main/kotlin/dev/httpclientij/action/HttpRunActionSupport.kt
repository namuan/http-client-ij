package dev.httpclientij.action

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.awt.RelativePoint
import dev.httpclientij.engine.EnvironmentLookupResult
import dev.httpclientij.engine.HttpExecutionService
import dev.httpclientij.ui.HttpResponseViewService
import java.awt.event.MouseEvent

internal object HttpRunActionSupport {
    fun requestFilePath(event: AnActionEvent): String? {
        val editor = event.getData(CommonDataKeys.EDITOR)
        val editorPath = editor?.let { FileDocumentManager.getInstance().getFile(it.document)?.path }
        return editorPath ?: event.getData(CommonDataKeys.VIRTUAL_FILE)?.path
    }

    fun run(project: Project, source: String, offset: Int, requestFilePath: String?, runAll: Boolean) {
        val service = project.getService(HttpExecutionService::class.java)
        val responseView = project.getService(HttpResponseViewService::class.java)
        val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID)
        val projectRoot = project.basePath
        responseView.showResult("Loading HTTP environments…")
        toolWindow?.show {}
        service.availableEnvironments(requestFilePath, projectRoot) { result ->
            when (result) {
                is EnvironmentLookupResult.Failure -> responseView.showResult(result.message)
                is EnvironmentLookupResult.Success -> {
                    val choice = selectRememberedEnvironment(project, requestFilePath, result.names)
                        ?: return@availableEnvironments
                    val environmentName = choice.name
                    val callback: (String) -> Unit = { text ->
                        responseView.showResult(text)
                        toolWindow?.show {}
                    }
                    if (runAll) {
                        service.executeAll(source, requestFilePath, projectRoot, environmentName, callback)
                    } else {
                        service.execute(source, offset, requestFilePath, projectRoot, environmentName, callback)
                    }
                }
            }
        }
    }

    fun showGutterRunOptions(
        project: Project,
        source: String,
        offset: Int,
        requestFilePath: String?,
        event: MouseEvent
    ) {
        val options = listOf("Run Request", "Run Request in a different environment")
        val popup = JBPopupFactory.getInstance()
            .createPopupChooserBuilder(options)
            .setTitle("Run HTTP Request")
            .setItemChosenCallback { selected ->
                when (selected) {
                    options[0] -> run(project, source, offset, requestFilePath, false)
                    options[1] -> runInDifferentEnvironment(project, source, offset, requestFilePath)
                    else -> Unit
                }
            }
            .createPopup()
        popup.show(RelativePoint(event))
    }

    private fun runInDifferentEnvironment(project: Project, source: String, offset: Int, requestFilePath: String?) {
        val service = project.getService(HttpExecutionService::class.java)
        val responseView = project.getService(HttpResponseViewService::class.java)
        val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID)
        service.availableEnvironments(requestFilePath, project.basePath) { result ->
            when (result) {
                is EnvironmentLookupResult.Failure -> {
                    responseView.showResult(result.message)
                    toolWindow?.show {}
                }
                is EnvironmentLookupResult.Success -> {
                    if (result.names.isEmpty()) {
                        responseView.showResult("No HTTP environments were found.")
                        toolWindow?.show {}
                        return@availableEnvironments
                    }
                    val currentName = rememberedEnvironment(project, requestFilePath, result.names)?.name
                    val options = if (currentName == null) {
                        result.names
                    } else {
                        result.names.filterNot { it == currentName } + currentName
                    }
                    val selection = Messages.showChooseDialog(
                        project,
                        "Select an environment for this request only",
                        "Run HTTP Request in a Different Environment",
                        Messages.getQuestionIcon(),
                        options.toTypedArray(),
                        options.first()
                    )
                    if (selection < 0) return@availableEnvironments
                    runWithEnvironment(project, source, offset, requestFilePath, options[selection])
                }
            }
        }
    }

    private fun runWithEnvironment(
        project: Project,
        source: String,
        offset: Int,
        requestFilePath: String?,
        environmentName: String?
    ) {
        val service = project.getService(HttpExecutionService::class.java)
        val responseView = project.getService(HttpResponseViewService::class.java)
        val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID)
        responseView.showResult("Running HTTP request…")
        toolWindow?.show {}
        service.execute(source, offset, requestFilePath, project.basePath, environmentName) { text ->
            responseView.showResult(text)
            toolWindow?.show {}
        }
    }

    internal fun selectedEnvironmentName(project: Project, requestFilePath: String?): String? {
        val properties = PropertiesComponent.getInstance(project)
        val key = selectionKey(requestFilePath)
        if (properties.getValue(noneKey(key)) == "true") return null
        return properties.getValue(key)
    }

    fun selectEnvironment(project: Project, requestFilePath: String?) {
        val service = project.getService(HttpExecutionService::class.java)
        val responseView = project.getService(HttpResponseViewService::class.java)
        val projectRoot = project.basePath
        service.availableEnvironments(requestFilePath, projectRoot) { result ->
            when (result) {
                is EnvironmentLookupResult.Failure -> responseView.showResult(result.message)
                is EnvironmentLookupResult.Success -> {
                    if (result.names.isEmpty()) {
                        clearRememberedEnvironment(project, requestFilePath)
                        responseView.showResult("No HTTP environments were found.")
                        return@availableEnvironments
                    }
                    val choice = chooseEnvironment(project, result.names, "Select HTTP Environment")
                        ?: return@availableEnvironments
                    rememberEnvironment(project, requestFilePath, choice.name)
                    responseView.showResult(
                        choice.name?.let { "HTTP environment '$it' selected for this file." }
                            ?: "No HTTP environment selected for this file."
                    )
                }
            }
        }
    }

    private fun selectRememberedEnvironment(
        project: Project,
        requestFilePath: String?,
        names: List<String>
    ): EnvironmentChoice? {
        if (names.isEmpty()) {
            clearRememberedEnvironment(project, requestFilePath)
            return EnvironmentChoice(null)
        }
        val remembered = rememberedEnvironment(project, requestFilePath, names)
        if (remembered != null) return remembered
        val choice = chooseEnvironment(project, names, "Run HTTP Request") ?: return null
        rememberEnvironment(project, requestFilePath, choice.name)
        return choice
    }

    private fun rememberedEnvironment(
        project: Project,
        requestFilePath: String?,
        names: List<String>
    ): EnvironmentChoice? {
        val properties = PropertiesComponent.getInstance(project)
        val key = selectionKey(requestFilePath)
        if (properties.getValue(noneKey(key)) == "true") return EnvironmentChoice(null)
        val name = properties.getValue(key) ?: return null
        if (name in names) return EnvironmentChoice(name)
        clearRememberedEnvironment(project, requestFilePath)
        return null
    }

    private fun rememberEnvironment(project: Project, requestFilePath: String?, name: String?) {
        val properties = PropertiesComponent.getInstance(project)
        val key = selectionKey(requestFilePath)
        if (name == null) {
            properties.unsetValue(key)
            properties.setValue(noneKey(key), "true")
        } else {
            properties.setValue(key, name)
            properties.unsetValue(noneKey(key))
        }
    }

    private fun clearRememberedEnvironment(project: Project, requestFilePath: String?) {
        val properties = PropertiesComponent.getInstance(project)
        val key = selectionKey(requestFilePath)
        properties.unsetValue(key)
        properties.unsetValue(noneKey(key))
    }

    private fun chooseEnvironment(project: Project, names: List<String>, title: String): EnvironmentChoice? {
        val options = arrayOf(NO_ENVIRONMENT) + names
        val selection = Messages.showChooseDialog(
            project,
            "Select an HTTP environment",
            title,
            Messages.getQuestionIcon(),
            options,
            options.first()
        )
        if (selection < 0) return null
        return EnvironmentChoice(if (selection == 0) null else names[selection - 1])
    }

    private fun selectionKey(requestFilePath: String?) = "$ENVIRONMENT_PROPERTY_PREFIX${requestFilePath ?: "scratch"}"

    private fun noneKey(selectionKey: String) = "$selectionKey.none"

    private data class EnvironmentChoice(val name: String?)

    private const val NO_ENVIRONMENT = "No Environment"
    private const val ENVIRONMENT_PROPERTY_PREFIX = "dev.httpclientij.environment."
    private const val TOOL_WINDOW_ID = "HTTP Client"
}
