package com.jetbrains.cmake

import com.intellij.extapi.psi.ASTWrapperPsiElement
import com.intellij.lang.ASTNode
import com.intellij.lang.findUsages.FindUsagesProvider
import com.intellij.openapi.application.QueryExecutorBase
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.*
import com.intellij.psi.search.PsiSearchScopeUtil
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.util.IncorrectOperationException
import com.intellij.util.Processor

internal class CMakeBlock(node: ASTNode) : ASTWrapperPsiElement(node) {
  val opening
    get() = firstChild as CMakeCommand

  val closing
    get() = (lastChild as? CMakeCommand)?.takeIf { it.command == "end" + opening.command && it.node.elementType == COMMAND }
}

internal val PsiElement.commands: Sequence<CMakeCommand>
  get() = sequence {
    for (item in children) when (item) {
      is CMakeCommand -> yield(item)
      is CMakeBlock -> yieldAll(item.commands)
    }
  }

internal val PsiElement.enclosingCommand
  get() = (if (parent is CMakeSymbol) parent.parent else parent) as? CMakeCommand

internal class CMakeSymbol(node: ASTNode) : ASTWrapperPsiElement(node), PsiNameIdentifierOwner {
  override fun getName() = text.removeSurrounding("\"")

  override fun getNameIdentifier(): PsiElement = if (firstChild.text == "\"") firstChild.nextSibling else firstChild

  override fun getTextOffset() = nameIdentifier.textOffset

  override fun setName(name: String): PsiElement {
    val value = if (text.startsWith('"')) "\"$name\"" else name
    return replace(parseCommand("set($value)").children.single())
  }

  // A missing endfunction() can make the rest of the file look like a function body.
  val declarationToDelete: PsiElement?
    get() {
      val call = parent as CMakeCommand
      if (call.node.elementType != COMMAND || kind == "parameter" || call.command == "foreach") return null
      if (kind != "function" && kind != "macro") return call
      return (call.parent as? CMakeBlock)?.takeIf { it.closing != null }
    }

  override fun delete() {
    val declaration = declarationToDelete ?: throw IncorrectOperationException("Cannot delete this CMake declaration")
    declaration.delete()
  }

  val kind
    get() =
      when (val command = (parent as CMakeCommand).command) {
        "function",
        "macro" -> if (parent.children.firstOrNull() == this) command else "parameter"
        "add_library",
        "add_executable",
        "add_custom_target" -> "target"
        else -> "variable"
      }
}

private val PsiFile.tree: CMakeSymbols
  get() =
    CachedValuesManager.getCachedValue(this) {
      val graph = CMakeSymbols(this)
      CachedValueProvider.Result.create(graph, *graph.files.toTypedArray(), VirtualFileManager.VFS_STRUCTURE_MODIFICATIONS)
    }

// Prefer the outermost list that actually reaches this file. Unrelated projects can
// share a directory tree, and an open script may have no callers at all.
internal val PsiFile.symbols: CMakeSymbols
  get() =
    CachedValuesManager.getCachedValue(this) {
      val lists = generateSequence(virtualFile?.parent) { it.parent }.mapNotNull { it.findChild("CMakeLists.txt") }.toList()
      val owner = lists.asReversed().asSequence().mapNotNull(manager::findFile).map { it.tree }.firstOrNull { this in it.files }
      CachedValueProvider.Result.create(
        owner ?: tree,
        PsiModificationTracker.MODIFICATION_COUNT,
        VirtualFileManager.VFS_STRUCTURE_MODIFICATIONS,
      )
    }

private val expansion = Regex("""\\.|\$\{([\w.:+-]+)}""")

private val linkKeywords =
  setOf("PUBLIC", "PRIVATE", "INTERFACE", "debug", "optimized", "general", "LINK_PUBLIC", "LINK_PRIVATE", "LINK_INTERFACE_LIBRARIES")
private val targetOptions =
  "EXPORT FILE NAMESPACE APPEND DESTINATION RUNTIME ARCHIVE LIBRARY OBJECTS FRAMEWORK BUNDLE PUBLIC_HEADER PRIVATE_HEADER INCLUDES COMPONENT"
    .split(' ')

private class Bindings(source: Bindings? = null, val parent: Bindings? = source) {
  val variables: MutableMap<String, CMakeSymbol> = source?.variables?.toMutableMap() ?: mutableMapOf()
  val imported: MutableMap<String, CMakeSymbol> = source?.imported?.toMutableMap() ?: mutableMapOf()
}

internal class CMakeSymbols(root: PsiFile) {
  val files = mutableSetOf<PsiFile>()
  val references = mutableMapOf<CMakeCommand, MutableList<PsiReference>>()
  val caseMismatches = mutableMapOf<CMakeCommand, MutableMap<TextRange, String>>()
  private val commands = mutableMapOf<String, CMakeSymbol>()
  private val targets = mutableMapOf<String, CMakeSymbol>()
  private val links = mutableListOf<Pair<CMakeCommand, Argument>>()

  init {
    visit(root, Bindings())
    // Libraries may be declared after the command linking them.
    for ((call, arg) in links) bind(call, arg.range, targets[arg.value])
  }

  private fun bind(call: CMakeCommand, range: TextRange, symbol: CMakeSymbol?) {
    if (symbol == null) return
    references
      .getOrPut(call) { mutableListOf() }
      .add(
        object : PsiReferenceBase<CMakeCommand>(call, range, true) {
          override fun resolve() = symbol
        },
      )
  }

  private fun visit(container: PsiElement, scope: Bindings) {
    if (container is PsiFile && (container.language != CMakeLanguage || !files.add(container))) return
    for (item in container.children) {
      ProgressManager.checkCanceled()
      when (item) {
        is CMakeBlock -> {
          val opening = item.opening
          when (opening.command) {
            // Defining a command does not run its PARENT_SCOPE assignments.
            "function",
            "macro" -> visit(item, Bindings(scope, parent = null))
            "block" -> {
              val policiesOnly = opening.arguments().map { it.value }.toList() == listOf("SCOPE_FOR", "POLICIES")
              visit(item, if (policiesOnly) scope else Bindings(scope))
            }
            "foreach" -> {
              // Only the loop variable is restored at endforeach().
              val key = opening.arguments().firstOrNull()?.value
              val before = scope.variables[key]
              visit(item, scope)
              if (key != null) {
                if (before == null) scope.variables.remove(key) else scope.variables[key] = before
              }
            }
            else -> visit(item, scope)
          }
        }
        is CMakeCommand -> process(item, scope)
      }
    }
  }

  private fun process(call: CMakeCommand, scope: Bindings) {
    val name = call.command
    val args = call.arguments().toList()
    bind(call, TextRange.from(0, call.firstChild.textLength), commands[name])
    if (name == "endfunction" || name == "endmacro" || name == "endforeach") {
      val symbol = (call.parent as? CMakeBlock)?.opening?.children?.firstOrNull() as? CMakeSymbol
      val arg = args.singleOrNull()
      if (symbol != null && arg != null && symbol.name == arg.value) bind(call, arg.range, symbol)
    }
    val values = args.map { it.value }
    val condition = name == "if" || name == "elseif" || name == "while"
    val targetEnd =
      when (name) {
        "set_target_properties" -> values.indexOf("PROPERTIES")
        "install",
        "export" -> if (values.firstOrNull() == "TARGETS") values.takeWhile { it !in targetOptions }.size else 0
        else -> 0
      }
    fun isTarget(index: Int): Boolean =
      when (name) {
        "if",
        "elseif",
        "while",
        "add_custom_command" -> index > 0 && values[index - 1] == "TARGET"
        "target_link_libraries" -> index == 0 || values[index] !in linkKeywords
        "add_dependencies" -> true
        "get_target_property" -> index == 1
        "set_target_properties" -> index < targetEnd
        "install",
        "export" -> index in 1 until targetEnd
        "add_library",
        "add_executable" -> index == 2 && values[1] == "ALIAS"
        else -> index == 0 && (name.startsWith("target_") || name == "generate_export_header")
      }

    for ((index, arg) in args.withIndex()) {
      if (!arg.literal) {
        for (match in expansion.findAll(arg.value)) {
          val key = match.groups[1] ?: continue
          val range = TextRange.from(arg.range.startOffset + key.range.first, key.value.length)
          val declaration = scope.variables[key.value]
          bind(call, range, declaration)
          if (declaration == null && key.value !in CMakeHelp.variables) {
            val other = scope.variables.keys.singleOrNull { it.equals(key.value, ignoreCase = true) }
            if (other != null) caseMismatches.getOrPut(call) { mutableMapOf() }[range] = other
          }
        }
      }
      val previous = values.getOrNull(index - 1)
      when {
        condition && previous == "COMMAND" -> bind(call, arg.range, commands[arg.value.lowercase()])
        condition && previous != "TARGET" ->
          if (!arg.literal && call.node.chars[arg.range.startOffset - 1] != '"') bind(call, arg.range, scope.variables[arg.value])
        name == "unset" && index == 0 || name == "list" && index == 1 -> bind(call, arg.range, scope.variables[arg.value])
        isTarget(index) -> {
          val imported = scope.imported[arg.value]
          if (imported != null) bind(call, arg.range, imported) else links.add(call to arg)
        }
      }
    }
    for (symbol in call.children.filterIsInstance<CMakeSymbol>()) {
      when (symbol.kind) {
        "function",
        "macro" -> commands[symbol.name.lowercase()] = symbol
        "target" -> {
          val local = "IMPORTED" in values && "GLOBAL" !in values
          (if (local) scope.imported else targets)[symbol.name] = symbol
        }
        else -> {
          val destination = if (name == "set" && values.lastOrNull() == "PARENT_SCOPE") scope.parent else scope
          destination?.variables?.put(symbol.name, symbol)
        }
      }
    }
    when (name) {
      "unset" -> (if (values.lastOrNull() == "PARENT_SCOPE") scope.parent else scope)?.variables?.remove(values.firstOrNull())
      "include",
      "add_subdirectory" -> {
        val file = call.pathReference()?.resolve() as? PsiFile ?: return
        visit(file, if (name == "include") scope else Bindings(scope))
      }
    }
  }
}

internal class CMakeFindUsages : FindUsagesProvider {
  override fun canFindUsagesFor(element: PsiElement) = element is CMakeSymbol

  override fun getHelpId(element: PsiElement): String? = null

  override fun getType(element: PsiElement) = (element as? CMakeSymbol)?.kind.orEmpty()

  override fun getDescriptiveName(element: PsiElement) = (element as? CMakeSymbol)?.name ?: element.text

  override fun getNodeText(element: PsiElement, useFullName: Boolean) = getDescriptiveName(element)
}

internal class CMakeReferencesSearch : QueryExecutorBase<PsiReference, ReferencesSearch.SearchParameters>(true) {
  override fun processQuery(params: ReferencesSearch.SearchParameters, consumer: Processor<in PsiReference>) {
    val symbol = params.elementToSearch as? CMakeSymbol ?: return
    val scope = params.effectiveSearchScope
    for ((call, refs) in symbol.containingFile.symbols.references) {
      ProgressManager.checkCanceled()
      if (!PsiSearchScopeUtil.isInScope(scope, call)) continue
      for (ref in refs) if (ref.isReferenceTo(symbol) && !consumer.process(ref)) return
    }
  }
}
