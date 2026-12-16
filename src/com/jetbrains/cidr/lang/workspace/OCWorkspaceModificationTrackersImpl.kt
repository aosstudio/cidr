package com.jetbrains.cidr.lang.workspace

import com.intellij.openapi.project.Project
import com.intellij.platform.lsp.api.LspClientManager
import com.intellij.util.concurrency.AppExecutorUtil
import com.jetbrains.cidr.lang.Clangd

class OCWorkspaceModificationTrackersImpl(private val project: Project) : OCWorkspaceModificationTrackers {
  fun fireWorkspaceChanged(event: OCWorkspaceListener.OCWorkspaceEvent) {
    if (
      !event.resolveConfigurationsChanged() &&
        !event.sourceFilesChanged() &&
        !event.compilerSettingsChanged() &&
        !event.clientVersionChanged()
    )
      return
    AppExecutorUtil.getAppExecutorService().execute {
      if (!project.isDisposed) LspClientManager.getInstance(project).stopAndRestartClientsIfNeeded(Clangd::class.java)
    }
  }
}
