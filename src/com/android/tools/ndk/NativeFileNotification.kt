package com.android.tools.ndk

import com.intellij.ide.projectView.ProjectView
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.EditorNotificationProvider
import com.intellij.ui.EditorNotifications
import com.intellij.ui.treeStructure.ProjectViewUpdateCause
import com.intellij.xdebugger.XDebugProcess
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.xdebugger.XDebuggerManagerListener
import com.jetbrains.cidr.execution.debugger.CidrDebugProcess
import com.jetbrains.cidr.lang.OCFileType
import com.jetbrains.cidr.lang.OCFileTypeHelpers
import java.util.function.Function

internal class ShowUnknownFiles : ToggleAction(), DumbAware {
  override fun getActionUpdateThread() = ActionUpdateThread.BGT

  override fun isSelected(e: AnActionEvent) = e.project?.let(::enabled) == true

  override fun setSelected(e: AnActionEvent, state: Boolean) {
    val project = e.project ?: return
    PropertiesComponent.getInstance(project).setValue(KEY, state, true)
    ProjectView.getInstance(project).refresh(ProjectViewUpdateCause.SETTINGS)
  }

  companion object {
    private const val KEY = "CPP.ProjectView.ShowFilesUnknownToCMake"

    fun enabled(project: Project) = PropertiesComponent.getInstance(project).getBoolean(KEY, true)
  }
}

internal class NativeFileNotification : EditorNotificationProvider, XDebuggerManagerListener {
  override fun processStarted(debugProcess: XDebugProcess) = refresh(debugProcess)

  override fun processStopped(debugProcess: XDebugProcess) = refresh(debugProcess)

  private fun refresh(process: XDebugProcess) {
    if (process is CidrDebugProcess) {
      val project = process.session.project
      if (!project.isDisposed) EditorNotifications.getInstance(project).updateAllNotifications()
    }
  }

  override fun collectNotificationData(project: Project, file: VirtualFile): Function<FileEditor, EditorNotificationPanel>? {
    if (!file.isInLocalFileSystem || file.fileType != OCFileType || OCFileTypeHelpers.isHeaderFile(file.name)) return null
    val module = ModuleUtilCore.findModuleForFile(file, project) ?: return null
    val data = NativeWorkspace.selected(module) ?: return null
    val path = file.toNioPath()
    if (path !in data.files) {
      val build = module.nativeBuildFile(file.parent ?: return null) ?: return null
      if (NativeWorkspace.selected(project).any { path in it.files }) return null
      return Function { editor ->
        EditorNotificationPanel(editor).apply {
          text("This source is missing from the active native build. Check ${build.name} and refresh the project.")
          createActionLabel("Open ${build.name}") { OpenFileDescriptor(project, build).navigate(true) }
          createActionLabel("Refresh Linked C++ Projects", "RefreshLinkedCppProjects")
        }
      }
    }
    if (XDebuggerManager.getInstance(project).getDebugProcesses(CidrDebugProcess::class.java).isEmpty()) return null
    val flag = data.commands.firstOrNull { it.file == path }?.optimizationFlag() ?: return null
    return Function { editor ->
      EditorNotificationPanel(editor, EditorNotificationPanel.Status.Warning).apply {
        text("Compiled with $flag. Optimization can affect stepping and hide variables. Use -O0 for debugging.")
      }
    }
  }
}
