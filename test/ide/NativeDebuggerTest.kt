package org.aosstudio.test

import com.android.tools.ndk.debug.NativeDebugProcess
import com.android.tools.ndk.debug.NativeInspector
import com.android.tools.ndk.debug.ProcessAbi
import com.android.tools.ndk.run.editor.NativeAndroidDebuggerState
import com.intellij.openapi.ui.MessageType
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.frame.XSuspendContext
import java.io.EOFException
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.Executors
import org.eclipse.lsp4j.debug.InitializeRequestArguments
import org.eclipse.lsp4j.debug.StackTraceArguments
import org.eclipse.lsp4j.debug.StackTraceResponse
import org.eclipse.lsp4j.debug.ThreadsResponse
import org.eclipse.lsp4j.debug.launch.DSPLauncher
import org.eclipse.lsp4j.debug.services.IDebugProtocolClient
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.debug.json.DebugMessageJsonHandler
import org.eclipse.lsp4j.jsonrpc.messages.ResponseMessage
import org.jdom.Element

object NativeDebuggerTest {
  @JvmStatic
  fun main(args: Array<String>) {
    commandSettings()
    memoryViews()
    rejectedStepOut()
    val (tools, install, program, core) = args
    attachCore("$tools/bin/lldb-dap", program, core)
    rejectedAttach()
    for ((arch, app, symbols) in args.drop(4).chunked(3)) {
      val bits = if (arch == "arm64" || arch == "x86_64") 64 else 32
      val target = checkNotNull(ProcessAbi.from("$bits-bit ($arch)"))
      check(ProcessAbi.from(arch) == target && ProcessAbi.from(target.abi.toString()) == target)
      check(target.program == "app_process$bits" && target.linker == if (bits == 64) "linker64" else "linker")
      val server = target.server(Path.of(tools)).toFile()
      check(server.canExecute())
      // EI_CLASS and e_machine must agree with the application's ELF header.
      val executable = server.inputStream().use { it.readNBytes(20) }
      val library = File(app).inputStream().use { it.readNBytes(20) }
      check(listOf(4, 18, 19).all { executable[it] == library[it] }) { "Wrong lldb-server for $arch" }
      breakpointWithoutBuildId("$tools/bin/lldb", app, install, File(symbols), target)
    }
    check(ProcessAbi.from(null) == null && ProcessAbi.from("32-bit (arm64)") == null && ProcessAbi.from("riscv64") == null)
    println("NativeDebuggerTest passed")
  }

  private fun attachCore(adapter: String, program: String, core: String) {
    val ready = CompletableFuture<Void>()
    val client =
      object : IDebugProtocolClient {
        override fun initialized() {
          ready.complete(null)
        }
      }
    val process = ProcessBuilder(adapter).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    val executor = Executors.newCachedThreadPool()
    try {
      val launcher = DSPLauncher.createClientLauncher(client, process.inputStream, process.outputStream, executor) { it }
      launcher.startListening()
      val dap = launcher.remoteProxy
      NativeDebugProcess.await(
        dap.initialize(
          InitializeRequestArguments().apply {
            adapterID = "lldb-dap"
            pathFormat = "path"
            linesStartAt1 = true
            columnsStartAt1 = true
          },
        ),
      )
      // LLDB 23 defers the attach reply until configurationDone. A core needs no live breakpoints.
      NativeDebugProcess.configureAttach(dap, mapOf("program" to program, "coreFile" to core), ready) { check(ready.isDone) }
      val thread = NativeDebugProcess.await(dap.threads()).threads.first()
      staleStop(dap)
      val stack = NativeDebugProcess.await(dap.stackTrace(StackTraceArguments().apply { threadId = thread.id }))
      val frame = stack.stackFrames.first()
      check(frame.name == "bar" && frame.line == 4) { "Unexpected core frame: $frame" }
    } finally {
      process.destroy()
      executor.shutdownNow()
    }
  }

  private fun staleStop(dap: IDebugProtocolServer) {
    // The process can resume before the threads request or between threads and stackTrace.
    fun rejection(command: String, message: String): ResponseErrorException {
      val response =
        DebugMessageJsonHandler(emptyMap())
          .parseMessage(
            """{"command":"$command","request_seq":1,"seq":2,"success":false,"message":"$message","type":"response"}""",
          ) as ResponseMessage
      return ResponseErrorException(response.error)
    }
    var error = rejection("threads", "notStopped")
    val running =
      object : IDebugProtocolServer {
        override fun threads() = CompletableFuture.failedFuture<ThreadsResponse>(error)
      }
    check(NativeDebugProcess.loadStop(running, null) == null)
    val resumed =
      object : IDebugProtocolServer {
        override fun threads() = dap.threads()

        override fun stackTrace(args: StackTraceArguments) =
          CompletableFuture.failedFuture<StackTraceResponse>(rejection("stackTrace", "notStopped"))
      }
    check(NativeDebugProcess.loadStop(resumed, null) == null)
    error = rejection("threads", "failed to retrieve threads from process")
    val failure = runCatching { NativeDebugProcess.loadStop(running, null) }.exceptionOrNull()
    check(failure is CompletionException && failure.cause === error)
  }

  private fun rejectedAttach() {
    // A rejected attach can fail before the adapter sends initialized.
    val error = EOFException()
    val rejected =
      object : IDebugProtocolServer {
        override fun attach(args: Map<String, Any>) = CompletableFuture.failedFuture<Void>(error)
      }
    val failure = runCatching {
      NativeDebugProcess.configureAttach(rejected, emptyMap(), CompletableFuture()) { error("Unexpected configuration") }
    }
      .exceptionOrNull()
    check(failure is CompletionException && failure.cause === error)
  }

  private fun memoryViews() {
    // Android memory is little-endian. The same bytes can be unsigned pixels or signed samples.
    val bytes = byteArrayOf(-1, 0, 0, -128, 0, -1, 0, -1)
    check(NativeInspector.array(bytes, 4, "int16").lines().map { it.substringAfterLast(' ').toInt() } == listOf(255, -32768, -256, -256))
    val rgba = NativeInspector.image(bytes, 1, 2, "RGBA")
    check(rgba.getRGB(0, 0) == 0x80ff0000.toInt())
    check(rgba.getRGB(0, 1) == 0xff00ff00.toInt())
  }

  private fun commandSettings() {
    // Studio stores each command separately. Loading another configuration must replace both lists.
    val xml = Element("debugger")
    xml.addContent(Element("startup_commands").setAttribute("startup_commands_attr", "command alias whereami frame info"))
    xml.addContent(Element("post_attach_commands").setAttribute("post_attach_commands_attr", "process status"))
    val state = NativeAndroidDebuggerState()
    state.readExternal(xml)
    check(state.getUserStartupCommands() == listOf("command alias whereami frame info"))
    check(state.getUserPostAttachCommands() == listOf("process status"))
    val commands = listOf("whereami", "frame select 1", "whereami")
    state.setUserPostAttachCommands(commands)
    state.writeExternal(xml)
    state.readExternal(xml)
    check(state.getUserPostAttachCommands() == commands)
    state.readExternal(Element("debugger"))
    check(state.getUserStartupCommands().isEmpty() && state.getUserPostAttachCommands().isEmpty())
  }

  private fun breakpointWithoutBuildId(lldb: String, app: String, install: String, symbols: File, target: ProcessAbi) {
    val packages = "package:$install/split_config.${target.abi}.apk\npackage:$install/base.apk"
    val mapping = checkNotNull(NativeDebugProcess.libraryMapping(packages, target.abi, symbols))
    val name = "Java_sample_Native_${target.abi.cpuArch}"
    val process =
      ProcessBuilder(
          lldb,
          "--batch",
          "--no-lldbinit",
          "-o",
          "target create --arch ${target.triple} \"$app\"",
          "-o",
          "breakpoint set -n $name",
          "-o",
          mapping,
          "-o",
          "breakpoint list",
        )
        .redirectErrorStream(true)
        .start()
    val output = process.inputStream.bufferedReader().use { it.readText() }
    check(
      process.waitFor() == 0 &&
        output.lineSequence().any {
          "libsample.so" in it && name in it && "symbols.cpp:" in it
        },
    ) {
      output
    }
  }

  private fun rejectedStepOut() {
    val context = object : XSuspendContext() {}
    var paused: XSuspendContext? = null
    var warning: String? = null
    val type = XDebugSession::class.java
    val session =
      Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
        when (method.name) {
          "isStopped" -> false
          "positionReached" -> paused = args[0] as XSuspendContext
          "reportMessage" -> {
            check(args[1] == MessageType.WARNING)
            warning = args[0] as String
          }
          else -> error("Unexpected debugger action $method")
        }
      } as XDebugSession

    // LLDB omits the top-level message and puts the reason in body.error.format.
    val reason = "Could not create return address breakpoint."
    val response =
      DebugMessageJsonHandler(emptyMap())
        .parseMessage(
          """{"body":{"error":{"format":"$reason","id":3,"showUser":true}},
               "command":"stepOut","request_seq":1,"seq":0,"success":false,"type":"response"}""",
        ) as ResponseMessage
    val rejection = ResponseErrorException(response.error)
    NativeDebugProcess.awaitStep(session, context, CompletableFuture.failedFuture(rejection))
    check(paused === context && reason in warning.orEmpty())

    paused = null
    val disconnected = EOFException()
    val failure = runCatching {
      NativeDebugProcess.awaitStep(session, context, CompletableFuture.failedFuture(disconnected))
    }
      .exceptionOrNull()
    check(failure is CompletionException && failure.cause === disconnected && paused == null)
  }
}
