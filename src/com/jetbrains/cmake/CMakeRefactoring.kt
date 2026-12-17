package com.jetbrains.cmake

import com.intellij.lang.refactoring.RefactoringSupportProvider
import com.intellij.openapi.util.TextRange
import com.intellij.patterns.PlatformPatterns
import com.intellij.psi.*
import com.intellij.psi.impl.source.resolve.reference.impl.providers.FileReferenceSet
import com.intellij.refactoring.rename.RenameInputValidator
import com.intellij.util.IncorrectOperationException
import com.intellij.util.ProcessingContext
import com.jetbrains.cidr.lang.OCFileType

internal class CMakeRefactoring : RefactoringSupportProvider() {
  override fun isSafeDeleteAvailable(element: PsiElement) = element is CMakeSymbol && element.declarationToDelete != null
}

private val commandName = Regex("[a-zA-Z_]\\w*")
private val symbolName = Regex("[\\w.:+-]+")

internal class CMakeRenameValidator : RenameInputValidator {
  override fun getPattern() = PlatformPatterns.psiElement(CMakeSymbol::class.java)

  override fun isInputValid(name: String, element: PsiElement, context: ProcessingContext): Boolean =
    when ((element as CMakeSymbol).kind) {
      "function",
      "macro" -> commandName.matches(name)
      else -> symbolName.matches(name)
    }
}

internal fun PsiElement.parseCommand(text: String): CMakeCommand {
  val file = PsiFileFactory.getInstance(project).createFileFromText("edit.cmake", CMakeLanguage, text)
  return file.commands.firstOrNull() ?: throw IncorrectOperationException("Invalid CMake command")
}

internal class CMakeManipulator : AbstractElementManipulator<CMakeCommand>() {
  override fun handleContentChange(element: CMakeCommand, range: TextRange, newContent: String): CMakeCommand {
    val arg = element.arguments().firstOrNull { it.range.contains(range) }
    val replacement =
      if (arg != null && arg.rawRange == arg.range && newContent.any { it.isWhitespace() || it in "#()" }) {
        val path = range.shiftLeft(arg.range.startOffset).replace(arg.value, newContent)
        arg.range.replace(element.text, "\"$path\"")
      } else range.replace(element.text, newContent)
    val updated = element.parseCommand(replacement)
    if (updated.text != replacement) throw IncorrectOperationException("Invalid replacement in CMake command")
    // Keep the command itself valid for other usages in the same argument list.
    element.node.replaceAllChildrenToChildrenOf(updated.node)
    return element
  }
}

internal fun CMakeCommand.sourceReferences(): List<PsiReference> {
  val name = command
  if (name !in sourceCommands) return emptyList()
  val directory = containingFile.virtualFile?.parent ?: return emptyList()
  val source = directory.sourceDirectory() ?: directory
  val result = mutableListOf<PsiReference>()
  if (name == "list" && arguments().firstOrNull()?.value !in listOf("APPEND", "PREPEND")) return emptyList()
  for (argument in arguments().drop(if (name == "list") 2 else 1)) {
    if (argument.value == "ALIAS" || argument.value == "IMPORTED") break
    val listRelative = argument.value.startsWith("\${CMAKE_CURRENT_LIST_DIR}/")
    val path = argument.value.removePrefix("\${CMAKE_CURRENT_LIST_DIR}/").removePrefix("\${CMAKE_CURRENT_SOURCE_DIR}/")
    if ('$' in path || '.' !in path || (argument.literal && path != argument.value)) continue
    val base = if (listRelative) directory else source
    // In a general-purpose list, only treat existing project source files as paths.
    if (name == "list" || name == "set") {
      val file = base.locate(path) ?: continue
      if (file.fileType != OCFileType) continue
    }
    val context = manager.findDirectory(base) ?: continue
    val refs =
      object : FileReferenceSet(path, this, argument.range.endOffset - path.length, null, true) {
        override fun computeDefaultContexts() = listOf(context)

        override fun isSoft() = true
      }
    result.addAll(refs.allReferences)
  }
  return result
}

private val sourceCommands = setOf("add_library", "add_executable", "target_sources", "list", "set")
