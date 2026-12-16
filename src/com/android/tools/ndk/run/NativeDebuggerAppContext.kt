package com.android.tools.ndk.run

import com.android.sdklib.devices.Abi
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import java.io.File

interface NativeDebuggerAppContext {
  val project: Project
  val applicationId: String

  fun getSymDirs(abis: List<Abi>): Collection<SymbolDir>

  val sourceMap: Map<String, String>

  fun getExplicitModuleSymbolMap(abi: Abi): Map<File, File>

  val modulesToVerify: Collection<Module>
}
