package com.jetbrains.cidr.lang.jni

import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFile
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager

internal data class Token(val text: String, val start: Int) {
  val end
    get() = start + text.length

  val range
    get() = TextRange(start, end)

  val literal
    get() = text.takeIf { it.length >= 2 && it.first() == '"' && it.last() == '"' && '\\' !in it }?.drop(1)?.dropLast(1)
}

internal data class JniCall(val name: Token, val args: List<Token>, val result: String?, val scope: Int) {
  val api
    get() = name.text

  val field
    get() = api.endsWith("FieldID")

  val lookup
    get() = field || api.endsWith("MethodID")

  val static
    get() = api.contains("Static")
}

internal data class JniFunction(val name: Token, val result: Token, val params: List<Token>, val first: Token, val linkage: Boolean)

internal data class Registration(val table: String, val entry: List<Token>, val scope: Int)

// Keep literal and parameter offsets in the original document. Ignore comments, directives and raw strings.
private val relevant = Regex("""\b(?:Java_|JNI|FindClass|Get(?:Static)?(?:Method|Field)ID|RegisterNatives)""")
private val lex =
  Regex(
    """(?m)^[\t ]*#(?:\\\r?\n|[^\n])*+|//[^\n]*|/\*[\s\S]*?(?:\*/|\z)|R"([^\s()\\]{0,16})\([\s\S]*?\)\1"|"(?:[^"\\\n]++|\\.)*+"?|'(?:[^'\\\n]++|\\.)*+'?|\w++|->|::|\S""",
  )
private val apiName =
  Regex(
    """FindClass|Get(?:Static)?(?:Field|Method)ID|RegisterNatives|NewObject[AV]?|Call(?:Static|Nonvirtual)?\w+Method[AV]?|[GS]et(?:Static)?\w+Field""",
  )
private val functionType = Regex("""[a-zA-Z_]\w*""")

internal class JniSource private constructor(file: PsiFile) {
  val calls = mutableListOf<JniCall>()
  val functions = mutableListOf<JniFunction>()
  val registrations = mutableListOf<Registration>()
  private val parents = mutableMapOf<Int, Int>()

  init {
    val text = file.text
    val tokens =
      if (!relevant.containsMatchIn(text)) emptyList()
      else
        lex
          .findAll(text)
          .filterNot { it.value.startsWith("//") || it.value.startsWith("/*") || it.value.trimStart().startsWith('#') }
          .map { Token(it.value, it.range.first) }
          .toList()
    fun at(i: Int) = tokens.getOrNull(i)?.text
    fun expression(start: Int, end: Int): Token {
      val first = tokens[start]
      return if (end == start + 1) first else Token(text.substring(first.start, tokens[end - 1].end), first.start)
    }
    fun arguments(open: Int): List<Token> {
      val args = mutableListOf<Token>()
      var start = open + 1
      var depth = 0
      for (i in start until tokens.size) {
        when (at(i)) {
          "(",
          "[",
          "{" -> depth++
          ")",
          "]",
          "}" ->
            if (depth-- == 0) {
              if (i > start) args.add(expression(start, i))
              return args
            }
          "," ->
            if (depth == 0) {
              if (i == start) return emptyList()
              args.add(expression(start, i))
              start = i + 1
            }
          ";" -> if (depth == 0) break
        }
      }
      if (start < tokens.size) args.add(expression(start, tokens.size))
      return args
    }
    var scope = -1
    val linkage = mutableSetOf<Int>()
    val tables = mutableMapOf<Int, String>()
    var boundary = 0
    for ((i, t) in tokens.withIndex()) {
      when (t.text) {
        "{" -> {
          val head = tokens.subList(boundary, i)
          if (at(i - 1) == "\"C\"" && at(i - 2) == "extern" || scope in linkage) linkage.add(i)
          val table = head.indexOfFirst { it.text == "JNINativeMethod" }
          if (table >= 0 && (at(i - 1) == "=" || at(i - 1) == "]")) head.getOrNull(table + 1)?.let { tables[i] = it.text }
          tables[scope]?.let { registrations.add(Registration(it, arguments(i), parents.getValue(scope))) }
          if (at(i - 1) == ")" || at(i - 1) == "noexcept") {
            val open = head.indexOfFirst { it.text == "(" }
            if (
              open >= 2 &&
                (head[open - 1].text.startsWith("Java_") ||
                  head[open - 1].text in setOf("JNI_OnLoad", "JNI_OnUnload") ||
                  head.any { it.text == "JNIEnv" })
            ) {
              val type = head[open - 2 - (if (head[open - 2].text == "JNICALL" && open > 2) 1 else 0)]
              if (functionType.matches(type.text))
                functions.add(
                  JniFunction(
                    head[open - 1],
                    type,
                    arguments(boundary + open),
                    head.first(),
                    i in linkage || head.any { it.text == "\"C\"" },
                  ),
                )
            }
          }
          parents[i] = scope
          scope = i
          boundary = i + 1
        }
        "}" -> {
          scope = parents[scope] ?: -1
          boundary = i + 1
        }
        ";" -> boundary = i + 1
        else ->
          if (at(i + 1) == "(" && at(i - 1) in listOf("->", ".") && apiName.matches(t.text)) {
            val assignment = (i - 1 downTo boundary).firstOrNull { at(it) == "=" }
            // In id = GetMethodID(FindClass(...), ...), only the outer call assigns id.
            val result = assignment?.takeIf { tokens[it].start > (calls.lastOrNull()?.name?.start ?: -1) }?.let { at(it - 1) }
            val c = at(i - 2) == ")" && at(i - 4) == "*"
            calls.add(JniCall(t, arguments(i + 1).drop(if (c) 1 else 0), result, scope))
          }
      }
    }
  }

  // A method ID or class handle from a sibling function must never affect this call.
  fun binding(value: Token?, use: JniCall): JniCall? {
    if (value == null) return null
    val scopes = generateSequence(use.scope) { parents[it] }.toSet()
    return calls.lastOrNull {
      it.scope in scopes && (it.name.start in value.start until value.end || it.result == value.text && it.name.start < use.name.start)
    }
  }

  fun className(call: JniCall): String? {
    val cls = binding(call.args.firstOrNull(), call) ?: return null
    return if (cls.api == "FindClass") cls.args.firstOrNull()?.literal else null
  }

  fun entries(call: JniCall): List<Registration> {
    val table = call.args.getOrNull(1)?.text ?: return emptyList()
    for (scope in generateSequence(call.scope) { parents[it] }) {
      val rows = registrations.filter { it.scope == scope && it.table == table }
      if (rows.isNotEmpty()) return rows
    }
    return emptyList()
  }

  companion object {
    fun of(file: PsiFile): JniSource = CachedValuesManager.getCachedValue(file) { CachedValueProvider.Result.create(JniSource(file), file) }
  }
}
