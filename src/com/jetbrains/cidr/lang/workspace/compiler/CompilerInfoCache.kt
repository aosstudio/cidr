package com.jetbrains.cidr.lang.workspace.compiler

import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.openapi.Disposable
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.util.containers.MultiMap
import com.jetbrains.cidr.lang.toolchains.CidrToolEnvironment
import com.jetbrains.cidr.lang.workspace.OCCompilerSettings
import com.jetbrains.cidr.lang.workspace.OCResolveConfiguration
import java.nio.file.Path

class CompilerInfoCache {
  class Message(val text: String) {
    enum class Type {
      ERROR,
      WARNING,
    }

    val type
      get() = Type.ERROR
  }

  fun <K> createSession(indicator: ProgressIndicator) = Session<K>(indicator)

  private data class Probe(val directory: Path, val command: List<String>) {
    fun run(indicator: ProgressIndicator): List<Path> {
      val line = GeneralCommandLine(command).withWorkDirectory(directory.toFile())
      line.environment["LC_ALL"] = "C"
      val output = CapturingProcessHandler(line).runProcessWithProgressIndicator(indicator, 10000, true)
      indicator.checkCanceled()
      ProgressManager.checkCanceled()
      if (output.isTimeout) throw ExecutionException("Timed out probing ${command.first()}")
      if (output.exitCode != 0) throw ExecutionException(output.stderr)
      val paths = mutableListOf<Path>()
      var reading = false
      for (text in output.stderrLines) {
        if (text == "End of search list.") break
        if (reading) paths.add(directory.resolve(text.trim()).normalize())
        if (text == "#include <...> search starts here:") reading = true
      }
      if (!reading && "-nostdinc" !in command) {
        throw ExecutionException("Missing Clang include paths from ${command.first()}")
      }
      return paths
    }
  }

  class Session<K>(private val indicator: ProgressIndicator) : Disposable {
    private class Job<K>(
      val key: K,
      val model: OCResolveConfiguration.Builder,
      val environment: CidrToolEnvironment,
      val root: String,
    )

    private val jobs = ArrayList<Job<K>>()

    fun setExpectedJobsCount(count: Int) = jobs.ensureCapacity(count)

    fun schedule(key: K, model: OCResolveConfiguration.ModifiableModel, environment: CidrToolEnvironment, root: String) {
      jobs.add(Job(key, model as OCResolveConfiguration.Builder, environment, root))
    }

    fun waitForAll(messages: MultiMap<K, Message>) {
      val cache = mutableMapOf<Probe, List<Path>>()
      for (job in jobs) {
        indicator.checkCanceled()
        if (!job.model.trusted()) {
          messages.putValue(job.key, Message("Cannot probe compilers in an untrusted project"))
          continue
        }
        val includes = mutableMapOf<OCCompilerSettings.Settings, List<Path>>()
        for (settings in job.model.settings()) {
          ProgressManager.checkCanceled()
          try {
            val probe = Probe(settings.directory, job.environment.probeCommand(settings, job.root))
            includes[settings] = cache.getOrPut(probe) { probe.run(indicator) }
          } catch (ex: Exception) {
            if (ex !is ExecutionException && ex !is IllegalArgumentException) throw ex
            messages.putValue(job.key, Message("${settings.executable}: ${ex.message}"))
          }
        }
        job.model.setIncludes(includes)
      }
      dispose()
    }

    override fun dispose() = jobs.clear()
  }
}
