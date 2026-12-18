package com.android.tools.ndk.run.editor

import com.android.ddmlib.Client
import com.android.tools.idea.execution.common.debug.AndroidDebugger
import com.android.tools.idea.execution.common.debug.AndroidDebuggerConfigurable
import com.android.tools.idea.execution.common.debug.impl.java.AndroidJavaDebugger
import com.android.tools.idea.gradle.project.facet.ndk.NdkFacet
import com.android.tools.idea.projectsystem.ApplicationProjectContext
import com.android.tools.ndk.debug.NativeDebugProcess
import com.android.tools.ndk.debug.ProcessAbi
import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.ui.ConsoleView
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.util.ui.FormBuilder
import com.intellij.xdebugger.*
import javax.swing.*

open class NativeAndroidDebugger
protected constructor(
  @JvmField internal val javaDebugger: AndroidJavaDebugger?,
) : AndroidDebugger<NativeAndroidDebuggerState> {
  constructor() : this(null)

  override fun getId() = "Native"

  override fun getDisplayName() = "Native Only"

  override fun isNative(project: Project) = true

  override fun shouldBeDefault() = false

  override fun createState() = NativeAndroidDebuggerState()

  override fun supportsProject(project: Project) =
    TrustedProjects.isProjectTrusted(project) && ModuleManager.getInstance(project).modules.any { NdkFacet.getInstance(it) != null }

  override fun createConfigurable(configuration: RunConfiguration) = configurable()

  override fun getExistingDebugSession(project: Project, client: Client): XDebugSession? =
    XDebuggerManager.getInstance(project).debugSessions.firstOrNull {
      (it.debugProcess as? NativeDebugProcess)?.matches(client) == true
    } ?: javaDebugger?.getExistingDebugSession(project, client)

  override fun getDebugProcessStarterForExistingProcess(
    project: Project,
    client: Client,
    context: ApplicationProjectContext?,
    state: NativeAndroidDebuggerState?,
  ): XDebugProcessStarter = starter(client, context, state ?: createState(), null, false)

  override fun getDebugProcessStarterForNewProcess(
    project: Project,
    client: Client,
    context: ApplicationProjectContext,
    state: NativeAndroidDebuggerState,
    console: ConsoleView?,
  ): XDebugProcessStarter = starter(client, context, state, console, true)

  private fun starter(
    client: Client,
    context: ApplicationProjectContext?,
    state: NativeAndroidDebuggerState,
    console: ConsoleView?,
    launched: Boolean,
  ) =
    object : XDebugProcessStarter() {
      override fun start(session: XDebugSession): XDebugProcess {
        val project = session.project
        if (!TrustedProjects.isProjectTrusted(project)) throw ExecutionException("Untrusted project")
        if (getExistingDebugSession(project, client) != null) {
          throw ExecutionException("A debugger is already attached to this process.")
        }
        val data = client.clientData
        val name = data.packageName
        if (
          !client.isValid ||
            data.pid <= 0 ||
            name == null ||
            !name.matches(Regex("[a-zA-Z_][a-zA-Z_0-9.]*")) ||
            context != null && name != context.applicationId
        ) {
          throw ExecutionException("Cannot identify the debuggable application.")
        }
        val architecture =
          ProcessAbi.from(data.abi) ?: throw ExecutionException("Unsupported Android process ABI: ${data.abi ?: "unknown"}")
        return NativeDebugProcess(session, client, architecture, state, console, javaDebugger, context, launched)
      }
    }

  companion object {
    internal fun configurable(): AndroidDebuggerConfigurable<NativeAndroidDebuggerState> =
      object : AndroidDebuggerConfigurable<NativeAndroidDebuggerState>() {
        private val symbols = JTextArea(2, 32)
        private val directory = JTextField()
        private val source = JTextField()
        private val startup = JTextArea(6, 40)
        private val postAttach = JTextArea(6, 40)
        override val component: JComponent =
          JTabbedPane().apply {
            addTab(
              "Symbol Directories",
              FormBuilder.createFormBuilder()
                .addLabeledComponent("LLDB working directory (defaults to project root)", directory)
                .addLabeledComponent("Build machine source root to map to the local project", source)
                .addLabeledComponent("Additional symbol directories (one per line)", JScrollPane(symbols))
                .panel,
            )
            addTab("LLDB Startup Commands", JScrollPane(startup))
            addTab("LLDB Post Attach Commands", JScrollPane(postAttach))
          }

        override fun resetFrom(state: NativeAndroidDebuggerState) {
          symbols.text = state.SYMBOL_DIRS
          directory.text = state.workingDir
          source.text = state.SOURCE_ROOT
          startup.text = state.getUserStartupCommands().joinToString("\n")
          postAttach.text = state.getUserPostAttachCommands().joinToString("\n")
        }

        override fun applyTo(state: NativeAndroidDebuggerState) {
          state.symbolDirs = symbols.text.lines()
          state.workingDir = directory.text.trim()
          state.SOURCE_ROOT = source.text.trim()
          state.setUserStartupCommands(startup.text.lines())
          state.setUserPostAttachCommands(postAttach.text.lines())
        }
      }
  }
}
