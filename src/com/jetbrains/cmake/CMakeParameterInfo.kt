package com.jetbrains.cmake

import com.intellij.lang.parameterInfo.*
import com.intellij.openapi.project.DumbAware

internal class CMakeParameterInfo : ParameterInfoHandler<CMakeCommand, String>, DumbAware {
  private fun callAt(context: ParameterInfoContext): CMakeCommand? {
    val offset = context.offset
    if (offset == 0) return null
    val call = context.file.findElementAt(offset - 1)?.parent as? CMakeCommand ?: return null
    val open = call.node.findChildByType(punctuation.getValue('(')) ?: return null
    if (offset <= open.startOffset || (call.node.elementType == COMMAND && offset >= call.textRange.endOffset)) return null
    return call
  }

  override fun findElementForParameterInfo(context: CreateParameterInfoContext): CMakeCommand? {
    val call = callAt(context) ?: return null
    val help = CMakeHelp.commands[call.command] ?: return null
    val first = call.arguments().firstOrNull()?.value
    val matching = help.signatures.filter { it.substringBefore(' ') == first }
    context.itemsToShow = matching.ifEmpty { help.signatures }.map { "${help.name}($it)" }.toTypedArray()
    return call
  }

  override fun showParameterInfo(element: CMakeCommand, context: CreateParameterInfoContext) {
    val open = element.node.findChildByType(punctuation.getValue('(')) ?: return
    context.showHint(element, open.startOffset, this)
  }

  override fun findElementForUpdatingParameterInfo(context: UpdateParameterInfoContext) = callAt(context)

  override fun updateParameterInfo(parameterOwner: CMakeCommand, context: UpdateParameterInfoContext) {
    if (parameterOwner != context.parameterOwner) return context.removeHint()
    val index = parameterOwner.argumentIndex(context.offset)
    if (parameterOwner.command == "include" && index > 0) {
      // OPTIONAL can be omitted, and RESULT_VARIABLE consumes the next argument.
      val args = parameterOwner.arguments().map { it.value }.toList()
      context.setCurrentParameter(
        when {
          args.getOrNull(index - 1) == "RESULT_VARIABLE" -> 3
          args.getOrNull(index) == "RESULT_VARIABLE" -> 2
          args.getOrNull(index) == "NO_POLICY_SCOPE" -> 4
          else -> index
        },
      )
    } else context.setCurrentParameter(index)
  }

  override fun updateUI(signature: String, context: ParameterInfoUIContext) {
    val parameters = Regex("""[^\s()]+""").findAll(signature).drop(1).toList()
    val current = parameters.getOrNull(context.currentParameterIndex) ?: parameters.lastOrNull()?.takeIf { "..." in it.value }
    context.setupUIComponentPresentation(
      signature,
      current?.range?.first ?: -1,
      current?.range?.last?.plus(1) ?: -1,
      false,
      false,
      false,
      context.defaultParameterColor,
    )
  }
}
