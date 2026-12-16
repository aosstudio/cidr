package com.android.tools.ndk.run.editor

import com.android.tools.idea.execution.common.debug.AndroidDebuggerState
import com.android.tools.idea.run.ValidationError
import com.intellij.execution.Executor
import java.io.File
import org.jetbrains.android.facet.AndroidFacet

open class NativeAndroidDebuggerState : AndroidDebuggerState() {
  @JvmField var SYMBOL_DIRS = ""
  @JvmField var WORKING_DIR = ""
  @JvmField var SOURCE_ROOT = ""

  var symbolDirs: List<String>
    get() = SYMBOL_DIRS.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    set(paths) {
      SYMBOL_DIRS = paths.joinToString("\n")
    }

  var workingDir: String
    get() = WORKING_DIR
    set(path) {
      WORKING_DIR = path
    }

  override fun validate(facet: AndroidFacet, executor: Executor?): List<ValidationError> {
    if (WORKING_DIR.isNotBlank() && !File(WORKING_DIR).isDirectory) {
      return listOf(ValidationError.fatal("Choose an existing local LLDB working directory."))
    }
    return super.validate(facet, executor)
  }
}
