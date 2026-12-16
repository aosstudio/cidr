package com.android.tools.ndk.run.editor

import com.android.ddmlib.Client
import com.android.sdklib.devices.Abi
import com.android.tools.idea.execution.common.debug.AndroidDebugger
import com.android.tools.idea.execution.common.debug.AndroidDebuggerConfigurable
import com.android.tools.idea.project.FacetBasedApplicationProjectContext
import com.android.tools.idea.projectsystem.ApplicationProjectContext
import com.android.tools.nativeSymbolizer.NdkSymbolSource
import com.android.tools.ndk.run.NativeDebuggerAppContextProvider
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.ui.ConsoleView
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.xdebugger.XDebugProcessStarter
import java.io.File

open class AutoAndroidDebugger : AndroidDebugger<AutoAndroidDebuggerState> {
  private val hybrid = HybridAndroidDebugger()
  private val javaDebugger = checkNotNull(hybrid.javaDebugger)

  override fun createConfigurable(configuration: RunConfiguration): AndroidDebuggerConfigurable<AutoAndroidDebuggerState> =
    NativeAndroidDebugger.configurable()

  override fun getExistingDebugSession(project: Project, client: Client) = hybrid.getExistingDebugSession(project, client)

  override fun createState() = AutoAndroidDebuggerState()

  override fun getId() = "Auto"

  override fun getDisplayName() = "Detect Automatically"

  override fun shouldBeDefault() = true

  override fun supportsProject(project: Project) = true

  override fun isNative(project: Project) = isNativeProject(project)

  protected open fun isNativeProject(project: Project) = hybrid.supportsProject(project)

  protected open fun isNativeDeployment(project: Project, client: Client) =
    isNativeProject(project) && NativeAndroidDebugger.supportsAbi(client)

  private fun useDual(project: Project, client: Client, context: ApplicationProjectContext?): Boolean {
    if (
      !TrustedProjects.isProjectTrusted(project) ||
        !NativeAndroidDebugger.supportsAbi(client) ||
        context == null ||
        context.applicationId != client.clientData.packageName
    )
      return false
    val nativeApp = NativeDebuggerAppContextProvider.getNativeDebuggerAppContext(project, context)
    if (nativeApp != null) {
      return isNativeDeployment(project, client) && nativeApp.getSymDirs(listOf(Abi.X86_64)).isNotEmpty()
    }
    if (context !is FacetBasedApplicationProjectContext) return false
    val dirs = mutableSetOf<File>()
    runReadActionBlocking {
      // Restrict detection to this app and its dependencies, even in a mixed Gradle workspace.
      ModuleRootManager.getInstance(context.facet.module).orderEntries().recursively().productionOnly().forEachModule {
        dirs.addAll(NdkSymbolSource(it).getDirsFor(Abi.X86_64))
        true
      }
    }
    return dirs.any { dir -> dir.listFiles()?.any { it.name.endsWith(".so") && it.isFile } == true }
  }

  override fun getDebugProcessStarterForExistingProcess(
    project: Project,
    client: Client,
    context: ApplicationProjectContext?,
    state: AutoAndroidDebuggerState?,
  ): XDebugProcessStarter =
    if (useDual(project, client, context)) {
      hybrid.getDebugProcessStarterForExistingProcess(project, client, context, state)
    } else {
      javaDebugger.getDebugProcessStarterForExistingProcess(project, client, context, state)
    }

  override fun getDebugProcessStarterForNewProcess(
    project: Project,
    client: Client,
    context: ApplicationProjectContext,
    state: AutoAndroidDebuggerState,
    console: ConsoleView?,
  ): XDebugProcessStarter =
    if (useDual(project, client, context)) {
      hybrid.getDebugProcessStarterForNewProcess(project, client, context, state, console)
    } else {
      javaDebugger.getDebugProcessStarterForNewProcess(project, client, context, state, console)
    }
}
