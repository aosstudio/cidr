package com.android.tools.ndk.debug

import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.ColoredTextContainer
import com.intellij.ui.SimpleTextAttributes
import com.intellij.xdebugger.XDebuggerUtil
import com.intellij.xdebugger.XSourcePosition
import com.intellij.xdebugger.evaluation.XDebuggerEvaluator
import com.intellij.xdebugger.frame.*
import java.util.concurrent.CompletableFuture
import org.eclipse.lsp4j.debug.*
import org.eclipse.lsp4j.debug.Thread as DebugThread
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer

internal class NativeStack(private val dap: IDebugProtocolServer, info: DebugThread) : XExecutionStack("${info.name} (${info.id})") {
  val thread = info.id
  private val frames by lazy {
    val request = StackTraceArguments().apply { threadId = thread }
    dap.stackTrace(request).thenApply { response -> response.stackFrames.map { Frame(it) } }
  }

  fun load(): CompletableFuture<*> = frames

  override fun getTopFrame(): XStackFrame? = frames.getNow(emptyList()).firstOrNull()

  override fun computeStackFrames(first: Int, container: XStackFrameContainer) {
    frames.whenComplete { list, error ->
      if (container.isObsolete) return@whenComplete
      if (error != null) container.errorOccurred(error.toString()) else container.addStackFrames(list.drop(first), true)
    }
  }

  inner class Frame(val frame: StackFrame) : XStackFrame() {
    val adapter
      get() = dap

    fun address(input: String, instruction: Boolean): CompletableFuture<String> {
      if (input.isBlank() && instruction) {
        frame.instructionPointerReference?.let {
          return CompletableFuture.completedFuture(it)
        }
      }
      if (input.isBlank()) return CompletableFuture.failedFuture(IllegalArgumentException("Enter an address or pointer expression."))
      if (input.matches(Regex("0[xX][0-9a-fA-F]+"))) return CompletableFuture.completedFuture(input)
      val args =
        EvaluateArguments().apply {
          expression = "(void *)($input)"
          frameId = frame.id
          context = "watch"
        }
      return dap.evaluate(args).thenApply { response ->
        Regex("0x[0-9a-fA-F]+").find(response.result)?.value ?: error("No address for $input")
      }
    }

    private val position =
      frame.source
        ?.path
        ?.let { LocalFileSystem.getInstance().findFileByPath(it) }
        ?.takeIf { frame.line > 0 }
        ?.let { XDebuggerUtil.getInstance().createPosition(it, frame.line - 1) }

    override fun getSourcePosition(): XSourcePosition? = position

    override fun customizePresentation(component: ColoredTextContainer) {
      component.append(frame.name, SimpleTextAttributes.REGULAR_ATTRIBUTES)
      if (position != null) {
        component.append(" ${position.file.name}:${frame.line}", SimpleTextAttributes.GRAY_ATTRIBUTES)
      }
    }

    override fun computeChildren(node: XCompositeNode) {
      val args = ScopesArguments().apply { frameId = frame.id }
      dap.scopes(args).whenComplete { response, error ->
        if (node.isObsolete) return@whenComplete
        if (error != null) {
          node.setErrorMessage(error.toString())
          return@whenComplete
        }
        response.scopes
          .firstOrNull { it.presentationHint == "registers" || it.name == "Registers" }
          ?.let { registers ->
            val group =
              object : XValueGroup("Registers") {
                override fun computeChildren(node: XCompositeNode) = variables(registers.variablesReference, node)
              }
            node.addChildren(XValueChildrenList.bottomGroup(group), false)
          }
        val scope = response.scopes.firstOrNull { it.presentationHint == "locals" || it.name == "Locals" }
        if (scope != null) variables(scope.variablesReference, node) else node.addChildren(XValueChildrenList.EMPTY, true)
      }
    }

    override fun getEvaluator() =
      object : XDebuggerEvaluator() {
        override fun evaluate(expression: String, callback: XEvaluationCallback, source: XSourcePosition?) {
          val args =
            EvaluateArguments().apply {
              this.expression = expression
              frameId = frame.id
              context = "watch"
            }
          dap.evaluate(args).whenComplete { result, error ->
            if (error != null) callback.errorOccurred(error.toString())
            else callback.evaluated(Value(expression, result.type, result.result, result.variablesReference))
          }
        }
      }
  }

  private fun variables(reference: Int, node: XCompositeNode) {
    val args = VariablesArguments().apply { variablesReference = reference }
    dap.variables(args).whenComplete { response, error ->
      if (node.isObsolete) return@whenComplete
      if (error != null) {
        node.setErrorMessage(error.toString())
        return@whenComplete
      }
      val children = XValueChildrenList()
      for (variable in response.variables) {
        children.add(Value(variable.name, variable.type, variable.value, variable.variablesReference))
      }
      node.addChildren(children, true)
    }
  }

  private inner class Value(
    name: String,
    private val type: String?,
    private val value: String,
    private val reference: Int,
  ) : XNamedValue(name) {
    override fun computePresentation(node: XValueNode, place: XValuePlace) {
      node.setPresentation(null, type, value, reference != 0)
    }

    override fun computeChildren(node: XCompositeNode) = variables(reference, node)
  }
}
