package com.jetbrains.cidr.lang

import com.intellij.openapi.util.TextRange

private val keywords =
  ("""alignas alignof and and_eq asm auto bitand bitor bool break case catch char char8_t char16_t char32_t class
  compl concept const consteval constexpr constinit const_cast continue co_await co_return co_yield decltype default delete do double
  dynamic_cast else enum explicit export extern false float for friend goto if inline int long mutable namespace new noexcept not
  not_eq nullptr operator or or_eq private protected public register reinterpret_cast requires return short signed sizeof static
  static_assert static_cast struct switch template this thread_local throw true try typedef typeid typename union unsigned using
  virtual void volatile wchar_t while xor xor_eq""")
    .split(Regex("\\s+"))
    .toSet()

internal fun CppSource.refactor(op: CppChange, range: TextRange, path: List<CppNode>, name: String): List<CppEdit> {
  require(name.matches(Regex("[A-Za-z_][A-Za-z_0-9]*")) && name !in keywords) { "Enter a valid C++ identifier" }
  require(!Regex("\\b$name\\b").containsMatchIn(text)) { "Choose a name that is not already used in this file" }
  val selected = range.substring(text)
  val from = range.startOffset
  val to = range.endOffset
  val block = path.lastOrNull { it.kind == "Compound" }
  requireNotNull(block) { "Select code in a function body" }
  val statements = block.children.filter { it.range != null && it.start < to && it.end > from }
  require(statements.isNotEmpty()) { "Select a statement or expression" }
  val first = statements.first()
  val after = statements.last().end.let { if (text.getOrNull(it) == ';') it + 1 else it }
  val padding = indent(first.start)
  fun introduce(code: String, use: String = name) = listOf(CppEdit(first.start, "$code\n$padding"), CppEdit(from, use, to))
  if (op == CppChange.IntroduceTypedef) {
    require(path.any { it.role == "type" && it.start == from && it.end == to && it.kind != "Auto" }) { "Select a complete, explicit type" }
    return introduce("using $name = $selected;")
  }
  val expression = path.lastOrNull { it.role == "expression" && it.start == from && it.end == to }
  if (op == CppChange.ExtractFunction || op == CppChange.ExtractLambda) {
    val nodes =
      if (expression != null) listOf(expression)
      else {
        require(first.start == from && after == to && statements.all { it.role == "expression" || it.kind == "Null" }) {
          "Select an expression or complete expression statements"
        }
        statements
      }
    val body = if (expression != null) "return ($selected);" else selected
    val result = if (expression != null) "decltype(auto)" else "void"
    val semicolon = if (expression == null) ";" else ""
    if (op == CppChange.ExtractLambda) return introduce("auto $name = [&]() -> $result { $body };", "$name()$semicolon")
    val function = path.lastOrNull { it.kind == "Function" || it.kind == "CXXMethod" }
    require(function != null && function.children.contains(block) && path.none { it.kind == "FunctionTemplate" || it.kind == "Lambda" }) {
      "Select code in the outer block of a non-template function"
    }
    val member = function.kind == "CXXMethod" && path.any { it.kind == "CXXRecord" }
    require(member || nodes.none { node -> node.descendants().any { it.kind == "CXXThis" } }) {
      "Extract a lambda to capture the current object"
    }
    val references =
      nodes
        .asSequence()
        .flatMap { it.descendants() }
        .filter { it.kind == "DeclRef" && it.detail.isNotEmpty() && (" Var " in it.arcana || " ParmVar " in it.arcana) }
        .distinctBy { it.detail }
        .toList()
    val parameters = references.joinToString {
      require(
        it.type.isNotBlank() &&
          it.type.none { c -> c in "[]()" } &&
          it.detail.matches(Regex("\\w+")) &&
          it.range != null &&
          it.source() == it.detail,
      ) {
        "Cannot pass ${it.detail} as a parameter. Extract a lambda instead"
      }
      "${it.type} &${it.detail}"
    }
    val suffix = if (member && ") const" in function.type) " const" else ""
    val prefix = if (!member || " static" in function.arcana) "static " else ""
    val definition = "$prefix$result $name($parameters)$suffix { $body }"
    return listOf(
      CppEdit(function.start, "$definition\n\n${indent(function.start)}"),
      CppEdit(from, "$name(${references.joinToString{it.detail}})$semicolon", to),
    )
  }
  requireNotNull(expression) { "Select a complete expression" }
  if (op == CppChange.IntroduceDefine) {
    require('\n' !in selected && '#' !in selected) { "Select a single-line expression" }
    val before = if (text.substring(text.lastIndexOf('\n', first.start - 1) + 1, first.start).isBlank()) "" else "\n"
    val tail = if (text.getOrNull(after) == '\n') "" else "\n$padding"
    return introduce("${before}#define $name ($selected)") + CppEdit(after, "\n$padding#undef $name$tail")
  }
  if (op == CppChange.IntroduceParameter) {
    val function = path.lastOrNull { it.kind == "Function" || it.kind == "CXXMethod" }
    require(function != null && (" prev " !in function.arcana) && path.none { it.kind == "Lambda" || it.kind == "FunctionTemplate" }) {
      "Select a literal in a standalone function or inline method definition"
    }
    require(
      expression.kind in setOf("IntegerLiteral", "FloatingLiteral", "CXXBoolLiteral", "CharacterLiteral") && expression.type.isNotBlank(),
    ) {
      "Select a numeric, character or boolean literal for the default argument"
    }
    val proto =
      requireNotNull(function.children.firstOrNull { it.kind == "FunctionProto" && it.range != null }) {
        "Cannot locate the parameter list"
      }
    val params = proto.children.filter { it.kind == "ParmVar" }
    val beforeBody = text.substring(function.start, proto.end)
    val args = Regex("\\b${Regex.escape(function.detail)}\\s*\\(").find(beforeBody)
    require(args != null && !beforeBody.contains("...")) { "Cannot extend this parameter list" }
    val opening = function.start + args.range.last + 1
    val pos = params.lastOrNull()?.end ?: opening
    require(text.substring(pos, proto.end).trimStart().startsWith(")")) { "Cannot extend this parameter list" }
    val separator = if (params.isEmpty()) "" else ", "
    return listOf(CppEdit(pos, "$separator${expression.type} $name = $selected"), CppEdit(from, name, to))
  }
  require(expression.type != "void" && (first.kind in setOf("Decl", "Return") || first.role == "expression")) {
    "Select an expression in a simple statement"
  }
  require(
    path
      .dropWhile { it !== first }
      .dropLast(1)
      .none { it.kind == "ConditionalOperator" || it.detail in setOf("&&", "||") || it.kind == "UnaryExprOrTypeTrait" },
  ) {
    "This expression might not be evaluated"
  }
  val type =
    when {
      op == CppChange.IntroduceConstant -> "const auto"
      " lvalue" in expression.arcana -> "auto &"
      else -> "auto"
    }
  return introduce("$type $name = $selected;")
}
