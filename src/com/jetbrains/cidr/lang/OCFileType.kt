package com.jetbrains.cidr.lang

import com.intellij.icons.AllIcons
import com.intellij.openapi.fileTypes.LanguageFileType
import javax.swing.Icon

object OCFileType : LanguageFileType(OCLanguage) {
  override fun getName() = "Android C/C++"

  override fun getDescription() = "Android C/C++ source or header"

  override fun getDefaultExtension() = "cpp"

  override fun getIcon(): Icon = AllIcons.FileTypes.Text
}
