package com.android.tools.ndk

import java.nio.file.Files
import java.nio.file.Path

object AndroidSysroot {
  @JvmStatic fun isValidAndroidSysroot(path: Path) = isValidAndroidSysrootUsrInclude(path.resolve("usr/include"))

  @JvmStatic
  fun isValidAndroidSysrootUsrInclude(path: Path) =
    Files.isRegularFile(path.resolve("android/api-level.h")) && Files.isRegularFile(path.resolve("jni.h"))

  @JvmStatic fun isPotentialNonAndroidSysrootUsrInclude(path: Path) = path.endsWith("usr/include") && !isValidAndroidSysrootUsrInclude(path)
}
