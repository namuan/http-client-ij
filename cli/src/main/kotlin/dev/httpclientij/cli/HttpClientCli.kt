package dev.httpclientij.cli

import com.google.gson.Gson
import dev.httpclientij.engine.HttpRequestRunner
import dev.httpclientij.engine.HttpTransport
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

object HttpClientCli {
    @JvmStatic
    fun main(args: Array<String>) {
        exitProcess(run(args, System.out, System.err))
    }

    fun run(args: Array<String>, output: PrintStream, error: PrintStream): Int {
        val outputFormat = requestedOutputFormat(args.toList())
        when (val parsed = parseArguments(args.toList())) {
            is CliArgumentsResult.Help -> {
                emitResult(outputFormat, USAGE, true, 0, output, error)
                return 0
            }
            is CliArgumentsResult.Failure -> {
                emitResult(outputFormat, parsed.message, false, 2, output, error, usageOnError = true)
                return 2
            }
            is CliArgumentsResult.Success -> return execute(parsed.arguments, output, error)
        }
    }

    private fun execute(arguments: CliArguments, output: PrintStream, error: PrintStream): Int {
        val file = arguments.file.toAbsolutePath().normalize()
        if (!Files.isRegularFile(file)) {
            emitResult(arguments.outputFormat, "HTTP file not found: $file", false, 2, output, error)
            return 2
        }
        val source = runCatching { Files.readString(file) }.getOrElse { failure ->
            emitResult(
                arguments.outputFormat,
                "Cannot read HTTP file: ${failure.message ?: failure.javaClass.simpleName}",
                false,
                2,
                output,
                error
            )
            return 2
        }
        val workingDirectory = Path.of("").toAbsolutePath().normalize()
        val projectRoot = arguments.projectRoot?.toAbsolutePath()?.normalize()
            ?: workingDirectory.takeIf(file::startsWith)
            ?: file.parent
        val runner = HttpRequestRunner(
            transport = HttpTransport(
                connectTimeoutSeconds = arguments.connectTimeoutSeconds,
                readTimeoutSeconds = arguments.readTimeoutSeconds,
                callTimeoutSeconds = arguments.callTimeoutSeconds
            )
        )
        val shutdownHandler = CliShutdownHandler(runner)
        return try {
            val result = runner.executeAllDetailed(
                source,
                file.toString(),
                projectRoot.toString(),
                arguments.environment
            ) {}
            val exitCode = if (result.successful) 0 else 1
            emitResult(arguments.outputFormat, result.output, result.successful, exitCode, output, error)
            exitCode
        } catch (failure: Exception) {
            val message = "HTTP run failed: ${failure.message ?: failure.javaClass.simpleName}"
            emitResult(arguments.outputFormat, message, false, 1, output, error)
            1
        } finally {
            shutdownHandler.close()
            runner.dispose()
        }
    }

    private fun parseArguments(arguments: List<String>): CliArgumentsResult {
        if (arguments.isEmpty() || arguments == listOf("--help") || arguments == listOf("-h")) {
            return CliArgumentsResult.Help
        }
        var file: Path? = null
        var environment: String? = null
        var projectRoot: Path? = null
        var outputFormat = CliOutputFormat.TEXT
        var formatWasSpecified = false
        var connectTimeoutSeconds = HttpTransport.DEFAULT_CONNECT_TIMEOUT_SECONDS
        var readTimeoutSeconds = HttpTransport.DEFAULT_READ_TIMEOUT_SECONDS
        var callTimeoutSeconds = HttpTransport.DEFAULT_CALL_TIMEOUT_SECONDS
        val seenTimeoutOptions = mutableSetOf<String>()
        var index = 0
        while (index < arguments.size) {
            when (val argument = arguments[index]) {
                "--env" -> {
                    val value = arguments.getOrNull(index + 1)
                        ?: return CliArgumentsResult.Failure("Missing value for --env.")
                    if (value.startsWith('-')) return CliArgumentsResult.Failure("Missing value for --env.")
                    if (environment != null) return CliArgumentsResult.Failure("--env may only be specified once.")
                    environment = value
                    index += 2
                }
                "--connect-timeout-seconds", "--read-timeout-seconds", "--call-timeout-seconds" -> {
                    if (!seenTimeoutOptions.add(argument)) {
                        return CliArgumentsResult.Failure("$argument may only be specified once.")
                    }
                    val seconds = parseTimeout(arguments, index)
                        ?: return CliArgumentsResult.Failure("$argument must be an integer from 1 to 3600.")
                    when (argument) {
                        "--connect-timeout-seconds" -> connectTimeoutSeconds = seconds
                        "--read-timeout-seconds" -> readTimeoutSeconds = seconds
                        else -> callTimeoutSeconds = seconds
                    }
                    index += 2
                }
                "--format" -> {
                    if (formatWasSpecified) return CliArgumentsResult.Failure("--format may only be specified once.")
                    formatWasSpecified = true
                    outputFormat = when (arguments.getOrNull(index + 1)) {
                        "text" -> CliOutputFormat.TEXT
                        "json" -> CliOutputFormat.JSON
                        else -> return CliArgumentsResult.Failure("--format must be 'text' or 'json'.")
                    }
                    index += 2
                }
                "--project-root" -> {
                    val value = arguments.getOrNull(index + 1)
                        ?: return CliArgumentsResult.Failure("Missing value for --project-root.")
                    if (value.startsWith('-')) return CliArgumentsResult.Failure("Missing value for --project-root.")
                    if (projectRoot != null) return CliArgumentsResult.Failure("--project-root may only be specified once.")
                    projectRoot = runCatching { Path.of(value) }
                        .getOrElse { return CliArgumentsResult.Failure("Invalid path for --project-root.") }
                    index += 2
                }
                "-h", "--help" -> return CliArgumentsResult.Help
                else -> {
                    if (argument.startsWith('-')) return CliArgumentsResult.Failure("Unknown option: $argument")
                    if (file != null) return CliArgumentsResult.Failure("Only one HTTP file may be run at a time.")
                    file = runCatching { Path.of(argument) }
                        .getOrElse { return CliArgumentsResult.Failure("Invalid HTTP file path.") }
                    index++
                }
            }
        }
        return file?.let {
            CliArgumentsResult.Success(
                CliArguments(
                    it,
                    environment,
                    projectRoot,
                    outputFormat,
                    connectTimeoutSeconds,
                    readTimeoutSeconds,
                    callTimeoutSeconds
                )
            )
        }
            ?: CliArgumentsResult.Failure("An HTTP file path is required.")
    }

    private fun parseTimeout(arguments: List<String>, index: Int): Long? =
        arguments.getOrNull(index + 1)?.takeIf { !it.startsWith('-') }?.toLongOrNull()?.takeIf { it in 1..3600 }

    private data class CliArguments(
        val file: Path,
        val environment: String?,
        val projectRoot: Path?,
        val outputFormat: CliOutputFormat,
        val connectTimeoutSeconds: Long,
        val readTimeoutSeconds: Long,
        val callTimeoutSeconds: Long
    )

    private fun requestedOutputFormat(arguments: List<String>): CliOutputFormat =
        if (arguments.windowed(2).any { it[0] == "--format" && it[1] == "json" }) CliOutputFormat.JSON
        else CliOutputFormat.TEXT

    private fun emitResult(
        format: CliOutputFormat,
        outputText: String,
        successful: Boolean,
        exitCode: Int,
        output: PrintStream,
        error: PrintStream,
        usageOnError: Boolean = false
    ) {
        if (format == CliOutputFormat.JSON) {
            output.println(Gson().toJson(CliOutput(successful, exitCode, outputText)))
        } else if (exitCode == 2) {
            error.println(outputText)
            if (usageOnError) error.println(USAGE)
        } else {
            output.println(outputText)
        }
    }

    private data class CliOutput(val successful: Boolean, val exitCode: Int, val output: String)

    private class CliShutdownHandler(runner: HttpRequestRunner) : AutoCloseable {
        private val executionFinished = CountDownLatch(1)
        private val hook = Thread({
            runner.cancel()
            runCatching { executionFinished.await(SHUTDOWN_GRACE_SECONDS, TimeUnit.SECONDS) }
        }, "http-client-cli-shutdown")

        init {
            Runtime.getRuntime().addShutdownHook(hook)
        }

        override fun close() {
            executionFinished.countDown()
            runCatching { Runtime.getRuntime().removeShutdownHook(hook) }
        }
    }

    private enum class CliOutputFormat {
        TEXT,
        JSON
    }

    private sealed interface CliArgumentsResult {
        data object Help : CliArgumentsResult
        data class Failure(val message: String) : CliArgumentsResult
        data class Success(val arguments: CliArguments) : CliArgumentsResult
    }

    private const val SHUTDOWN_GRACE_SECONDS = 10L
    private const val USAGE = "Usage: cli <file.http> [--env <name>] [--project-root <directory>] [--format <text|json>] [--connect-timeout-seconds <1..3600>] [--read-timeout-seconds <1..3600>] [--call-timeout-seconds <1..3600>]"
}
