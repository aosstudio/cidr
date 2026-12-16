package com.android.tools.ndk.configuration

import java.nio.file.Path

fun isValidNdkConfiguration(
  flags: List<String>,
  root: Path,
  validRoot: (Path) -> Boolean,
  validInclude: (Path) -> Boolean,
  foreignInclude: (Path) -> Boolean,
): Boolean {
  var target = ""
  var hasRoot = false
  var rootsValid = true
  var androidHeaders = false
  val args = flags.iterator()
  while (args.hasNext()) {
    val arg = args.next()
    when {
      arg == "--target" || arg == "-target" -> if (args.hasNext()) target = args.next()
      arg.startsWith("--target=") || arg.startsWith("-target=") -> target = arg.substringAfter('=')
      arg.startsWith("--sysroot=") || arg == "--sysroot" -> {
        if (arg == "--sysroot" && !args.hasNext()) return false
        val path = root.resolve(if (arg == "--sysroot") args.next() else arg.substringAfter('=')).normalize()
        hasRoot = true
        rootsValid = validRoot(path) && rootsValid
      }
      arg == "-isystem" && args.hasNext() -> {
        val path = root.resolve(args.next()).normalize()
        if (!foreignInclude(path) && validInclude(path)) androidHeaders = true
      }
    }
  }
  return "android" in target || if (hasRoot) rootsValid else androidHeaders
}
