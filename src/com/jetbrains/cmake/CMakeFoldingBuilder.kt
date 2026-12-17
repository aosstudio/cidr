package com.jetbrains.cmake

import com.intellij.lang.ASTNode
import com.intellij.lang.folding.FoldingBuilderEx
import com.intellij.lang.folding.FoldingDescriptor
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement

internal class CMakeFoldingBuilder : FoldingBuilderEx(), DumbAware {
  override fun buildFoldRegions(root: PsiElement, document: Document, quick: Boolean): Array<FoldingDescriptor> {
    val folds = mutableListOf<FoldingDescriptor>()
    fun fold(node: ASTNode, start: Int, end: Int) {
      if (document.getLineNumber(end) > document.getLineNumber(start) + 1) {
        folds.add(FoldingDescriptor(node, TextRange(start, end)))
      }
    }
    for (call in root.commands) {
      val node = call.node
      if (node.elementType != COMMAND) continue
      val open = node.findChildByType(punctuation.getValue('(')) ?: continue
      fold(open, open.textRange.endOffset, node.textRange.endOffset - 1)
      val block = call.parent as? CMakeBlock ?: continue
      if (call == block.firstChild && block.lastChild != call && (block.lastChild as? CMakeCommand)?.command == "end" + call.command) {
        fold(node, node.textRange.endOffset, block.lastChild.textOffset)
      }
    }
    return folds.toTypedArray()
  }

  override fun getPlaceholderText(node: ASTNode) = "..."

  override fun isCollapsedByDefault(node: ASTNode) = false
}
