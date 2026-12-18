package com.android.tools.ndk

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.LangDataKeys
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.util.PathUtil
import com.intellij.util.ui.FormBuilder
import com.jetbrains.cidr.lang.OCFileType
import com.jetbrains.cmake.CMakeCommand
import com.jetbrains.cmake.COMMAND
import javax.swing.JCheckBox
import javax.swing.JTextField

internal class NewNativeSource : NewNativeFile(false)

internal class NewNativeHeader : NewNativeFile(true)

internal abstract class NewNativeFile(private val header: Boolean) : DumbAwareAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.BGT

  override fun update(event: AnActionEvent) {
    event.presentation.isEnabledAndVisible = event.getData(LangDataKeys.IDE_VIEW)?.directories?.any { it.isWritable } == true
    event.presentation.icon = OCFileType.icon
  }

  override fun actionPerformed(event: AnActionEvent) {
    val view = event.getData(LangDataKeys.IDE_VIEW) ?: return
    val directory = view.orChooseDirectory ?: return
    val dialog = NativeFileDialog(directory, header)
    if (!dialog.showAndGet()) return
    val file =
      WriteCommandAction.writeCommandAction(directory.project).withName(dialog.title).compute<PsiFile, RuntimeException> {
        dialog.create()
      }
    view.selectElement(file)
  }
}

private class NativeFileDialog(private val directory: PsiDirectory, private val header: Boolean) : DialogWrapper(directory.project) {
  private val name = JTextField(28)
  private val extensions = if (header) arrayOf("h", "hpp", "hh", "hxx") else arrayOf("cpp", "c", "cc", "cxx")
  private val type = ComboBox(extensions)
  private val paired = JCheckBox("Create an associated header")
  private val targets = targets()
  private val target = ComboBox((listOf("Do not edit CMakeLists.txt") + targets.keys).toTypedArray())

  init {
    title = if (header) "New C/C++ Header File" else "New C/C++ Source File"
    init()
  }

  override fun getPreferredFocusedComponent() = name

  override fun createCenterPanel() =
    FormBuilder.createFormBuilder()
      .addLabeledComponent("Name", name)
      .addLabeledComponent("Type", type)
      .apply {
        if (!header) addComponent(paired)
        if (targets.isNotEmpty()) addLabeledComponent("Add to target", target)
      }
      .panel

  private val filename: String
    get() {
      val value = name.text.trim()
      return if (value.substringAfterLast('.', "") in extensions) value else "$value.${type.selectedItem}"
    }

  private val companionName
    get() = filename.substringBeforeLast('.') + ".h"

  override fun doValidate(): ValidationInfo? {
    if (!PathUtil.isValidFileName(name.text.trim()) || name.text.isBlank() || filename.any { it in "\"\\;$" }) {
      return ValidationInfo("Enter a file name without a path.", name)
    }
    val conflict =
      listOfNotNull(filename, companionName.takeIf { paired.isSelected }).firstOrNull { directory.virtualFile.findChild(it) != null }
    if (conflict != null) return ValidationInfo("$conflict already exists.", name)
    if (target.selectedIndex > 0 && targets[target.selectedItem]?.isValid != true)
      return ValidationInfo("Reopen the dialog after CMake changes.", target)
    return null
  }

  // Only edit concrete targets in the nearest configured list. In particular, never
  // write into the body of a function or assume which branch of an if() is active.
  private fun targets(): Map<String, CMakeCommand> {
    val module = ModuleUtilCore.findModuleForPsiElement(directory) ?: return emptyMap()
    val script = module.nativeBuildFile(directory.virtualFile) ?: return emptyMap()
    if (script.name != "CMakeLists.txt" || !script.isWritable) return emptyMap()
    val list = directory.manager.findFile(script) ?: return emptyMap()
    val path = VfsUtil.getRelativePath(directory.virtualFile, script.parent, '/') ?: return emptyMap()
    if (path.any { it in "\"\\;$" }) return emptyMap()
    return list.children
      .filterIsInstance<CMakeCommand>()
      .mapNotNull { command ->
        if (command.node.elementType != COMMAND || command.command !in setOf("add_library", "add_executable")) return@mapNotNull null
        val args = command.arguments().map { it.value }.toList()
        if (args.any { it in setOf("IMPORTED", "ALIAS", "INTERFACE") }) return@mapNotNull null
        args.firstOrNull()?.takeIf { it.matches(Regex("[a-zA-Z0-9_+.-]+")) }?.let { it to command }
      }
      .toMap()
  }

  fun create(): PsiFile {
    val file = directory.createFile(filename)
    if (header) VfsUtil.saveText(file.virtualFile, "#pragma once\n")
    if (paired.isSelected) {
      VfsUtil.saveText(directory.createFile(companionName).virtualFile, "#pragma once\n")
      VfsUtil.saveText(file.virtualFile, "#include \"$companionName\"\n")
    }
    val command = targets[target.selectedItem] ?: return file
    val list = command.containingFile
    val path = VfsUtil.getRelativePath(file.virtualFile, list.virtualFile.parent, '/') ?: return file
    val manager = PsiDocumentManager.getInstance(directory.project)
    val document = manager.getDocument(list) ?: return file
    document.insertString(command.textRange.endOffset - 1, " \"$path\"")
    manager.commitDocument(document)
    return file
  }
}
