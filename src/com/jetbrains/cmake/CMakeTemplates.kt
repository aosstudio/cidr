package com.jetbrains.cmake

import com.intellij.codeInsight.template.TemplateActionContext
import com.intellij.codeInsight.template.TemplateContextType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.LangDataKeys
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.psi.PsiElement

internal class CMakeTemplateContext : TemplateContextType("CMake") {
  override fun isInContext(context: TemplateActionContext): Boolean {
    val file = context.file
    if (file.language != CMakeLanguage) return false
    val leaf = file.findElementAt(context.startOffset) ?: return true
    return leaf.node.elementType != COMMENT && leaf.enclosingCommand == null
  }
}

internal class NewCMakeLists : DumbAwareAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.BGT

  override fun update(event: AnActionEvent) {
    event.presentation.isEnabledAndVisible = event.getData(LangDataKeys.IDE_VIEW)?.directories?.isNotEmpty() == true
    event.presentation.icon = CMakeListsFileType.icon
  }

  override fun actionPerformed(event: AnActionEvent) {
    val view = event.getData(LangDataKeys.IDE_VIEW) ?: return
    val directory = view.orChooseDirectory ?: return
    val name = "CMakeLists.txt"
    val file =
      directory.findFile(name)
        ?: WriteCommandAction.writeCommandAction(directory.project).withName("Create CMakeLists.txt").compute<
          PsiElement,
          RuntimeException,
        > {
          directory.createFile(name)
        }
    view.selectElement(file)
  }
}
