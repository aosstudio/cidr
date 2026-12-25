package com.android.tools.ndk.debug

import com.android.ddmlib.Client
import com.android.sdklib.devices.Abi
import com.android.tools.idea.execution.common.debug.impl.java.AndroidJavaDebugger
import com.android.tools.idea.projectsystem.ApplicationProjectContext
import com.android.tools.idea.run.AndroidNativeDebugProcess
import com.android.tools.nativeSymbolizer.ProjectSymbolSource
import com.android.tools.ndk.run.NativeDebuggerAppContextProvider
import com.android.tools.ndk.run.editor.NativeAndroidDebuggerState
import com.intellij.debugger.DebuggerManager
import com.intellij.debugger.engine.DebugProcess
import com.intellij.debugger.engine.DebugProcessListener
import com.intellij.execution.ExecutionException
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.ui.ConsoleView
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.execution.ui.ExecutionConsole
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.application.*
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.MessageType
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.xdebugger.*
import com.intellij.xdebugger.breakpoints.XBreakpointHandler
import com.intellij.xdebugger.evaluation.EvaluationMode
import com.intellij.xdebugger.evaluation.XDebuggerEditorsProvider
import com.intellij.xdebugger.frame.XSuspendContext
import com.intellij.xdebugger.ui.XDebugTabLayouter
import com.jetbrains.cidr.execution.debugger.CidrDebugProcess
import com.jetbrains.cidr.execution.debugger.CidrDebuggerLanguageSupportManager
import com.jetbrains.cidr.lang.OCFileType
import java.io.File
import java.nio.file.Path
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean
import org.eclipse.lsp4j.debug.*
import org.eclipse.lsp4j.debug.launch.DSPLauncher
import org.eclipse.lsp4j.debug.services.IDebugProtocolClient
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.jetbrains.concurrency.AsyncPromise
import org.jetbrains.concurrency.Promise

class NativeDebugProcess
internal constructor(
  session: XDebugSession,
  private val client: Client,
  private val architecture: ProcessAbi,
  private val state: NativeAndroidDebuggerState,
  private val console: ConsoleView?,
  private val javaDebugger: AndroidJavaDebugger?,
  private val appContext: ApplicationProjectContext?,
  launched: Boolean,
) : CidrDebugProcess(session), AndroidNativeDebugProcess, IDebugProtocolClient {
  private val queue = AppExecutorUtil.createBoundedApplicationPoolExecutor("Android LLDB", 1)
  private val closing = AtomicBoolean()
  private val finished = AsyncPromise<Any>()
  private val target = AndroidTarget(client, architecture)
  private val breakpoints = NativeBreakpoints(session, ::submit)
  private val lldb = LldbConsole(session, ::command)
  private val launchContext = if (launched) appContext else null

  // Layout Inspector uses getJavaSession to associate a hybrid session with its JDWP port.
  @Volatile
  var javaSession: XDebugSession? = null
    private set

  private var adapter: Process? = null
  private lateinit var dap: IDebugProtocolServer
  private val adapterReady = CompletableFuture<Void>()
  private var thread = client.clientData.pid
  @Volatile private var configured = false
  private var waitReleased = false

  fun matches(other: Client) =
    !closing.get() &&
      client.isValid &&
      client.clientData.pid == other.clientData.pid &&
      client.device.serialNumber == other.device.serialNumber

  override fun createConsole(): ExecutionConsole = console ?: super.createConsole()

  override fun createTabLayouter(): XDebugTabLayouter = lldb

  private fun command(text: String) {
    val frame = session.currentStackFrame as? NativeStack.Frame
    submit {
      if (!configured) {
        lldb.print("LLDB is still attaching. Retry the command after attachment.", ConsoleViewContentType.ERROR_OUTPUT)
        return@submit
      }
      val args =
        EvaluateArguments().apply {
          context = "repl"
          // Force LLDB command parsing even when a local has the same name.
          expression = "`$text"
          frameId = frame?.frame?.id
        }
      try {
        lldb.print(await(dap.evaluate(args)).result)
      } catch (failure: CompletionException) {
        lldb.print(failure.cause?.message ?: "Command failed", ConsoleViewContentType.ERROR_OUTPUT)
      }
    }
  }

  override fun doGetProcessHandler(): DefaultDebugProcessHandler =
    object : DefaultDebugProcessHandler() {
      override fun detachIsDefault() = launchContext == null
    }

  override fun getBreakpointHandlers(): Array<XBreakpointHandler<*>> = arrayOf(breakpoints)

  override fun getEditorsProvider(): XDebuggerEditorsProvider {
    try {
      return CidrDebuggerLanguageSupportManager.createEditor(session.project, session.runProfile)
    } catch (_: ExecutionException) {
      // The Gradle debugger uses a plain expression document.
    }
    return object : XDebuggerEditorsProvider() {
      override fun getFileType(): FileType = OCFileType

      override fun createDocument(
        project: Project,
        expression: XExpression,
        source: XSourcePosition?,
        mode: EvaluationMode,
        purpose: String?,
      ): Document = EditorFactory.getInstance().createDocument(expression.expression)
    }
  }

  private fun submit(work: Runnable) {
    if (closing.get()) return
    queue.execute {
      if (closing.get()) return@execute
      try {
        work.run()
      } catch (failure: Throwable) {
        if (failure !is Exception && failure !is LinkageError) throw failure
        LOG.warn(failure)
        session.reportMessage("LLDB failed. ${failure.message}", MessageType.ERROR)
        end()
      }
    }
  }

  override fun sessionInitialized() {
    session.setPauseActionSupported(true)
    submit(::attach)
  }

  private class Initialization : InitializeRequestArguments() {
    @JvmField val `$__lldb_sourceInitFile` = false
  }

  private fun attach() {
    val project = session.project
    val plugin = checkNotNull(PluginManagerCore.getPlugin(PluginId.getId("com.android.tools.ndk")))
    val tools = plugin.pluginPath.resolve("resources/lldb")
    val app = NativeDebuggerAppContextProvider.getNativeDebuggerAppContext(project, appContext)
    check(app == null || app.project === project && app.applicationId == client.clientData.packageName) {
      "Native symbols belong to another application."
    }
    val abi = architecture.abi
    val symbols = runReadActionBlocking {
      app?.getSymDirs(listOf(abi))?.map { it.dir } ?: ProjectSymbolSource(project).getDirsFor(abi)
    }
    val paths = (symbols + state.symbolDirs.map(::File)).filterTo(linkedSetOf()) { it.isDirectory }
    check(paths.isNotEmpty()) { "No $abi symbols. Sync and build the selected application first." }
    val images = target.prepare(Path.of(PathManager.getSystemPath(), "android-ndk"), tools)
    val search = buildString {
      append("settings set target.exec-search-paths ").append(quote(images.toString()))
      for (dir in paths) append(' ').append(quote(dir.path))
    }
    val root = checkNotNull(project.basePath)
    val process =
      ProcessBuilder(tools.resolve("bin/lldb-dap").toString())
        .directory(File(state.workingDir.ifBlank { root }))
        .redirectError(ProcessBuilder.Redirect.INHERIT)
        .start()
    adapter = process
    process.onExit().thenRun(::end)
    val launcher =
      DSPLauncher.createClientLauncher(
        this,
        process.inputStream,
        process.outputStream,
        AppExecutorUtil.getAppExecutorService(),
      ) {
        it
      }
    dap = launcher.remoteProxy
    launcher.startListening()
    await(
      dap.initialize(
        Initialization().apply {
          adapterID = "lldb-dap"
          pathFormat = "path"
          linesStartAt1 = true
          columnsStartAt1 = true
        },
      ),
    )
    if (closing.get()) return
    val options =
      mutableMapOf<String, Any>(
        "program" to images.resolve(architecture.program).toString(),
        "targetTriple" to architecture.triple,
        "gdb-remote-hostname" to "127.0.0.1",
        "gdb-remote-port" to target.start(),
        "commandEscapePrefix" to "`",
        // LLDB 21 can stall while loading a running Android app's modules in parallel over ADB.
        "initCommands" to
          listOf(
            "settings set target.parallel-module-load false",
            "settings set symbols.enable-external-lookup false",
            search,
          ) + state.getUserStartupCommands(),
        "postRunCommands" to listOf("process handle -p true -s false -n false SIGBUS SIGSEGV") + state.getUserPostAttachCommands(),
      )
    // Without a build ID, stripping changes LLDB's CRC-based UUID. Only remap the
    // newly deployed app's libraries, never an arbitrary process on manual attach.
    if (launchContext != null) {
      libraryMapping(target.packagePaths(), abi, paths.first())?.let { options["preRunCommands"] = listOf(it) }
    }
    val mappings = app?.sourceMap.orEmpty().toMutableMap()
    if (state.SOURCE_ROOT.isNotBlank()) mappings[state.SOURCE_ROOT] = root
    if (mappings.isNotEmpty()) options["sourceMap"] = mappings.map { (from, to) -> listOf(from, to) }
    configureAttach(dap, options, adapterReady) {
      breakpoints.install(dap)
      configured = true
    }
    // LLDB returns its pre-resume thread snapshot on the first request.
    // Consume it now so the first stop sees threads created after launch.
    await(dap.threads())
    if (javaDebugger == null) releaseStartupWait() else attachJava(javaDebugger)
  }

  private fun attachJava(debugger: AndroidJavaDebugger) {
    if (closing.get()) return
    val project = session.project
    // The native session owns launch and its console. JDWP releases the startup wait after LLDB configures breakpoints.
    val starter =
      if (launchContext == null) {
        debugger.getDebugProcessStarterForExistingProcess(project, client, null, state)
      } else {
        debugger.getDebugProcessStarterForNewProcess(project, client, launchContext, state, null)
      }
    ApplicationManager.getApplication().invokeAndWait {
      try {
        val java =
          XDebuggerManager.getInstance(project)
            .newSessionBuilder(starter)
            .sessionName("Java (${client.clientData.pid})")
            .showTab(true)
            .startSession()
            .session
        javaSession = java
        java.debugProcess.processHandler.addProcessListener(
          object : ProcessListener {
            override fun processWillTerminate(event: ProcessEvent, destroy: Boolean) {
              if (closing.get()) return
              if (destroy && launchContext != null) processHandler.destroyProcess() else processHandler.detachProcess()
            }
          },
        )
        java.addSessionListener(
          object : XDebugSessionListener {
            override fun sessionPaused() = session.setPauseActionSupported(false)

            override fun sessionResumed() = session.setPauseActionSupported(true)
          },
        )
        session.addSessionListener(
          object : XDebugSessionListener {
            override fun sessionPaused() = java.setPauseActionSupported(false)

            override fun sessionResumed() = java.setPauseActionSupported(true)
          },
        )
        if (java.isStopped && !closing.get()) processHandler.detachProcess()
      } catch (failure: ExecutionException) {
        throw CompletionException(failure)
      }
    }
    waitReleased = true
  }

  private fun releaseStartupWait() {
    if (waitReleased || !client.isValid) return
    waitReleased = true
    // LLDB can stop every thread (including JDWP) during startup. Keep the DAP queue free.
    AppExecutorUtil.getAppExecutorService().execute {
      try {
        target.releaseWait()
      } catch (failure: Exception) {
        if (closing.get()) LOG.warn(failure) else submit { throw CompletionException(failure) }
      }
    }
  }

  override fun initialized() {
    adapterReady.complete(null)
  }

  override fun continued(event: ContinuedEventArguments) {
    // Commands such as "continue" resume LLDB without going through XDebugger's toolbar.
    submit { if (session.isSuspended) session.sessionResumed() }
  }

  override fun capabilities(event: CapabilitiesEventArguments) {}

  override fun process(event: ProcessEventArguments) {}

  override fun thread(event: ThreadEventArguments) {}

  override fun module(event: ModuleEventArguments) {}

  override fun terminated(event: TerminatedEventArguments?) = end()

  override fun exited(event: ExitedEventArguments) = end()

  override fun output(event: OutputEventArguments) {
    if (closing.get()) return
    if (event.category == null || event.category == "console") lldb.print(event.output, ConsoleViewContentType.SYSTEM_OUTPUT)
    else session.consoleView.print(event.output, ConsoleViewContentType.SYSTEM_OUTPUT)
  }

  override fun breakpoint(event: BreakpointEventArguments) {
    submit { breakpoints.changed(event.breakpoint) }
  }

  override fun stopped(event: StoppedEventArguments) {
    if (!configured || event.preserveFocusHint == true) return
    submit {
      val (active, stacks) = loadStop(dap, event.threadId) ?: return@submit
      if (closing.get()) return@submit
      breakpoints.runTo(null)
      (event.description ?: event.text)?.let { lldb.print(it, ConsoleViewContentType.SYSTEM_OUTPUT) }
      thread = active.thread
      val context =
        object : XSuspendContext() {
          override fun getActiveExecutionStack() = active

          override fun getExecutionStacks() = stacks
        }
      val point = breakpoints.hit(event.hitBreakpointIds)
      if (point == null) session.positionReached(context) else if (!session.breakpointReached(point, null, context)) resume(context)
    }
  }

  override fun startPausing() = submit {
    await(dap.pause(PauseArguments().apply { threadId = thread }))
  }

  override fun startStepOver(context: XSuspendContext?) = submit {
    awaitStep(session, context, dap.next(NextArguments().apply { threadId = thread }))
  }

  override fun startStepInto(context: XSuspendContext?) = submit {
    awaitStep(session, context, dap.stepIn(StepInArguments().apply { threadId = thread }))
  }

  override fun startStepOut(context: XSuspendContext?) = submit {
    awaitStep(session, context, dap.stepOut(StepOutArguments().apply { threadId = thread }))
  }

  override fun runToPosition(position: XSourcePosition, context: XSuspendContext?) {
    submit { breakpoints.runTo(position) }
    resume(context)
  }

  override fun resume(context: XSuspendContext?) = submit {
    await(dap.continue_(ContinueArguments().apply { threadId = thread }))
  }

  private fun end() {
    if (!closing.get())
      ApplicationManager.getApplication().invokeLater {
        if (!closing.get()) processHandler.detachProcess()
      }
  }

  private fun detachJava() {
    val java = javaSession ?: return
    if (java.isStopped || java.project.isDisposed) return
    val handler = java.debugProcess.processHandler
    val process = DebuggerManager.getInstance(java.project).getDebugProcess(handler)
    // Studio can publish the Java tab before JDI finishes connecting. Wait only after releasing LLDB.
    if (process != null && !process.isAttached && !process.isDetached) {
      val ready = CompletableFuture<Void>()
      val listener =
        object : DebugProcessListener {
          override fun processAttached(p: DebugProcess) {
            ready.complete(null)
          }

          override fun processDetached(p: DebugProcess, byUser: Boolean) {
            ready.complete(null)
          }
        }
      process.addDebugProcessListener(listener)
      try {
        if (!process.isAttached && !process.isDetached) {
          ready.completeOnTimeout(null, 10, TimeUnit.SECONDS).join()
        }
      } finally {
        process.removeDebugProcessListener(listener)
      }
    }
    // Closing the handler first can discard a pending VM dispose.
    if (process != null && process.isAttached) process.stop(false) else if (!handler.isProcessTerminated) handler.detachProcess()
  }

  override fun stopAsync(): Promise<Any> {
    if (closing.compareAndSet(false, true))
      queue.execute {
        try {
          if (::dap.isInitialized && adapter?.isAlive == true) {
            dap.disconnect(DisconnectArguments().apply { terminateDebuggee = false }).get(5, TimeUnit.SECONDS)
          }
        } catch (e: Exception) {
          LOG.warn(e)
        } finally {
          try {
            adapter?.destroy()
            target.close()
            // A cancelled or failed attach must not strand the app in Android's startup wait.
            releaseStartupWait()
          } finally {
            try {
              detachJava()
            } finally {
              finished.setResult(null)
            }
          }
        }
      }
    return finished
  }

  companion object {
    private val LOG = Logger.getInstance(NativeDebugProcess::class.java)

    internal fun loadStop(dap: IDebugProtocolServer, threadId: Int?): Pair<NativeStack, Array<NativeStack>>? {
      try {
        val stacks = await(dap.threads()).threads.map { NativeStack(dap, it) }.toTypedArray()
        val active = stacks.firstOrNull { it.thread == threadId } ?: stacks.firstOrNull() ?: return null
        await(active.load())
        return active to stacks
      } catch (failure: CompletionException) {
        // configurationDone can resume the attach SIGSTOP while its notification is queued.
        // LLDB may reject either request once the process is running.
        if ((failure.cause as? ResponseErrorException)?.responseError?.message == "notStopped") return null
        throw failure
      }
    }

    internal fun configureAttach(
      dap: IDebugProtocolServer,
      options: Map<String, Any>,
      ready: CompletableFuture<Void>,
      installBreakpoints: () -> Unit,
    ) {
      // LLDB 23 replies to attach only after configurationDone. The initialized event
      // invites breakpoint configuration regardless of when the reply arrives.
      val attached = dap.attach(options)
      attached.whenComplete { _, error -> if (error != null) ready.completeExceptionally(error) }
      await(ready)
      installBreakpoints()
      await(dap.configurationDone(ConfigurationDoneArguments()))
      await(attached)
    }

    internal fun quote(path: String) = "\"" + path.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    internal fun libraryMapping(packagePaths: String, abi: Abi, symbols: File): String? {
      val apk = packagePaths.lineSequence().firstOrNull { it.startsWith("package:/data/app/") && it.endsWith("/base.apk") } ?: return null
      val installed = apk.removePrefix("package:").removeSuffix("/base.apk") + "/lib/${abi.cpuArch}"
      return "target modules search-paths add ${quote(installed)} ${quote(symbols.path)}"
    }

    internal fun awaitStep(session: XDebugSession, context: XSuspendContext?, request: CompletableFuture<Void>) {
      try {
        await(request)
      } catch (failure: CompletionException) {
        val error = (failure.cause as? ResponseErrorException)?.responseError ?: throw failure
        if (session.isStopped) return
        // XDebugger clears the suspended stack before sending the step. LLDB can reject
        // it without resuming, e.g. when there is no executable return address at JNI.
        if (context != null && error.message != "notStopped") session.positionReached(context)
        val body = error.data as? Map<*, *>
        val detail = (body?.get("error") as? Map<*, *>)?.get("format") as? String
        session.reportMessage("LLDB could not step. ${detail ?: error.message}", MessageType.WARNING)
      }
    }

    internal fun <T> await(request: CompletableFuture<T>): T = request.orTimeout(30, TimeUnit.SECONDS).join()
  }
}
