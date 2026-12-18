package com.jetbrains.cidr.lang

import com.intellij.codeInsight.completion.*
import com.intellij.codeInsight.editorActions.enter.EnterHandlerDelegate
import com.intellij.codeInsight.editorActions.enter.EnterHandlerDelegate.Result
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.actionSystem.EditorActionHandler
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.Ref
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile

private val docPrefixes = listOf("/**", "/*!", "///", "//!")

private fun PsiFile.docPrefix(offset: Int): String? {
  val comment = findElementAt(offset - 1) as? PsiComment ?: return null
  return docPrefixes.firstOrNull { comment.node.chars.startsWith(it) }
}

internal class DoxygenCompletion : CompletionContributor(), DumbAware {
  private val command = Regex("""[@\\](\w*)$""")
  private val tags =
    listOf(
      "brief",
      "details",
      "param",
      "tparam",
      "return",
      "retval",
      "throws",
      "note",
      "warning",
      "see",
      "ref",
      "code",
      "endcode",
      "deprecated",
      "since",
      "example",
      "file",
      "class",
      "ingroup",
      "copydoc",
    )

  override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
    if (parameters.completionType != CompletionType.BASIC) return
    val file = parameters.originalFile
    val end = parameters.offset
    if (file.docPrefix(end) == null) return
    val prefix = command.find(file.viewProvider.contents.subSequence((end - 32).coerceAtLeast(0), end)) ?: return
    val suggestions = result.withPrefixMatcher(prefix.groupValues[1])
    for (tag in tags) suggestions.addElement(LookupElementBuilder.create(tag).withTypeText("Doxygen"))
  }
}

internal class DoxygenEnter : EnterHandlerDelegate {
  override fun preprocessEnter(
    file: PsiFile,
    editor: Editor,
    caretOffset: Ref<Int>,
    caretAdvance: Ref<Int>,
    dataContext: DataContext,
    originalHandler: EditorActionHandler?,
  ): Result {
    if (file.fileType != OCFileType) return Result.Continue
    val doc = editor.document
    val offset = caretOffset.get()
    val line = doc.getLineNumber(offset)
    val end = doc.getLineEndOffset(line)
    val text = doc.charsSequence
    val before = text.subSequence(doc.getLineStartOffset(line), offset).toString()
    val indent = before.takeWhile { it.isWhitespace() }
    val body = before.drop(indent.length)
    if (!body.startsWith('*') && docPrefixes.none { body.startsWith(it) }) return Result.Continue
    PsiDocumentManager.getInstance(file.project).commitDocument(doc)
    val prefix = file.docPrefix(offset) ?: return Result.Continue
    val continuation =
      when {
        prefix.startsWith("//") -> "\n$indent$prefix "
        body.startsWith('*') -> "\n$indent* "
        else -> "\n$indent * "
      }
    val after = text.subSequence(offset, end).toString().trim()
    if (body == prefix && prefix.startsWith("/*") && (after.isEmpty() || after == "*/")) {
      val next = text.subSequence(end, minOf(text.length, end + 1024))
      val tags = functionTags(next).joinToString("") { continuation + it }
      val close = if (after.isEmpty() && next.trimStart().startsWith('*')) "" else "$tags\n$indent */"
      doc.replaceString(offset, end, "$continuation$close")
    } else {
      if (body.endsWith("*/") || after.startsWith("*/")) return Result.Continue
      doc.insertString(offset, continuation)
    }
    editor.caretModel.moveToOffset(offset + continuation.length)
    return Result.Stop
  }

  // Only infer tags for simple declarations. Leave nested declarators to the author.
  private val signature = Regex("""^\s*([\w:*&<> \t]+[\s*&])\w+\s*\(([^(){};]*)\)""")
  private val named = Regex("""(.+[\s*&])(\w+)(?:\[\d*])?""")
  private val qualifiers = setOf("const", "volatile", "unsigned", "signed", "long", "short")

  private fun functionTags(text: CharSequence): List<String> {
    val match = signature.find(text) ?: return emptyList()
    val result = match.groupValues[1].trim().substringAfterLast(' ')
    val params = match.groupValues[2]
    val tags = mutableListOf<String>()
    if ('"' !in params && '\'' !in params) {
      var depth = 0
      for (param in params.split(',')) {
        depth += param.count { it == '<' } - param.count { it == '>' }
        if (depth != 0) continue
        val name = named.matchEntire(param.substringBefore('=').trim()) ?: continue
        if (name.groupValues[1].trim() !in qualifiers) tags.add("@param ${name.groupValues[2]}")
      }
    }
    if (result != "void") tags.add("@return")
    return tags
  }
}
