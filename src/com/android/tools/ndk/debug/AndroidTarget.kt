package com.android.tools.ndk.debug

import com.android.ddmlib.Client
import com.android.ddmlib.ClientData
import com.android.ddmlib.CollectingOutputReceiver
import com.android.ddmlib.IDevice
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.io.FileUtil
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.net.NetUtils
import com.sun.jdi.Bootstrap
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Owns one run-as server, its ADB forward and the executable images for this device. */
internal class AndroidTarget(private val client: Client) : AutoCloseable {
  private val device = client.device
  private val name = "lldb-${UUID.randomUUID()}"
  private val runAs = "run-as ${client.clientData.packageName} "
  private val staging = "/data/local/tmp/$name"
  private val ready = CompletableFuture<Void>()
  private val server =
    object : CollectingOutputReceiver() {
      override fun addOutput(data: ByteArray, offset: Int, length: Int) {
        super.addOutput(data, offset, length)
        // --pipe writes the bound socket name followed by NUL, before accepting LLDB.
        if ("$name\u0000" in output) ready.complete(null)
      }
    }
  private var port = 0
  private var images: Path? = null
  private var deployed = false

  private fun output(command: String): String {
    val receiver = CollectingOutputReceiver()
    device.executeShellCommand(command, receiver, 10, TimeUnit.SECONDS)
    return receiver.output.trim()
  }

  private fun shell(command: String) {
    val result = output(command)
    if (result.isNotEmpty()) throw IOException(result)
  }

  fun packagePaths() = output("pm path ${client.clientData.packageName}")

  fun prepare(directory: Path, binary: Path): Path {
    Files.createDirectories(directory)
    val local = Files.createTempDirectory(directory, "lldb-")
    images = local
    // LLDB's POSIX dynamic loader needs both images to resolve libraries mapped from APKs.
    for (file in listOf("app_process64", "linker64")) {
      device.pullFile("/system/bin/$file", local.resolve(file).toString())
    }
    if (!client.isValid) throw IOException("Application exited before attach")
    try {
      device.pushFile(binary.toString(), staging)
      deployed = true
      shell("${runAs}cp $staging ./$name")
      shell("${runAs}chmod 700 ./$name")
    } finally {
      cleanup("rm -f $staging")
    }
    return local
  }

  fun start(): Int {
    val local = NetUtils.findAvailableSocketPort()
    device.createForward(local, name, IDevice.DeviceUnixSocketNamespace.ABSTRACT)
    port = local
    val pid = client.clientData.pid
    AppExecutorUtil.getAppExecutorService().execute {
      try {
        device.executeShellCommand(
          "${runAs}./$name gdbserver --pipe 1 unix-abstract://$name --attach $pid",
          server,
          0,
          TimeUnit.SECONDS,
        )
        ready.completeExceptionally(IOException("lldb-server exited. ${server.output}"))
      } catch (failure: Exception) {
        ready.completeExceptionally(failure)
      }
    }
    ready.get(15, TimeUnit.SECONDS)
    return port
  }

  // Android's -D waits for a JDWP connection. Release it after LLDB installs pending breakpoints.
  fun releaseWait() {
    if (client.clientData.debuggerConnectionStatus != ClientData.DebuggerStatus.WAITING) return
    val socket = Bootstrap.virtualMachineManager().attachingConnectors().first { it.name() == "com.sun.jdi.SocketAttach" }
    val args = socket.defaultArguments()
    args.getValue("hostname").setValue("127.0.0.1")
    args.getValue("port").setValue(client.debuggerListenPort.toString())
    args.getValue("timeout").setValue("10000")
    val vm = socket.attach(args)
    try {
      // ART polls for an active debugger before sending VMStart. Older runtimes may omit VMStart.
      vm.version()
      vm.eventQueue().remove(1500)
      vm.resume()
    } finally {
      vm.dispose()
    }
  }

  private fun cleanup(command: String) {
    try {
      shell(command)
    } catch (e: Exception) {
      LOG.warn(e)
    }
  }

  override fun close() {
    server.cancel()
    if (port != 0) {
      try {
        device.removeForward(port)
      } catch (e: Exception) {
        LOG.warn(e)
      }
    }
    if (deployed) cleanup("${runAs}rm -f ./$name")
    images?.let { FileUtil.delete(it.toFile()) }
  }

  private companion object {
    val LOG = Logger.getInstance(AndroidTarget::class.java)
  }
}
