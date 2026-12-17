package com.jetbrains.cmake

import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.model.Pointer
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.backend.documentation.*
import com.intellij.platform.backend.presentation.TargetPresentation
import com.intellij.psi.PsiFile

// The bundled tables contain names, short descriptions and command signatures from CMake 3.31.6.
internal object CMakeHelp {
  val commands by lazy { load("command") }
  val variables by lazy { load("variable") }
  val modules by lazy { load("module") }

  private fun load(kind: String): Map<String, HelpEntry> =
    requireNotNull(javaClass.getResourceAsStream("/cmake/$kind.tsv")).bufferedReader().useLines { lines ->
      lines
        .map { line ->
          val fields = line.split('\t')
          val name = fields.first()
          val signatures = if (kind == "command") fields.drop(2).ifEmpty { listOf("") } else emptyList()
          HelpEntry(name, fields[1], signatures)
        }
        .associateBy { it.name }
    }
}

internal class HelpEntry(val name: String, private val summary: String, val signatures: List<String>) : DocumentationTarget {
  override fun createPointer() = Pointer.hardPointer(this)

  override fun computePresentation() = TargetPresentation.builder(name).presentation()

  override fun computeDocumentation() =
    DocumentationResult.documentation(
      buildString {
        append("<div class='definition'><pre>")
        val definition = if (signatures.isEmpty()) name else signatures.joinToString("\n") { "$name($it)" }
        append(StringUtil.escapeXmlEntities(definition))
        append("</pre></div><div class='content'>")
        append(StringUtil.escapeXmlEntities(summary))
        append("</div>")
      },
    )
}

internal class CMakeDocumentation : DocumentationTargetProvider, LookupElementDocumentationTargetProvider, DumbAware {
  override fun documentationTarget(psiFile: PsiFile, element: LookupElement, offset: Int): DocumentationTarget? =
    if (psiFile.language == CMakeLanguage) element.`object` as? HelpEntry else null

  override fun documentationTargets(file: PsiFile, offset: Int): List<DocumentationTarget> {
    if (file.language != CMakeLanguage) return emptyList()
    val element = file.findElementAt(offset) ?: return emptyList()
    if (element.node.elementType == COMMENT) return emptyList()
    val call = element.parent as? CMakeCommand
    val word = element.text
    val entry =
      when {
        call == null || call.firstChild == element -> CMakeHelp.commands[word.lowercase()]
        word in CMakeHelp.variables -> CMakeHelp.variables[word]
        call.command == "include" && call.argumentIndex(offset) == 0 -> CMakeHelp.modules[word]
        call.command == "find_package" && call.argumentIndex(offset) == 0 -> CMakeHelp.modules["Find$word"]
        else -> CMakeHelp.commands[call.command]
      }
    return listOfNotNull(entry)
  }
}
