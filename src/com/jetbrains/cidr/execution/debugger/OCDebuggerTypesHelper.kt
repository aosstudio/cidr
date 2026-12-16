package com.jetbrains.cidr.execution.debugger

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.xdebugger.XSourcePosition

object OCDebuggerTypesHelper {
  @JvmStatic
  fun getContextElement(position: XSourcePosition?, project: Project): PsiElement? {
    if (position == null) return null
    return runReadActionBlocking {
      val file = PsiManager.getInstance(project).findFile(position.file)
      if (position.offset < 0) null else file?.findElementAt(position.offset)
    }
  }
}
