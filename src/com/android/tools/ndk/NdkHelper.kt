package com.android.tools.ndk

import com.intellij.openapi.project.Project
import com.jetbrains.cidr.lang.OCLanguage

object NdkHelper {
  @JvmStatic
  fun disableCppLanguageSupport(project: Project, disabled: Boolean) {
    project.putUserData(OCLanguage.LANGUAGE_SUPPORT_DISABLED, disabled)
  }
}
