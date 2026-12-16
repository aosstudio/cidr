package com.android.tools.ndk.run

import com.android.tools.idea.projectsystem.ApplicationProjectContext
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project

fun interface NativeDebuggerAppContextProvider {
  fun getNativeDebuggerAppContext(context: ApplicationProjectContext): NativeDebuggerAppContext?

  companion object {
    @JvmField
    val EP_NAME =
      ExtensionPointName.create<NativeDebuggerAppContextProvider>(
        "com.android.tools.ndk.run.NativeDebuggerAppContextProvider",
      )

    @JvmStatic
    fun getNativeDebuggerAppContext(project: Project, context: ApplicationProjectContext?): NativeDebuggerAppContext? {
      if (context == null) return null
      return EP_NAME.getExtensionList(project).firstNotNullOfOrNull { it.getNativeDebuggerAppContext(context) }
    }
  }
}
