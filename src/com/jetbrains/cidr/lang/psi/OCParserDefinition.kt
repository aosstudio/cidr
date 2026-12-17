package com.jetbrains.cidr.lang.psi

import com.intellij.extapi.psi.ASTWrapperPsiElement
import com.intellij.lang.*
import com.intellij.lexer.Lexer
import com.intellij.lexer.LexerBase
import com.intellij.openapi.project.Project
import com.intellij.psi.*
import com.intellij.psi.tree.*
import com.jetbrains.cidr.lang.OCLanguage
import com.jetbrains.cidr.lang.jni.JniExport
import java.util.regex.Matcher
import java.util.regex.Pattern

// Expose preprocessor nodes and source positions to the IDE. clangd handles C/C++ semantics.
class OCParserDefinition : ParserDefinition {
  override fun getFileNodeType() = FILE

  override fun createFile(provider: FileViewProvider): PsiFile =
    if (provider.virtualFile.getUserData(OCCodeFragment.CONTEXT) == null) OCFileImpl(provider) else OCFileImpl.Fragment(provider)

  override fun getCommentTokens(): TokenSet = TokenSet.create(COMMENT)

  override fun getStringLiteralElements(): TokenSet = TokenSet.EMPTY

  override fun createElement(node: ASTNode): PsiElement = if (node.elementType == EXPORT) JniExport(node) else Directive(node)

  override fun createLexer(project: Project?): Lexer = SourceLexer()

  override fun createParser(project: Project?) = PsiParser { type, builder ->
    val root = builder.mark()
    while (!builder.eof()) {
      val token = builder.tokenType
      val marker = if (token == DIRECTIVE || token == EXPORT) builder.mark() else null
      builder.advanceLexer()
      if (marker != null) marker.done(token!!)
    }
    root.done(type)
    builder.treeBuilt
  }

  private class Directive(node: ASTNode) : ASTWrapperPsiElement(node), OCDirective

  private class SourceLexer : LexerBase() {
    private lateinit var buffer: CharSequence
    private lateinit var matcher: Matcher
    private var end = 0
    private var start = 0
    private var limit = 0
    private var type: IElementType? = null

    override fun start(text: CharSequence, from: Int, to: Int, state: Int) {
      buffer = text
      end = to
      matcher = TOKENS.matcher(text).region(from, to)
      advance()
    }

    override fun advance() {
      if (!matcher.find()) {
        start = end
        limit = end
        type = null
        return
      }
      start = matcher.start()
      limit = matcher.end()
      type =
        when {
          matcher.start(1) >= 0 -> TokenType.WHITE_SPACE
          matcher.start(2) >= 0 -> COMMENT
          matcher.start(3) >= 0 -> DIRECTIVE
          matcher.start(4) >= 0 -> EXPORT
          else -> TEXT
        }
    }

    override fun getState() = 0

    override fun getTokenType() = type

    override fun getTokenStart() = start

    override fun getTokenEnd() = limit

    override fun getBufferEnd() = end

    override fun getBufferSequence() = buffer
  }

  private companion object {
    val FILE = IFileElementType(OCLanguage)
    val DIRECTIVE = IElementType("DIRECTIVE", OCLanguage)
    val EXPORT = IElementType("JNI_EXPORT", OCLanguage)
    val COMMENT = IElementType("COMMENT", OCLanguage)
    val TEXT = IElementType("TEXT", OCLanguage)
    val TOKENS =
      Pattern.compile(
        """(\s+)|(//[^\n]*|/\*[\s\S]*?(?:\*/|\z))|(#[^\n]*)|""" +
          """(Java_\w++)(?=\s*\(\s*JNIEnv\s*\*[^();{}]*\)\s*(?:noexcept\s*)?\{)|""" +
          """R"([^\s()\\]{0,16})\([\s\S]*?\)\5"|"(?:[^"\\\n]++|\\.)*+"?|[^/"#*\s]++|.""",
      )
  }
}
