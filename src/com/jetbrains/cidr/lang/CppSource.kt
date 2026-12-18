package com.jetbrains.cidr.lang

import com.intellij.openapi.util.TextRange
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range

internal enum class CppChange(val title: String, val suggestion: String? = null) {
  GenerateConstructor("Generate Constructor"),
  GenerateDestructor("Generate Destructor"),
  GenerateGetter("Generate Getter"),
  GenerateSetter("Generate Setter"),
  GenerateGetterAndSetter("Generate Getter and Setter"),
  GenerateEqualityOperators("Generate Equality Operators"),
  GenerateRelationalOperators("Generate Relational Operators"),
  GenerateStreamOutputOperator("Generate Stream Output Operator"),
  GenerateDefinitions("Generate Definitions"),
  IntroduceVariable("Introduce Variable", "value"),
  IntroduceConstant("Introduce Constant", "constant"),
  IntroduceParameter("Introduce Parameter", "parameter"),
  IntroduceDefine("Introduce Macro", "VALUE"),
  IntroduceTypedef("Introduce Type Alias", "ValueType"),
  ExtractFunction("Extract Function", "extracted"),
  ExtractLambda("Extract Lambda", "compute"),
}

// clangd's textDocument/ast reports source ranges in UTF-16. Implicit nodes may have no spelling.
internal class CppNode {
  val kind: String = ""
  val role: String = ""
  val detail: String = ""
  val arcana: String = ""
  val range: Range? = null
  val children: List<CppNode> = emptyList()
  val type
    get() = arcana.substringAfter('\'', "").substringBefore('\'')

  fun descendants(): Sequence<CppNode> = sequence {
    yield(this@CppNode)
    for (child in children) yieldAll(child.descendants())
  }
}

internal data class CppEdit(val start: Int, val code: String, val end: Int = start)

internal class CppSource(val text: String, private val root: CppNode) {
  private val lines = buildList {
    add(0)
    text.forEachIndexed { i, c -> if (c == '\n') add(i + 1) }
  }

  private fun offset(p: Position): Int {
    val line = lines.getOrNull(p.line)
    require(line != null && p.character >= 0 && line + p.character < (lines.getOrNull(p.line + 1) ?: text.length + 1)) {
      "Source positions changed. Try again."
    }
    return line + p.character
  }

  val CppNode.start
    get() = offset(requireNotNull(range).start)

  val CppNode.end
    get() = offset(requireNotNull(range).end)

  fun CppNode.source() = text.substring(start, end)

  fun indent(pos: Int) = text.substring(text.lastIndexOf('\n', pos - 1) + 1, pos).takeWhile { it == ' ' || it == '\t' }

  fun CppNode.contains(selection: TextRange) = range != null && start <= selection.startOffset && end >= selection.endOffset

  fun plan(operation: CppChange, selection: TextRange, name: String?): List<CppEdit> {
    // Replace the selected type before inserting an alias at that same offset.
    return changes(operation, selection, name).sortedWith(compareByDescending<CppEdit> { it.start }.thenByDescending { it.end })
  }

  private fun changes(operation: CppChange, selection: TextRange, name: String?): List<CppEdit> {
    val raw = selection.substring(text)
    val range =
      if (raw.isBlank()) selection
      else {
        val start = selection.startOffset + raw.indexOfFirst { !it.isWhitespace() }
        TextRange.from(start, raw.trim().length)
      }
    val path = root.descendants().filter { it.contains(range) }.toList()
    if (name != null) return refactor(operation, range, path, name)
    val record = path.lastOrNull { it.kind == "CXXRecord" && it.detail.isNotEmpty() && text[it.end - 1] == '}' }
    requireNotNull(record) { "Place the caret inside a class or struct" }
    require(!record.source().startsWith("union ")) { "Cannot generate members for a union" }
    return generate(operation, record, range)
  }

  fun definition(range: TextRange): Pair<Position, CppEdit> {
    val function =
      root.descendants().lastOrNull {
        it.kind in setOf("CXXMethod", "CXXConstructor", "CXXDestructor", "Function") &&
          it.range != null &&
          it.start <= range.startOffset &&
          range.endOffset <= it.end + 1 &&
          text.getOrNull(it.end) == ';'
      }
    requireNotNull(function) { "Place the caret on a function declaration ending in a semicolon" }
    require(function.children.none { it.kind == "Compound" } && !function.source().contains(Regex("""=\s*(?:0|default|delete)\s*$"""))) {
      "This declaration cannot be defined here"
    }
    val match = Regex(Regex.escape(function.detail) + "\\s*\\(").find(function.source())
    requireNotNull(match) { "Select an ordinary function declaration" }
    val offset = function.start + match.range.first
    val line = lines.binarySearch(offset).let { if (it < 0) -it - 2 else it }
    val returns = function.children.firstOrNull { it.kind == "FunctionProto" }?.children?.firstOrNull { it.role == "type" }
    require(returns?.kind !in setOf("LValueReference", "RValueReference", "Auto")) { "Provide a body for this return type manually" }
    val body = if (function.kind in setOf("CXXConstructor", "CXXDestructor") || returns?.detail == "void") " {}" else " { return {}; }"
    return Position(line, offset - lines[line]) to CppEdit(function.end, body, function.end + 1)
  }

  private fun generate(op: CppChange, record: CppNode, selection: TextRange): List<CppEdit> {
    val cls = record.detail
    val existing = record.children.flatMap { if (it.kind == "Friend") it.children else listOf(it) }.map { it.detail }.toMutableSet()
    val all = selection.isEmpty || selection.substring(text) == cls
    val fields =
      record.children.filter {
        it.kind == "Field" &&
          it.range != null &&
          it.detail.isNotBlank() &&
          (all ||
            it.start < selection.endOffset &&
              it.end > selection.startOffset &&
              Regex("\\b${Regex.escape(it.detail)}\\b").containsMatchIn(selection.substring(text)))
      }
    val names = fields.map { it.detail }
    val code = mutableListOf<String>()
    val headers = mutableListOf<String>()
    fun member(name: String, body: String) {
      if (existing.add(name)) code.add(body)
    }
    fun include(header: String) {
      if (!Regex("(?m)^\\s*#\\s*include\\s*<$header>").containsMatchIn(text)) headers.add("#include <$header>\n")
    }
    fun comparable(operator: String, expression: String) {
      member("operator$operator", "bool operator$operator(const $cls &other) const { return $expression; }")
    }
    if (op != CppChange.GenerateDestructor && op != CppChange.GenerateConstructor)
      require(fields.isNotEmpty()) { "Select one or more data members" }
    fun checkField(field: CppNode) {
      require(field.type.isNotBlank() && field.type.none { it in "[]()" } && !field.type.endsWith("&&")) {
        "Unsupported field type for ${field.detail}"
      }
    }
    when (op) {
      CppChange.GenerateConstructor -> {
        fields.forEach(::checkField)
        val args = fields.joinToString { "${it.type} ${it.detail}" }
        val initializers = if (fields.isEmpty()) "" else names.joinToString(prefix = " : ") { "$it($it)" }
        val explicit = if (fields.size == 1) "explicit " else ""
        require(
          record.children.none {
            it.kind == "CXXConstructor" &&
              it.children
                .firstOrNull { p -> p.kind == "FunctionProto" }
                ?.children
                ?.filter { p -> p.kind == "ParmVar" }
                ?.map { p -> p.type } == fields.map { f -> f.type }
          },
        ) {
          "This constructor is already declared"
        }
        code.add("$explicit$cls($args)$initializers {}")
      }
      CppChange.GenerateDestructor -> member("~$cls", "~$cls() = default;")
      CppChange.GenerateGetter,
      CppChange.GenerateSetter,
      CppChange.GenerateGetterAndSetter ->
        for (field in fields) {
          checkField(field)
          val name = field.detail
          val suffix = name.removePrefix("m_").trim('_').replaceFirstChar { it.uppercase() }
          val type = field.type
          val result = if ('*' in type || '&' in type) type.removeSuffix(" const") else type.removePrefix("const ")
          if (op != CppChange.GenerateSetter) member("get$suffix", "$result get$suffix() const { return $name; }")
          val readOnly = type.endsWith('&') || type.endsWith(" const") || (type.startsWith("const ") && '*' !in type)
          if (op != CppChange.GenerateGetter && !readOnly) member("set$suffix", "void set$suffix($type value) { this->$name = value; }")
        }
      CppChange.GenerateEqualityOperators -> {
        comparable("==", names.joinToString(" && ") { "this->$it == other.$it" })
        comparable("!=", "!(*this == other)")
      }
      CppChange.GenerateRelationalOperators -> {
        include("tuple")
        comparable("<", "std::tie(${names.joinToString{"this->$it"}}) < std::tie(${names.joinToString{"other.$it"}})")
        comparable(">", "other < *this")
        comparable("<=", "!(other < *this)")
        comparable(">=", "!(*this < other)")
      }
      CppChange.GenerateStreamOutputOperator -> {
        include("ostream")
        val output = names.joinToString(" << \", \" << ") { "\"$it=\" << value.$it" }
        member("operator<<", "friend std::ostream &operator<<(std::ostream &out, const $cls &value) { return out << $output; }")
      }
      else -> error("Expected a generation action")
    }
    require(code.isNotEmpty()) { "No new members to generate for this selection" }
    val base = indent(record.start)
    val last = record.children.lastOrNull { it.kind == "AccessSpec" && it.range != null }
    val public = last?.source()?.startsWith("public") ?: record.source().startsWith("struct ")
    val padding =
      record.children.firstOrNull { it.kind == "Field" && it.range != null }?.let { indent(it.start) }?.takeIf { it.length > base.length }
        ?: "$base  "
    val pos = record.end - 1
    val prefix = if (text[pos - 1] == '\n') "" else "\n"
    val block = prefix + (if (public) "" else "${base}public:\n") + code.joinToString("\n", postfix = "\n$base") { padding + it }
    val result = mutableListOf(CppEdit(pos, block))
    if (headers.isNotEmpty()) {
      val anchor = Regex("(?m)^#[ \\t]*include\\b").find(text)?.range?.first ?: 0
      result += CppEdit(anchor, headers.joinToString(""))
    }
    return result
  }
}
