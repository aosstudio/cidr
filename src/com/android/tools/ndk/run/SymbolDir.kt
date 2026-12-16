package com.android.tools.ndk.run

import java.io.File

interface SymbolDir {
  val dir: File

  @JvmRecord data class WithoutSubdirectories(override val dir: File) : SymbolDir
}
