package com.android.tools.ndk

import com.android.tools.idea.gradle.dsl.api.GradleModelProvider
import com.android.tools.idea.gradle.dsl.model.android.android
import com.android.tools.idea.gradle.project.model.GradleAndroidModel
import com.android.tools.idea.gradle.project.model.NdkModuleModel
import com.android.tools.idea.gradle.project.sync.GradleSyncInvoker
import com.android.tools.idea.gradle.util.LocalProperties
import com.google.wireless.android.sdk.stats.GradleSyncStats
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.actionSystem.*
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.*
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.psi.PsiDocumentManager
import com.intellij.util.text.VersionComparatorUtil
import com.intellij.util.ui.FormBuilder
import java.io.File
import java.io.IOException
import javax.swing.ButtonGroup
import javax.swing.JRadioButton
import javax.swing.JTextField
import org.jetbrains.android.sdk.AndroidSdkUtils

internal class AddCppToModule : AnAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.BGT

  private fun module(event: AnActionEvent): Module? {
    val module = event.getData(LangDataKeys.MODULE_CONTEXT) ?: event.getData(PlatformCoreDataKeys.MODULE) ?: return null
    return module.takeIf {
      TrustedProjects.isProjectTrusted(it.project) && GradleAndroidModel.get(it) != null && NdkModuleModel.get(it) == null
    }
  }

  override fun update(event: AnActionEvent) {
    event.presentation.isEnabledAndVisible = module(event) != null
  }

  override fun actionPerformed(event: AnActionEvent) {
    val module = module(event) ?: return
    val project = module.project
    val root = GradleAndroidModel.get(module)?.rootDirPath ?: return
    val dialog = LinkDialog(project, root)
    if (!dialog.showAndGet()) return

    val model = GradleModelProvider.getInstance().getBuildModel(module)
    val build = model?.android()?.externalNativeBuild()
    val document = model?.virtualFile?.let { FileDocumentManager.getInstance().getDocument(it) }
    val script = dialog.script
    val path = script.relativeTo(root).invariantSeparatorsPath
    if (
      model == null ||
        document == null ||
        build == null ||
        model.virtualFile.parent.toNioPath() != root.toPath() ||
        !model.virtualFile.isWritable
    ) {
      Messages.showErrorDialog(project, "Cannot edit the module's Gradle build file.", dialog.title)
      return
    }
    if (build.cmake().path().expressionPsiElement != null || build.ndkBuild().path().expressionPsiElement != null) {
      Messages.showInfoMessage(project, "This module already declares a native build. Sync the project first.", dialog.title)
      return
    }
    WriteCommandAction.writeCommandAction(project).withName(dialog.title).run<RuntimeException> {
      if (dialog.create.isSelected) {
        val directory = VfsUtil.createDirectories(script.parentFile.invariantSeparatorsPath)
        VfsUtil.saveText(directory.createChildData(this, "native-lib.cpp"), "// Add your native code here.\n")
        VfsUtil.saveText(
          directory.createChildData(this, script.name),
          "cmake_minimum_required(VERSION 3.22)\nproject(native LANGUAGES CXX)\n\nadd_library(native-lib SHARED native-lib.cpp)\n",
        )
      }
      // DSL setters can write to an inherited root subprojects block even on a module
      // model. Use the model for detection and limit the edit to this module's document.
      val cmake = script.name == "CMakeLists.txt"
      val version = dialog.version.text.trim()
      fun literal(value: String) = StringUtil.escapeStringCharacters(value).replace("$", "\\$")
      val block = buildString {
        appendLine()
        appendLine("android.externalNativeBuild {")
        appendLine("    ${if (cmake) "cmake" else "ndkBuild"} {")
        appendLine("        path = file(\"${literal(path)}\")")
        if (cmake && build.cmake().version().expressionPsiElement == null && version.isNotEmpty()) {
          appendLine("        version = \"${literal(version)}\"")
        }
        appendLine("    }")
        appendLine("}")
      }
      document.insertString(document.textLength, block)
      PsiDocumentManager.getInstance(project).commitDocument(document)
    }
    LocalFileSystem.getInstance().findFileByIoFile(script)?.let { OpenFileDescriptor(project, it).navigate(true) }
    GradleSyncInvoker.getInstance()
      .requestProjectSync(project, GradleSyncInvoker.Request(GradleSyncStats.Trigger.TRIGGER_CPP_EXTERNAL_PROJECT_LINKED), null)
  }
}

private class LinkDialog(project: Project, private val root: File) : DialogWrapper(project) {
  private val defaultDir = root.resolve("src/main/cpp")
  val create = JRadioButton("Create CMakeLists.txt and native-lib.cpp in an empty directory")
  private val link = JRadioButton("Link an existing CMakeLists.txt or Android.mk")
  private val directory = TextFieldWithBrowseButton()
  private val existing = TextFieldWithBrowseButton()
  val version = JTextField()
  val script: File
    get() =
      if (create.isSelected) root.resolve(directory.text.trim()).resolve("CMakeLists.txt").normalize()
      else root.resolve(existing.text.trim()).normalize()

  init {
    title = "Add C++ to Module " + root.name
    ButtonGroup().apply {
      add(create)
      add(link)
    }
    directory.addBrowseFolderListener(project, FileChooserDescriptorFactory.singleDir())
    existing.addBrowseFolderListener(
      project,
      FileChooserDescriptorFactory.singleFile().withFileFilter { it.name == "CMakeLists.txt" || it.name == "Android.mk" },
    )
    directory.text = defaultDir.path
    val found =
      listOf(
          defaultDir.resolve("CMakeLists.txt"),
          root.resolve("src/main/jni/Android.mk"),
          root.resolve("CMakeLists.txt"),
          root.resolve("Android.mk"),
        )
        .firstOrNull {
          it.isFile
        }
    if (found != null) existing.text = found.path
    create.addChangeListener {
      directory.isEnabled = create.isSelected
      existing.isEnabled = !create.isSelected
    }
    if (found == null) create.isSelected = true
    else {
      link.isSelected = true
      directory.isEnabled = false
    }
    val sdk =
      try {
        LocalProperties(project).androidSdkPath
      } catch (_: IOException) {
        null
      }
    version.text =
      (sdk ?: AndroidSdkUtils.getAndroidSdkPathOrDefault())
        .resolve("cmake")
        .listFiles()
        ?.filter { it.isDirectory && it.name.firstOrNull()?.isDigit() == true }
        ?.map { it.name }
        ?.maxWithOrNull(VersionComparatorUtil::compare)
        .orEmpty()
    init()
  }

  override fun createCenterPanel() =
    FormBuilder.createFormBuilder()
      .addComponent(create)
      .addComponent(directory)
      .addComponent(link)
      .addComponent(existing)
      .addLabeledComponent("CMake version (blank for Gradle default)", version)
      .panel

  override fun doValidate(): ValidationInfo? {
    if (create.isSelected) {
      val dir = script.parentFile
      if (
        directory.text.isBlank() ||
          !dir.toPath().startsWith(root.toPath()) ||
          generateSequence(dir) { it.parentFile }
            .takeWhile { it != root }
            .any { java.nio.file.Files.isSymbolicLink(it.toPath()) || it.isFile } ||
          (dir.exists() && dir.list()?.isEmpty() != true)
      ) {
        return ValidationInfo("Select an empty directory inside this module.", directory)
      }
    } else if (script.name !in setOf("CMakeLists.txt", "Android.mk") || !script.isFile || script.relativeToOrNull(root) == null) {
      return ValidationInfo("Choose an existing CMakeLists.txt or Android.mk on the module's drive.", existing)
    }
    return null
  }
}
