package org.aosstudio.test

import com.android.tools.ndk.configuration.isValidNdkConfiguration
import com.jetbrains.cidr.lang.OCFileTypeHelpers
import com.jetbrains.cidr.lang.toolchains.CidrCompilerSwitches
import java.nio.file.Path

// Only use entry points called by the public ASwB plugin.
object NativeContracts {
  private val workspace = Path.of("workspace").toAbsolutePath()
  private val sysroot = workspace.resolve("android sdk/sysroot")

  private fun configuration(expected: Boolean, vararg flags: String) {
    val raw = CidrCompilerSwitches(flags.toList()).getList(CidrCompilerSwitches.Format.RAW)
    check(raw == flags.asList()) { "Changed compiler arguments $raw" }
    val actual =
      isValidNdkConfiguration(
        raw,
        workspace,
        sysroot::equals,
        sysroot.resolve("usr/include")::equals,
        { it == workspace.resolve("host/usr/include") },
      )
    check(actual == expected) { "Android configuration $raw returned $actual" }
  }

  @JvmStatic
  fun main(args: Array<String>?) {
    configuration(false)
    configuration(false, "-D__ANDROID__", "-I", "android sdk/sysroot/usr/include")
    configuration(true, "--target=x86_64-linux-android24")
    configuration(true, "-target", "arm-linux-androideabi21")
    configuration(false, "--target=x86_64-linux-android24", "-target", "x86_64-linux-gnu")
    configuration(true, "--sysroot=android sdk/sysroot")
    configuration(true, "--sysroot", sysroot.toString())
    configuration(false, "--sysroot")
    configuration(false, "--sysroot=host", "--sysroot=android sdk/sysroot")
    configuration(true, "-isystem", "android sdk/sysroot/usr/include")
    configuration(false, "-isystem", "host/usr/include")
    configuration(true, "-isystem", "host/usr/include", "--target=aarch64-linux-android35")
    for (file in listOf("jni.h", "vector.HPP", "detail.inl", "template.h++")) {
      check(OCFileTypeHelpers.isHeaderFile(file)) { file }
    }
    for (file in listOf("jni.cpp", "util.h.c", "h", "Makefile")) {
      check(!OCFileTypeHelpers.isHeaderFile(file)) { file }
    }
  }
}
