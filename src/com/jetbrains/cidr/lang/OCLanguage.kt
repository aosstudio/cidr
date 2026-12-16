package com.jetbrains.cidr.lang

import com.intellij.lang.Language
import com.intellij.openapi.util.Key

object OCLanguage : Language("ObjectiveC") {
  @JvmField val LANGUAGE_SUPPORT_DISABLED = Key.create<Boolean>("cidr.disabled")

  @JvmStatic fun getInstance() = this
}
