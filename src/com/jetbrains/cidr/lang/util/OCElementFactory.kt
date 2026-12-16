package com.jetbrains.cidr.lang.util

import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.testFramework.LightVirtualFile
import com.jetbrains.cidr.lang.OCFileType
import com.jetbrains.cidr.lang.psi.OCCodeFragment

object OCElementFactory {
  @JvmStatic
  fun expressionCodeFragment(text: String, project: Project, context: PsiElement?, physical: Boolean, copy: Boolean) =
    fragment("expression.cpp", text, project, context)

  @JvmStatic
  fun expressionOrStatementsCodeFragment(text: String, project: Project, context: PsiElement?, physical: Boolean, copy: Boolean) =
    fragment("statements.cpp", text, project, context)

  private fun fragment(name: String, text: String, project: Project, context: PsiElement?): OCCodeFragment? {
    val file = LightVirtualFile(name, OCFileType, text)
    file.putUserData(OCCodeFragment.CONTEXT, context)
    return PsiManager.getInstance(project).findFile(file) as OCCodeFragment?
  }
}
