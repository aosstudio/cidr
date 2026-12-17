package com.jetbrains.cmake

import com.intellij.codeInspection.*
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor

// Report each missing terminator at its opener, even if several blocks end at EOF.
internal class CMakeBlockAnnotator : Annotator, DumbAware {
  override fun annotate(element: PsiElement, holder: AnnotationHolder) {
    if (element !is CMakeBlock || element.closing != null) return
    val start = element.opening
    holder.newAnnotation(HighlightSeverity.ERROR, "Expected end${start.command}()").range(start.firstChild).create()
  }
}

// Deprecated Commands in the CMake 3.31 cmake-commands(7) manual.
private val deprecatedCommands =
  setOf(
    "build_name",
    "exec_program",
    "export_library_dependencies",
    "install_files",
    "install_programs",
    "install_targets",
    "load_command",
    "make_directory",
    "output_required_files",
    "qt_wrap_cpp",
    "qt_wrap_ui",
    "remove",
    "subdir_depends",
    "subdirs",
    "use_mangled_mesa",
    "utility_source",
    "variable_requires",
    "write_file",
  )

internal class CMakeDeprecatedCommandInspection : LocalInspectionTool() {
  override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean) =
    object : PsiElementVisitor() {
      override fun visitElement(element: PsiElement) {
        if (element is CMakeCommand && element.command in deprecatedCommands) {
          holder.registerProblem(element.firstChild, "Deprecated CMake command", ProblemHighlightType.LIKE_DEPRECATED)
        }
      }
    }
}

internal class CMakeBlockArgumentsInspection : LocalInspectionTool() {
  override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean) =
    object : PsiElementVisitor() {
      override fun visitElement(element: PsiElement) {
        val call = element as? CMakeCommand ?: return
        val start = (call.parent as? CMakeBlock)?.opening ?: return
        if (call.command != "end" + start.command && !(call.command == "else" && start.command == "if")) return
        val args = call.arguments().toList()
        if (args.isEmpty()) return
        val expected = if (start.command == "if" || start.command == "while") start.arguments() else start.arguments().take(1)
        if (args.map { it.value } != expected.map { it.value }.toList()) {
          holder.registerProblem(
            call,
            TextRange(args.first().range.startOffset, args.last().range.endOffset),
            "Arguments do not match ${start.command}()",
            RemoveArguments,
          )
        }
      }
    }

  private object RemoveArguments : LocalQuickFix {
    override fun getFamilyName() = "Remove mismatched block arguments"

    override fun applyFix(project: Project, descriptor: ProblemDescriptor) {
      val call = descriptor.psiElement as? CMakeCommand ?: return
      val document = call.containingFile.viewProvider.document ?: return
      val start = call.textOffset
      // Remove only arguments, retaining any intervening comments.
      for (arg in call.arguments().toList().asReversed()) {
        document.deleteString(start + arg.rawRange.startOffset, start + arg.rawRange.endOffset)
      }
    }
  }
}

private val variableTokens = Regex("""\\.|\$(?:ENV|CACHE)?\{|}""")

internal class CMakeVariableInspection : LocalInspectionTool() {
  override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean) =
    object : PsiElementVisitor() {
      override fun visitElement(element: PsiElement) {
        val call = element as? CMakeCommand ?: return
        if ('$' !in call.node.chars) return
        for (arg in call.arguments()) {
          if (arg.literal) continue
          val stack = ArrayDeque<Int>()
          for (match in variableTokens.findAll(arg.value)) {
            when (match.value.first()) {
              '$' -> stack.addLast(match.range.first)
              '}' -> stack.removeLastOrNull()
            }
          }
          for (index in stack) holder.registerProblem(
            call,
            TextRange.from(arg.range.startOffset + index, 2),
            "Unclosed CMake variable reference",
          )
        }
        // Unknown names may be supplied by Gradle, a toolchain or a package.
        for ((range, other) in call.containingFile.symbols.caseMismatches[call].orEmpty()) {
          holder.registerProblem(call, range, "Variable names are case-sensitive. Did you mean '$other'?")
        }
      }
    }
}
