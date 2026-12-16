package com.jetbrains.cidr.lang.workspace

interface OCWorkspaceListener {
  interface OCWorkspaceEvent {
    fun resolveConfigurationsChanged(): Boolean

    fun sourceFilesChanged(): Boolean

    fun compilerSettingsChanged(): Boolean

    fun clientVersionChanged(): Boolean
  }
}
