package com.android.tools.ndk.debug

import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.XSourcePosition
import com.intellij.xdebugger.breakpoints.*
import java.util.concurrent.Executor
import org.eclipse.lsp4j.debug.*
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer

internal class NativeBreakpoints(private val session: XDebugSession, private val queue: Executor) :
  XBreakpointHandler<XLineBreakpoint<XBreakpointProperties<*>>>(NativeBreakpointType::class.java) {
  private val paths = linkedMapOf<XLineBreakpoint<*>, String>()
  private val ids = mutableMapOf<Int, XLineBreakpoint<*>>()
  private lateinit var dap: IDebugProtocolServer
  private var temporary: XSourcePosition? = null

  override fun registerBreakpoint(point: XLineBreakpoint<XBreakpointProperties<*>>) {
    val path = VfsUtilCore.urlToPath(point.fileUrl)
    queue.execute {
      paths[point] = path
      if (::dap.isInitialized) update(path)
    }
  }

  override fun unregisterBreakpoint(point: XLineBreakpoint<XBreakpointProperties<*>>, temporary: Boolean) {
    queue.execute {
      val path = paths.remove(point)
      ids.values.removeIf { it === point }
      if (::dap.isInitialized && path != null) update(path)
    }
  }

  fun install(server: IDebugProtocolServer) {
    dap = server
    paths.values.toSet().forEach(::update)
  }

  fun runTo(position: XSourcePosition?) {
    val previous = temporary
    temporary = position
    if (previous != null) update(previous.file.path)
    if (position != null) update(position.file.path)
  }

  // DAP replaces every breakpoint in a source file in one request.
  private fun update(path: String) {
    val points = paths.filterValues { it == path }.keys
    val lines =
      points.mapTo(mutableListOf()) { point ->
        SourceBreakpoint().apply {
          line = point.line + 1
          condition = point.conditionExpression?.expression
        }
      }
    val temp = temporary
    if (temp != null && temp.file.path == path) {
      lines.add(SourceBreakpoint().apply { line = temp.line + 1 })
    }
    val args =
      SetBreakpointsArguments().apply {
        source = Source().apply { this.path = path }
        breakpoints = lines.toTypedArray()
      }
    val response = NativeDebugProcess.await(dap.setBreakpoints(args)).breakpoints
    ids.values.removeAll(points)
    points.forEachIndexed { index, point ->
      val result = response[index]
      result.id?.let { ids[it] = point }
      present(point, result)
    }
  }

  fun changed(result: Breakpoint) {
    ids[result.id]?.let { present(it, result) }
  }

  fun hit(hits: Array<Int>?): XLineBreakpoint<*>? = hits?.firstNotNullOfOrNull { ids[it] }

  private fun present(point: XLineBreakpoint<*>, result: Breakpoint) {
    if (result.isVerified) session.setBreakpointVerified(point) else session.updateBreakpointPresentation(point, null, result.message)
  }
}
