package org.aosstudio.test

import com.jetbrains.cidr.lang.CLanguageKind
import com.jetbrains.cidr.lang.toolchains.CidrCompilerSwitches
import com.jetbrains.cidr.lang.toolchains.CidrToolEnvironment
import com.jetbrains.cidr.lang.workspace.OCCompilerSettings
import java.nio.file.Path

object CompilerProbeTest {
  @JvmStatic
  fun main(args: Array<String>) {
    val root = Path.of("workspace").toAbsolutePath()
    val target = listOf("-target", "aarch64-linux-android24", "--sysroot=android sdk/sysroot")
    val unsafe = listOf("-fplugin=plugin.so", "@other.rsp", "-o", "existing.o", "-Xclang", "-load", "-c", "source.mm")
    val settings =
      OCCompilerSettings.Settings(
        CLanguageKind.OBJ_CPP,
        Path.of("clang++"),
        root,
        CidrCompilerSwitches(target + unsafe),
      )
    val command = CidrToolEnvironment().probeCommand(settings, root.toString())
    check(
      command.first() == root.resolve("clang++").toString() && command.containsAll(target + listOf("-x", "objective-c++")),
    ) {
      "Lost target, sysroot or language $command"
    }
    for (argument in unsafe) {
      check(argument !in command) { "Unsafe probe argument $argument" }
    }
  }
}
