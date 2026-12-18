package com.android.tools.ndk

import com.android.tools.idea.gradle.model.ndk.v2.IdeNativeAbi
import com.android.tools.idea.ndk.NativeHeaderDir
import com.android.tools.idea.ndk.NativeLanguageKind
import com.android.utils.cxx.streamCompileCommands
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.Logger
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.concurrent.CancellationException

@JvmRecord
data class Compilation(val commands: List<Command>, val files: Set<Path>, val headers: Set<NativeHeaderDir>) {
  private data class HeaderContext(
    val directory: Path,
    val compiler: Path,
    val flags: List<String>,
    val language: NativeLanguageKind,
  )

  @JvmRecord
  data class Command(val directory: Path, val file: Path, val compiler: Path, val flags: List<String>) {
    // Target options can override the build type's default optimization level.
    fun optimizationFlag(): String? = flags.lastOrNull { optimization.matches(it) }?.takeUnless { it == "-O0" }

    companion object {
      private val optimization = Regex("-O([0-9]+|fast|g|s|z)?")
    }

    fun language(): NativeLanguageKind {
      val index = flags.lastIndexOf("-x")
      val cpp = if (index >= 0 && index < flags.lastIndex) "++" in flags[index + 1] else !file.toString().endsWith(".c")
      return if (cpp) NativeLanguageKind.CPP else NativeLanguageKind.C
    }

    fun collectHeaders(dirs: MutableSet<NativeHeaderDir>) {
      var sysroot: Path? = null
      var triple: String? = null
      val args = flags.iterator()
      while (args.hasNext()) {
        val arg = args.next()
        when {
          arg.startsWith("--sysroot=") -> sysroot = directory.resolve(arg.substringAfter('='))
          arg == "--sysroot" && args.hasNext() -> sysroot = directory.resolve(args.next())
          arg.startsWith("--target=") -> triple = arg.substringAfter('=')
          (arg == "--target" || arg == "-target") && args.hasNext() -> triple = args.next()
          else -> {
            val option = INCLUDE_OPTIONS.firstOrNull { arg.startsWith(it) } ?: continue
            val path = if (arg == option && args.hasNext()) args.next() else arg.removePrefix(option)
            if (path.isNotEmpty()) {
              dirs.add(
                NativeHeaderDir(
                  directory.resolve(path).normalize().toFile(),
                  false,
                  option == "-I" || option == "-iquote",
                ),
              )
            }
          }
        }
      }

      // Derive NDK defaults from the layout without executing a driver named by a project.
      val toolchain = compiler.parent?.parent ?: return
      val include = (sysroot ?: toolchain.resolve("sysroot")).resolve("usr/include")
      if ("-nostdinc" !in flags && "-nostdlibinc" !in flags) {
        if (language() == NativeLanguageKind.CPP && "-nostdinc++" !in flags) {
          builtin(dirs, include.resolve("c++/v1"))
        }
        when (val arch = triple?.substringBefore('-')) {
          null -> Unit
          "aarch64",
          "i686",
          "x86_64",
          "riscv64" -> builtin(dirs, include.resolve("$arch-linux-android"))
          else -> if (arch == "arm" || arch.startsWith("armv")) builtin(dirs, include.resolve("arm-linux-androideabi"))
        }
        builtin(dirs, include)
      }
      if ("-nostdinc" !in flags && "-nobuiltininc" !in flags) {
        toolchain.resolve("lib/clang").toFile().listFiles(File::isDirectory)?.forEach {
          builtin(dirs, it.toPath().resolve("include"))
        }
      }
    }

    private fun builtin(dirs: MutableSet<NativeHeaderDir>, path: Path) {
      if (Files.isDirectory(path)) dirs.add(NativeHeaderDir(path.normalize().toFile(), true, false))
    }
  }

  companion object {
    private val LOG = Logger.getInstance(Compilation::class.java)
    private val INCLUDE_OPTIONS = listOf("-I", "-isystem", "-iquote", "-idirafter")

    fun load(abi: IdeNativeAbi): Compilation? {
      val database = abi.sourceFlagsFile
      val commands = mutableListOf<Command>()
      val files = linkedSetOf<Path>()
      val headers = linkedSetOf<NativeHeaderDir>()
      val seen = mutableSetOf<HeaderContext>()
      try {
        // AGP supplies the binary index for both CMake and ndk-build.
        streamCompileCommands(database) {
          val directory = workingDirectory.toPath()
          val source = directory.resolve(sourceFile.toPath()).normalize()
          val driver = directory.resolve(compiler.toPath()).normalize()
          val command = Command(directory, source, driver, java.util.List.copyOf(flags))
          commands.add(command)
          files.add(source)
          if (seen.add(HeaderContext(directory, driver, command.flags, command.language()))) {
            command.collectHeaders(headers)
          }
        }
      } catch (ex: Exception) {
        if (ex is CancellationException || ex is ControlFlowException) throw ex
        LOG.warn("Cannot read $database", ex)
        return null
      }
      addIndex(files, abi.additionalProjectFilesIndexFile)
      addIndex(files, abi.buildFileIndexFile)
      return Compilation(Collections.unmodifiableList(commands), Collections.unmodifiableSet(files), Collections.unmodifiableSet(headers))
    }

    private fun addIndex(files: MutableSet<Path>, index: File?) {
      if (index == null || !index.isFile) return
      try {
        val path = index.toPath()
        for (line in Files.readAllLines(path)) {
          if (line.isNotBlank()) files.add(path.parent.resolve(line).normalize())
        }
      } catch (ex: Exception) {
        if (ex !is IOException && ex !is IllegalArgumentException) throw ex
        LOG.warn("Cannot read $index", ex)
      }
    }
  }
}
