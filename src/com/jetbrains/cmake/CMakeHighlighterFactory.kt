package com.jetbrains.cmake

import com.intellij.lang.BracePair
import com.intellij.lang.PairedBraceMatcher
import com.intellij.lexer.DelegateLexer
import com.intellij.lexer.Lexer
import com.intellij.openapi.fileTypes.*
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.tree.IElementType
import java.util.concurrent.ConcurrentHashMap

internal class CMakeBraceMatcher : PairedBraceMatcher {
  private val pairs =
    listOf("()", "{}", "[]").map { BracePair(punctuation.getValue(it[0]), punctuation.getValue(it[1]), false) }.toTypedArray()

  override fun getPairs() = pairs

  override fun isPairedBracesAllowedBeforeType(left: IElementType, context: IElementType?) = true

  override fun getCodeConstructStart(file: PsiFile, openingBraceOffset: Int) = openingBraceOffset
}

internal class CMakeHighlighterFactory : SyntaxHighlighterFactory() {
  override fun getSyntaxHighlighter(project: Project?, virtualFile: VirtualFile?): SyntaxHighlighter {
    val textMate = FileTypeManager.getInstance().findFileTypeByName("textmate")
    val colors = textMate?.let { getSyntaxHighlighter(it, project, virtualFile) }
    return object : SyntaxHighlighterBase() {
      override fun getHighlightingLexer(): Lexer = colors?.let { ScriptLexer(it.highlightingLexer) } ?: CMakeLexer()

      override fun getTokenHighlights(type: IElementType) =
        if (type is Scope && colors != null) colors.getTokenHighlights(type.original) else emptyArray()
    }
  }
}

// TextMate groups punctuation with nearby text. Keep its scopes for colors and expose
// individual delimiters to the platform, even in the middle of a single TextMate token.
private class Scope(val original: IElementType) : IElementType(original.toString(), CMakeLanguage)

private val scopes = ConcurrentHashMap<IElementType, Scope>()

private class ScriptLexer(colors: Lexer) : DelegateLexer(colors) {
  private val script = CMakeLexer()
  private var offset = 0

  override fun start(text: CharSequence, from: Int, to: Int, state: Int) {
    super.start(text, from, to, state)
    script.start(text, from, to, state)
    offset = from
  }

  override fun getTokenStart() = offset

  override fun getTokenEnd() = minOf(script.tokenEnd, delegate.tokenEnd)

  override fun getState() = if (script.state == 0 && offset == script.tokenStart && offset == delegate.tokenStart) delegate.state else 1

  override fun getTokenType(): IElementType? {
    val color = delegate.tokenType ?: return null
    val token = script.tokenType
    return if (token in punctuation.values) token else scopes.computeIfAbsent(color, ::Scope)
  }

  override fun advance() {
    offset = tokenEnd
    if (offset == script.tokenEnd) script.advance()
    if (offset == delegate.tokenEnd) delegate.advance()
  }
}
