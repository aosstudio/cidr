package org.aosstudio.test

import com.android.tools.ndk.debug.NativeDebugProcess
import com.android.tools.ndk.debug.ProcessAbi
import com.intellij.openapi.ui.MessageType
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.frame.XSuspendContext
import java.io.EOFException
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.debug.json.DebugMessageJsonHandler
import org.eclipse.lsp4j.jsonrpc.messages.ResponseMessage

object NativeDebuggerTest {
  @JvmStatic
  fun main(args: Array<String>) {
    rejectedStepOut()
    val (tools, install) = args
    for ((arch, app, symbols) in args.drop(2).chunked(3)) {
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
