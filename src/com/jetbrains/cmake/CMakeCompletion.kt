package com.jetbrains.cmake

import com.intellij.codeInsight.completion.*
import com.intellij.codeInsight.completion.util.ParenthesesInsertHandler
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.openapi.project.DumbAware

private val keyword = Regex("""\b[A-Z][A-Z_0-9]+\b""")
private val conditionWords =
  "AND OR NOT COMMAND POLICY TARGET TEST DEFINED EXISTS IS_DIRECTORY IS_SYMLINK IS_ABSOLUTE MATCHES LESS GREATER EQUAL STREQUAL IN_LIST VERSION_LESS VERSION_GREATER VERSION_EQUAL"
    .split(' ')
private val messageModes = "FATAL_ERROR SEND_ERROR WARNING AUTHOR_WARNING DEPRECATION NOTICE STATUS VERBOSE DEBUG TRACE".split(' ')

internal class CMakeCompletion : CompletionContributor(), DumbAware {
  override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
    if (parameters.completionType != CompletionType.BASIC) return
    val position = parameters.position
    if (position.node.elementType == COMMENT) return
    val file = position.containingFile
    val offset = parameters.offset
    val call = position.parent as? CMakeCommand
    val seen = mutableSetOf<String>()
    var matches = result
    fun suggest(name: String, kind: String, help: HelpEntry? = null, command: Boolean = false) {
      if (name.isBlank() || !seen.add(name)) return
      var item = LookupElementBuilder.create(help ?: name, name).withTypeText(kind, true)
      if (command)
        item = item.withTailText("()", true).withInsertHandler(ParenthesesInsertHandler.WITH_PARAMETERS).withCaseSensitivity(false)
      matches.addElement(item)
    }
    fun declared(kind: String, vararg names: String) {
      for (item in file.children) {
        if (item == call || item.textOffset >= offset) break
        if (item !is CMakeCommand || item.command !in names) continue
        val name = item.arguments().firstOrNull()?.value ?: continue
        if ('$' !in name) suggest(name, kind, command = kind == "function")
      }
    }
    if (call == null || call.firstChild == position) {
      declared("function", "function", "macro")
      CMakeHelp.commands.forEach { (name, help) -> suggest(name, "command", help, true) }
      return
    }
    val index = call.argumentIndex(offset)
    val arg = call.arguments().elementAtOrNull(index)
    val start = call.textOffset + (arg?.range?.startOffset ?: 0)
    val prefix = if (start < offset) file.viewProvider.contents.subSequence(start, offset).toString() else ""
    val variable = prefix.lastIndexOf("\${") > prefix.lastIndexOf('}')
    if (arg?.literal == true && variable) return
    if (variable) matches = result.withPrefixMatcher(prefix.substringAfterLast("\${"))
    val name = call.command
    val condition = name == "if" || name == "elseif" || name == "while"
    if (variable || condition || (index == 0 && name in listOf("set", "unset", "option"))) {
      declared("variable", "set", "option", "foreach")
      CMakeHelp.variables.forEach { (key, help) -> suggest(key, "variable", help) }
      if (variable) return
    }
    if (index == 0 && (name == "include" || name == "add_subdirectory" || name == "find_package")) {
      fun module(key: String, help: HelpEntry? = null) {
        val kind = if (help == null) "project module" else "module"
        if (name == "find_package") {
          if (key.startsWith("Find")) suggest(key.removePrefix("Find"), kind, help)
        } else suggest(key, kind, help)
      }
      val listDir = parameters.originalFile.virtualFile?.parent
      if (listDir != null) {
        val source = listDir.sourceDirectory() ?: listDir
        if (name != "find_package") {
          val parent = prefix.substringBeforeLast('/', "")
          val directory = if ('/' !in prefix) source else source.locate(arg?.copy(value = parent)?.expand(listDir, source) ?: return)
          matches = result.withPrefixMatcher(prefix.substringAfterLast('/'))
          for (child in directory?.children.orEmpty()) {
            if (child.isDirectory && !child.name.startsWith('.')) suggest(child.name, "directory")
            else if (name == "include" && child.extension == "cmake") suggest(child.name, "file")
          }
        }
        if (name != "add_subdirectory" && '/' !in prefix) {
          for (dir in call.modulePaths(file, source)) {
            for (child in dir.children) if (child.extension == "cmake") module(child.nameWithoutExtension)
          }
        }
      }
      if (name != "add_subdirectory" && '/' !in prefix) CMakeHelp.modules.forEach { (key, help) -> module(key, help) }
      return
    }
    if (name.startsWith("target_") || name == "add_dependencies") {
      if (index > 0) call.arguments().firstOrNull()?.let { seen.add(it.value) }
      if (index == 0 || name == "target_link_libraries" || name == "add_dependencies") {
        declared("target", "add_executable", "add_library")
        if (name == "add_dependencies") declared("target", "add_custom_target")
      }
      if (index == 0) return
    }
    val help = CMakeHelp.commands[name]
    for (signature in help?.signatures.orEmpty()) {
      for (match in keyword.findAll(signature)) suggest(match.value, "keyword", help)
    }
    val extras =
      when {
        condition -> conditionWords
        name == "message" -> messageModes
        name == "target_link_libraries" -> listOf("debug", "optimized", "general")
        name == "project" || name == "enable_language" -> listOf("C", "CXX", "ASM")
        name == "set" || name == "option" -> listOf("ON", "OFF", "TRUE", "FALSE")
        else -> emptyList()
      }
    for (word in extras) suggest(word, "argument", help)
  }
}
