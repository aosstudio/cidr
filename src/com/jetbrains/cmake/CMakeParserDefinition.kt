package com.jetbrains.cmake

import com.intellij.extapi.psi.PsiFileBase
import com.intellij.lang.*
import com.intellij.lexer.EmptyLexer
import com.intellij.lexer.Lexer
import com.intellij.lexer.LexerBase
import com.intellij.openapi.project.Project
import com.intellij.psi.*
import com.intellij.psi.tree.*
import java.util.regex.Matcher
import java.util.regex.Pattern

internal val COMMAND = IElementType("COMMAND", CMakeLanguage)
private val SYMBOL = IElementType("SYMBOL", CMakeLanguage)
private val BLOCK = IElementType("BLOCK", CMakeLanguage)
private val INCOMPLETE_COMMAND = IElementType("INCOMPLETE_COMMAND", CMakeLanguage)
private val WORD = IElementType("WORD", CMakeLanguage)
internal val COMMENT = IElementType("COMMENT", CMakeLanguage)
private val LITERAL = IElementType("LITERAL", CMakeLanguage)
internal val punctuation = "(){}[]".associateWith { IElementType(it.toString(), CMakeLanguage) }

// An escaped character and a quoted or bracket argument cannot terminate a command.
private val tokens =
  Pattern.compile(
    """(\s++)|#?\[(=*)\[.*?(?:]\2]|\z)|#[^\n]*|\\.|[a-zA-Z_]\w*|.""",
    Pattern.DOTALL,
  )
// Quoted arguments still expand variables. Bracket arguments are entirely literal.
private val quoted = Pattern.compile("""[^"\\{}]++|\\.|.""", Pattern.DOTALL)

internal class CMakeLexer : LexerBase() {
  private lateinit var buffer: CharSequence
  private lateinit var matcher: Matcher
  private var type: IElementType? = null
  private var inQuote = false
  private var tokenState = 0

  override fun start(text: CharSequence, from: Int, to: Int, state: Int) {
    buffer = text
    inQuote = state != 0
    matcher = tokens.matcher(text).region(from, to)
    advance()
  }

  override fun advance() {
    tokenState = if (inQuote) 1 else 0
    val pattern = if (inQuote) quoted else tokens
    if (matcher.pattern() != pattern) matcher.usePattern(pattern)
    if (!matcher.find()) {
      type = null
      return
    }
    val first = buffer[matcher.start()]
    type =
      when {
        first == '"' -> {
          inQuote = !inQuote
          LITERAL
        }
        inQuote -> if (first == '{' || first == '}') punctuation.getValue(first) else LITERAL
        first == '#' -> COMMENT
        matcher.start(1) >= 0 -> TokenType.WHITE_SPACE
        matcher.start(2) >= 0 -> LITERAL
        else -> punctuation[first] ?: WORD
      }
  }

  override fun getTokenType() = type

  override fun getState() = tokenState

  override fun getTokenStart() = if (type == null) bufferEnd else matcher.start()

  override fun getTokenEnd() = if (type == null) bufferEnd else matcher.end()

  override fun getBufferEnd() = matcher.regionEnd()

  override fun getBufferSequence() = buffer
}

internal open class CMakeCacheParserDefinition(private val language: Language = CMakeCacheLanguage) : ParserDefinition {
  private val file = IFileElementType(language)

  override fun getFileNodeType() = file

  override fun createFile(provider: FileViewProvider): PsiFile =
    object : PsiFileBase(provider, language) {
      override fun getFileType() = provider.fileType
    }

  override fun createElement(node: ASTNode): PsiElement =
    when (node.elementType) {
      SYMBOL -> CMakeSymbol(node)
      BLOCK -> CMakeBlock(node)
      else -> CMakeCommand(node)
    }

  override fun getCommentTokens(): TokenSet = TokenSet.EMPTY

  override fun getStringLiteralElements(): TokenSet = TokenSet.EMPTY

  override fun createLexer(project: Project?): Lexer = EmptyLexer()

  override fun createParser(project: Project?) = PsiParser { type, builder ->
    val root = builder.mark()
    parseItems(builder)
    root.done(type)
    builder.treeBuilt
  }

  protected open fun parseItems(builder: PsiBuilder) {
    while (!builder.eof()) builder.advanceLexer()
  }
}

internal class CMakeParserDefinition : CMakeCacheParserDefinition(CMakeLanguage) {
  override fun getCommentTokens() = TokenSet.create(COMMENT)

  override fun getStringLiteralElements() = TokenSet.create(LITERAL)

  override fun createLexer(project: Project?) = CMakeLexer()

  override fun parseItems(builder: PsiBuilder) {
    val stack = ArrayDeque<Pair<String, PsiBuilder.Marker>>()
    while (!builder.eof()) {
      if (builder.tokenType != WORD || builder.lookAhead(1) != punctuation['(']) {
        val unexpected = builder.mark()
        builder.advanceLexer()
        unexpected.error("Expected a CMake command followed by '('")
        continue
      }
      val name = builder.tokenText!!.lowercase()
      val expected =
        when (name) {
          "else",
          "elseif" -> "if"
          else -> name.removePrefix("end").takeIf { name.startsWith("end") && it in blocks }
        }
      if (expected != null && stack.lastOrNull()?.first != expected) builder.error("Unexpected $name()")
      if (name in blocks) stack.addLast(name to builder.mark())
      val command = builder.mark()
      builder.advanceLexer()
      builder.advanceLexer()
      if (name in declarations && parseSymbol(builder) && (name == "function" || name == "macro")) {
        while (parseSymbol(builder)) {
          /* formal parameters */
        }
      }
      var depth = 1
      while (depth > 0 && !builder.eof()) {
        when (builder.tokenType) {
          punctuation['('] -> depth++
          punctuation[')'] -> depth--
        }
        builder.advanceLexer()
      }
      if (depth > 0) builder.error("Expected ')' to close $name()")
      command.done(if (depth == 0) COMMAND else INCOMPLETE_COMMAND)
      if (name.startsWith("end") && stack.lastOrNull()?.first == name.substring(3)) stack.removeLast().second.done(BLOCK)
    }
    while (stack.isNotEmpty()) stack.removeLast().second.done(BLOCK)
  }

  private fun parseSymbol(builder: PsiBuilder): Boolean {
    val match = identifier.matchAt(builder.originalText, builder.currentOffset) ?: return false
    val symbol = builder.mark()
    while (builder.currentOffset <= match.range.last) builder.advanceLexer()
    symbol.done(SYMBOL)
    return true
  }
}

private val blocks = setOf("if", "foreach", "while", "function", "macro", "block")
private val declarations = setOf("function", "macro", "foreach", "set", "option", "add_library", "add_executable", "add_custom_target")
private val identifier = Regex("""(?:"[\w.:+-]+"|[\w.:+-]+)(?=[\s)#]|$)""")
