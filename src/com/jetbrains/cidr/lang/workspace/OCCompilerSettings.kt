package com.jetbrains.cidr.lang.workspace

import com.jetbrains.cidr.lang.CLanguageKind
import com.jetbrains.cidr.lang.toolchains.CidrCompilerSwitches
import com.jetbrains.cidr.lang.workspace.compiler.OCCompilerKind
import java.io.File
import java.nio.file.Path

interface OCCompilerSettings {
  val compilerExecutable: File
  val compilerSwitches: CidrCompilerSwitches

  interface ModifiableModel {
    fun setCompiler(kind: OCCompilerKind, compiler: File, workingDir: File)

    fun setCompilerSwitches(switches: CidrCompilerSwitches)
  }

  @JvmRecord
  data class Settings(
    val language: CLanguageKind,
    val executable: Path,
    val directory: Path,
    val switches: CidrCompilerSwitches,
  ) : OCCompilerSettings {
    override val compilerExecutable: File
      get() = executable.toFile()

    override val compilerSwitches: CidrCompilerSwitches
      get() = switches
  }

  class Builder(val language: CLanguageKind) : ModifiableModel {
    private var executable: Path? = null
    private var directory: Path? = null
    private var switches: CidrCompilerSwitches? = null

    override fun setCompiler(kind: OCCompilerKind, compiler: File, workingDir: File) {
      executable = compiler.toPath()
      directory = workingDir.toPath()
    }

    override fun setCompilerSwitches(switches: CidrCompilerSwitches) {
      this.switches = switches
    }

    fun freeze(defaults: Settings?) =
      Settings(
        language,
        checkNotNull(executable ?: defaults?.executable) { "Missing compiler" },
        checkNotNull(directory ?: defaults?.directory) { "Missing working directory" },
        checkNotNull(switches ?: defaults?.switches) { "Missing compiler switches" },
      )
  }
}
