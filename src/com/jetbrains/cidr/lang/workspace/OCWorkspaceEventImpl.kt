package com.jetbrains.cidr.lang.workspace

@JvmRecord
data class OCWorkspaceEventImpl(
  val configurations: Boolean,
  val sources: Boolean,
  val settings: Boolean,
  val version: Boolean,
) : OCWorkspaceListener.OCWorkspaceEvent {
  override fun resolveConfigurationsChanged() = configurations

  override fun sourceFilesChanged() = sources

  override fun compilerSettingsChanged() = settings

  override fun clientVersionChanged() = version
}
