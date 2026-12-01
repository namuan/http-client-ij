package dev.httpclientij.cli

import dev.httpclientij.engine.HttpRequestRunner
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

object HttpClientCli {
    @JvmStatic
    fun main(args: Array<String>) {
        exitProcess(run(args, System.out, System.err))
    }

    fun run(args: Array<String>, output: PrintStream, error: PrintStream): Int {
        when (val parsed = parseArguments(args.toList())) {
            is CliArgumentsResult.Help -> {
                output.println(USAGE)
                return 0
            }
            is CliArgumentsResult.Failure -> {
                error.println(parsed.message)
                error.println(USAGE)
                return 2
            }
            is CliArgumentsResult.Success -> return execute(parsed.arguments, output, error)
        }
    }

    private fun execute(arguments: CliArguments, output: PrintStream, error: PrintStream): Int {
        val file = arguments.file.toAbsolutePath().normalize()
        if (!Files.isRegularFile(file)) {
            error.println("HTTP file not found: $file")
            return 2
        }
        val source = runCatching { Files.readString(file) }.getOrElse { failure ->
            error.println("Cannot read HTTP file: ${failure.message ?: failure.javaClass.simpleName}")
            return 2
        }
        val workingDirectory = Path.of("").toAbsolutePath().normalize()
        val projectRoot = arguments.projectRoot?.toAbsolutePath()?.normalize()
            ?: workingDirectory.takeIf(file::startsWith)
            ?: file.parent
        val runner = HttpRequestRunner()
        return try {
            val result = runner.executeAllDetailed(
                source,
                file.toString(),
                projectRoot.toString(),
                arguments.environment
            ) {}
            output.println(result.output)
            if (result.successful) 0 else 1
        } catch (failure: Exception) {
            error.println("HTTP run failed: ${failure.message ?: failure.javaClass.simpleName}")
            1
        } finally {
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
        return file?.let { CliArgumentsResult.Success(CliArguments(it, environment, projectRoot)) }
            ?: CliArgumentsResult.Failure("An HTTP file path is required.")
    }

    private data class CliArguments(val file: Path, val environment: String?, val projectRoot: Path?)

    private sealed interface CliArgumentsResult {
        data object Help : CliArgumentsResult
        data class Failure(val message: String) : CliArgumentsResult
        data class Success(val arguments: CliArguments) : CliArgumentsResult
    }

    private const val USAGE = "Usage: cli <file.http> [--env <name>] [--project-root <directory>]"
}
