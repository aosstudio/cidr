package com.jetbrains.cmake

import com.intellij.lang.ASTNode
import com.intellij.lang.folding.FoldingBuilderEx
import com.intellij.lang.folding.FoldingDescriptor
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement

private val blocks = setOf("if", "foreach", "while", "function", "macro", "block")

internal class CMakeFoldingBuilder : FoldingBuilderEx(), DumbAware {
  override fun buildFoldRegions(root: PsiElement, document: Document, quick: Boolean): Array<FoldingDescriptor> {
    val folds = mutableListOf<FoldingDescriptor>()
    val stack = ArrayDeque<Pair<String, ASTNode>>()
    fun fold(node: ASTNode, start: Int, end: Int) {
      if (document.getLineNumber(end) > document.getLineNumber(start) + 1) {
        folds.add(FoldingDescriptor(node, TextRange(start, end)))
      }
    }
    for (node in root.node.getChildren(null)) {
      if (node.elementType != COMMAND) continue
      val name = node.firstChildNode.text.lowercase()
      val open = node.findChildByType(punctuation.getValue('(')) ?: continue
      fold(open, open.textRange.endOffset, node.textRange.endOffset - 1)
      if (name in blocks) {
        stack.addLast(name to node)
      } else if (name.startsWith("end") && stack.lastOrNull()?.first == name.substring(3)) {
        val start = stack.removeLast().second
        fold(start, start.textRange.endOffset, node.startOffset)
      }
    }
    return folds.toTypedArray()
  }

  override fun getPlaceholderText(node: ASTNode) = "..."

  override fun isCollapsedByDefault(node: ASTNode) = false
}
