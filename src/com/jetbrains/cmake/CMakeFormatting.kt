package com.jetbrains.cmake

import com.intellij.application.options.CodeStyleAbstractConfigurable
import com.intellij.application.options.SmartIndentOptionsEditor
import com.intellij.application.options.TabbedLanguageCodeStylePanel
import com.intellij.formatting.*
import com.intellij.formatting.Indent
import com.intellij.lang.ASTNode
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFile
import com.intellij.psi.TokenType
import com.intellij.psi.codeStyle.*
import com.intellij.psi.formatter.common.AbstractBlock

internal class CMakeCodeStyle : LanguageCodeStyleSettingsProvider() {
  override fun getLanguage() = CMakeLanguage

  override fun getCodeSample(settingsType: SettingsType) =
    "if(ENABLE_JNI)\n    add_library(native SHARED\n        native.cpp\n    )\nendif()\n"

  override fun getIndentOptionsEditor() = SmartIndentOptionsEditor(this)

  override fun customizeSettings(consumer: CodeStyleSettingsCustomizable, settingsType: SettingsType) {
    if (settingsType == SettingsType.INDENT_SETTINGS)
      consumer.showStandardOptions("USE_TAB_CHARACTER", "TAB_SIZE", "INDENT_SIZE", "CONTINUATION_INDENT_SIZE")
  }

  override fun customizeDefaults(common: CommonCodeStyleSettings, indent: CommonCodeStyleSettings.IndentOptions) {
    indent.INDENT_SIZE = 4
    indent.CONTINUATION_INDENT_SIZE = 4
  }

  override fun createConfigurable(settings: CodeStyleSettings, modelSettings: CodeStyleSettings) =
    object : CodeStyleAbstractConfigurable(settings, modelSettings, language.id) {
      override fun createPanel(settings: CodeStyleSettings) =
        object : TabbedLanguageCodeStylePanel(CMakeLanguage, settings, modelSettings) {
          override fun initTabs(settings: CodeStyleSettings) = addIndentOptionsTab(settings)
        }
    }
}

internal class CMakeFormatting : FormattingModelBuilder {
  override fun createModel(formattingContext: FormattingContext): FormattingModel {
    val file = formattingContext.containingFile
    val model =
      FormattingModelProvider.createFormattingModelForPsiFile(
        file,
        ScriptBlock(file.node, Indent.getNoneIndent()),
        formattingContext.codeStyleSettings,
      )
    return object : FormattingModel by model {
      // Newlines inside a single argument or bracket comment belong to its value.
      override fun shiftIndentInsideRange(node: ASTNode?, range: TextRange, indent: Int) = range
    }
  }

  private class ScriptBlock(node: ASTNode, private val indent: Indent, private val range: TextRange = node.textRange) :
    AbstractBlock(node, null, null) {
    override fun getTextRange() = range

    override fun getIndent() = indent

    override fun isLeaf() = node.psi !is PsiFile && node.psi !is CMakeBlock && node.psi !is CMakeCommand

    override fun getChildIndent() =
      when (node.psi) {
        is CMakeBlock -> Indent.getNormalIndent()
        is CMakeCommand -> Indent.getContinuationIndent()
        else -> Indent.getNoneIndent()
      }

    override fun buildChildren(): List<Block> {
      if (isLeaf) return emptyList()
      val parent = node.psi
      val result = mutableListOf<Block>()
      val open = node.findChildByType(punctuation.getValue('('))
      val close = if (node.elementType == COMMAND) node.lastChildNode else null
      var next = node.firstChildNode
      while (next != null) {
        val first = next
        next = first.treeNext
        if (first.elementType == TokenType.WHITE_SPACE) continue
        val command = (first.psi as? CMakeCommand)?.command
        val nested =
          when (parent) {
            is CMakeBlock ->
              first != node.firstChildNode && command != "end" + parent.opening.command && command != "else" && command != "elseif"
            is CMakeCommand -> first != node.firstChildNode && first != open && first != close
            else -> false
          }
        var end = first.textRange.endOffset
        // Keep adjacent tokens (quotes, expansions, escaped spaces and punctuation) in one argument.
        if (nested && parent is CMakeCommand && first.elementType != COMMENT) {
          while (next != null && next != close && next.elementType != TokenType.WHITE_SPACE && next.elementType != COMMENT) {
            end = next.textRange.endOffset
            next = next.treeNext
          }
        }
        result.add(ScriptBlock(first, if (nested) childIndent else Indent.getNoneIndent(), TextRange(first.startOffset, end)))
      }
      return result
    }

    override fun getSpacing(child1: Block?, child2: Block): Spacing? {
      val left = (child1 as? ScriptBlock)?.node ?: return null
      val right = (child2 as ScriptBlock).node
      val tight =
        node.psi is CMakeCommand &&
          (left == node.firstChildNode ||
            left == node.findChildByType(punctuation.getValue('(')) ||
            (node.elementType == COMMAND && right == node.lastChildNode))
      val spaces = if (tight) 0 else 1
      return Spacing.createSpacing(spaces, spaces, 0, true, 2)
    }
  }
}
