package com.jetbrains.cmake

import com.intellij.extapi.psi.ASTWrapperPsiElement
import com.intellij.lang.ASTNode
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceBase
import com.intellij.psi.TokenType

internal class CMakeCommand(node: ASTNode) : ASTWrapperPsiElement(node) {
  val command
    get() = node.firstChildNode.text.lowercase()

  override fun getReferences(): Array<PsiReference> =
    (listOfNotNull(pathReference()) + sourceReferences() + containingFile.symbols.references[this].orEmpty()).toTypedArray()

  override fun getReference() = references.singleOrNull()

  fun pathReference(): PsiReference? {
    val name = command
    if (node.elementType != COMMAND || (name != "include" && name != "add_subdirectory")) return null
    val argument = arguments().firstOrNull() ?: return null
    if (argument.range.isEmpty) return null
    return object : PsiReferenceBase<CMakeCommand>(this, argument.range, true) {
      override fun resolve(): PsiFile? {
        val file = containingFile
        val listDir = file.virtualFile?.parent ?: return null
        // Without a configured build, use the nearest source tree for an included list.
        val source = listDir.sourceDirectory() ?: listDir
        val path = argument.expand(listDir, source)
        val target =
          if (name == "add_subdirectory") source.locate(path)?.findChild("CMakeLists.txt")
          else source.include(path) { modulePaths(file, source) }
        return target?.let(manager::findFile)
      }
    }
  }

  // The lexer keeps spaces inside quotes, bracket arguments and escapes in a single token.
  fun arguments(): Sequence<Argument> = sequence {
    val open = node.findChildByType(punctuation.getValue('(')) ?: return@sequence
    var start = -1
    val close = if (node.elementType == COMMAND) node.lastChildNode else null
    var token = open.treeNext
    while (true) {
      if (token == close || token == null || token.elementType == TokenType.WHITE_SPACE || token.elementType == COMMENT) {
        if (start >= 0) {
          val end = token?.startOffsetInParent ?: textLength
          val raw = node.chars.subSequence(start, end).toString()
          val bracket = bracketStart.find(raw)?.value?.length ?: 0
          val trim = if (raw.startsWith('"') && raw.endsWith('"') && raw.length >= 2) 1 else bracket
          if (trim * 2 > raw.length) return@sequence
          yield(Argument(raw.substring(trim, raw.length - trim), TextRange(start + trim, end - trim), bracket > 0, TextRange(start, end)))
          start = -1
        }
      } else if (start < 0) start = token.startOffsetInParent
      if (token == null || token == close) break
      token = token.treeNext
    }
  }

  fun argumentIndex(offset: Int) = arguments().takeWhile { it.range.endOffset < offset - textOffset }.count()

  fun modulePaths(file: PsiFile, source: VirtualFile): Set<VirtualFile> {
    val paths = linkedSetOf<VirtualFile>()

    // Inherit only settings in effect when the parent enters this subdirectory.
    fun inherit(child: VirtualFile) {
      val parent = child.parent?.sourceDirectory() ?: return
      val script = parent.findChild("CMakeLists.txt")?.let(manager::findFile) ?: return
      val commands = script.commands.toList()
      val call = commands.indexOfFirst {
        it.command == "add_subdirectory" && it.arguments().firstOrNull()?.let { arg -> parent.locate(arg.expand(parent, parent)) } == child
      }
      if (call < 0) return
      inherit(parent)
      for (item in commands.take(call)) item.updatePaths(paths, parent)
    }

    inherit(source)
    val root = source.findChild("CMakeLists.txt")
    if (root != null && root != file.originalFile.virtualFile) {
      for (item in manager.findFile(root)?.commands.orEmpty()) {
        if (item.command == "include") {
          val path = item.arguments().firstOrNull()?.expand(source, source) ?: continue
          if (source.include(path) { paths } == file.originalFile.virtualFile) break
        }
        item.updatePaths(paths, source)
      }
    }
    for (item in file.commands) {
      if (item == this) break
      item.updatePaths(paths, source)
    }
    return paths
  }

  private fun updatePaths(paths: MutableSet<VirtualFile>, source: VirtualFile) {
    val op = command
    if (op != "set" && op != "unset" && op != "list") return
    val args = arguments().iterator()
    val operation = if (op == "list" && args.hasNext()) args.next().value else op
    if (!args.hasNext() || args.next().value != "CMAKE_MODULE_PATH") return
    val directory = containingFile.originalFile.virtualFile?.parent ?: return
    val entries = linkedSetOf<VirtualFile>()
    for (arg in args) {
      for (path in arg.expand(directory, source).split(';')) {
        if (!arg.literal && path == "\${CMAKE_MODULE_PATH}") entries.addAll(paths)
        else source.locate(path)?.takeIf(VirtualFile::isDirectory)?.let(entries::add)
      }
    }
    when (operation) {
      "APPEND" -> paths.addAll(entries)
      "set",
      "PREPEND" -> {
        if (operation == "PREPEND") entries.addAll(paths)
        paths.clear()
        paths.addAll(entries)
      }
      "unset" -> paths.clear()
    }
  }
}

private val bracketStart = Regex("""^\[=*\[""")

internal data class Argument(val value: String, val range: TextRange, val literal: Boolean, val rawRange: TextRange) {
  fun expand(directory: VirtualFile, source: VirtualFile): String =
    if (literal) value
    else
      value.replace("\${CMAKE_CURRENT_LIST_DIR}", directory.path).replace("\${CMAKE_CURRENT_SOURCE_DIR}", source.path).replace("\\ ", " ")
}

internal fun VirtualFile.sourceDirectory() = generateSequence(this) { it.parent }.firstOrNull { it.findChild("CMakeLists.txt") != null }

private inline fun VirtualFile.include(path: String, paths: () -> Set<VirtualFile>): VirtualFile? {
  if (path.isEmpty() || '$' in path) return null
  if ('/' in path || path.endsWith(".cmake")) return locate(path)
  return paths().firstNotNullOfOrNull { it.findChild("$path.cmake") } ?: locate(path)
}

internal fun VirtualFile.locate(path: String): VirtualFile? =
  when {
    path.isEmpty() || '$' in path || path.startsWith("//") -> null
    FileUtil.isAbsolute(path) -> fileSystem.findFileByPath(path)
    else -> findFileByRelativePath(path)
  }
