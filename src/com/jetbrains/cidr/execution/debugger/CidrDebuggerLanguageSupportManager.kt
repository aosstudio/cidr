package com.jetbrains.cidr.execution.debugger

import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.RunProfile
import com.intellij.lang.LanguageExtension
import com.intellij.openapi.project.Project
import com.intellij.xdebugger.evaluation.XDebuggerEditorsProvider
import com.jetbrains.cidr.lang.OCLanguage

object CidrDebuggerLanguageSupportManager {
  private val editors = LanguageExtension<OCDebuggerLanguageSupport>("cidr.debugger.languageSupport")

  @JvmStatic fun getInstance() = this

  @Throws(ExecutionException::class)
  fun createEditor(project: Project, profile: RunProfile?): XDebuggerEditorsProvider =
    editors.allForLanguageOrAny(OCLanguage).firstNotNullOfOrNull { it.createEditor(profile) }
      ?: throw ExecutionException("No native debugger editor for ${project.name}")
}
