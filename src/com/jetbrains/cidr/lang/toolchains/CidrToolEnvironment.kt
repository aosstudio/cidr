package com.jetbrains.cidr.lang.toolchains

import com.jetbrains.cidr.lang.workspace.OCCompilerSettings
import java.io.File
import java.nio.file.Path

class CidrToolEnvironment {
  // Probe only driver defaults. Never pass response files, plugins or arbitrary build flags.
  fun probeCommand(settings: OCCompilerSettings.Settings, workspaceRoot: String): List<String> = buildList {
    add(Path.of(workspaceRoot).resolve(settings.executable).toString())
    val flags = settings.switches.arguments().iterator()
    while (flags.hasNext()) {
      when (val flag = flags.next()) {
        "--target",
        "-target",
        "--sysroot",
        "-isysroot" -> {
          require(flags.hasNext()) { "Missing value for $flag" }
          val value = flags.next()
          require(!value.startsWith('@') && !value.startsWith('-')) { flag }
          add(flag)
          add(value)
        }
        "-nostdinc",
        "-nostdinc++",
        "-nostdlibinc",
        "-nobuiltininc",
        "-m32",
        "-m64" -> add(flag)
        else ->
          if (flag.startsWith("--target=") || flag.startsWith("--sysroot=") || flag.startsWith("-stdlib=") || flag.startsWith("-std="))
            add(flag)
      }
    }
    addAll(listOf("-E", "-v", "-x", settings.language.clangName, if (File.separatorChar == '/') "/dev/null" else "NUL"))
  }
}
