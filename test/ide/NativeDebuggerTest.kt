package org.aosstudio.test

import com.android.tools.ndk.debug.NativeDebugProcess
import com.intellij.openapi.ui.MessageType
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.frame.XSuspendContext
import java.io.EOFException
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.debug.json.DebugMessageJsonHandler
import org.eclipse.lsp4j.jsonrpc.messages.ResponseMessage

object NativeDebuggerTest {
  @JvmStatic
  fun main(args: Array<String>) {
    rejectedStepOut()
    val (lldb, app, install, symbols) = args
    breakpointWithoutBuildId(lldb, app, install, File(symbols))
    println("NativeDebuggerTest passed")
  }

  private fun breakpointWithoutBuildId(lldb: String, app: String, install: String, symbols: File) {
    val packages = "package:$install/split_config.x86_64.apk\npackage:$install/base.apk"
    val mapping = checkNotNull(NativeDebugProcess.libraryMapping(packages, symbols))
    val process =
      ProcessBuilder(
          lldb,
          "--batch",
          "--no-lldbinit",
          app,
          "-o",
          "breakpoint set -n Java_sample_Native_x86_64",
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
          "libsample.so" in it && "Java_sample_Native_x86_64" in it && "symbols.cpp:" in it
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
