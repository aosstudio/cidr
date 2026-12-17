package com.jetbrains.cmake

import com.intellij.icons.AllIcons
import com.intellij.ide.structureView.*
import com.intellij.lang.Language
import com.intellij.lang.PsiStructureViewFactory
import com.intellij.navigation.ItemPresentation
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAware
import com.intellij.pom.Navigatable
import com.intellij.psi.NavigatablePsiElement
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.ui.breadcrumbs.BreadcrumbsProvider

internal class CMakeStructure : PsiStructureViewFactory, DumbAware {
  override fun getStructureViewBuilder(file: PsiFile) =
    object : TreeBasedStructureViewBuilder() {
      override fun createStructureViewModel(editor: Editor?) =
        StructureViewModelBase(file, editor, Entry(file)).withSuitableClasses(CMakeBlock::class.java, CMakeCommand::class.java)
    }

  private class Entry(private val item: NavigatablePsiElement) : StructureViewTreeElement, ItemPresentation, Navigatable by item {
    override fun getPresentation() = this

    override fun getValue() = item

    override fun getPresentableText() = if (item.isValid) item.label() else null

    override fun getIcon(unused: Boolean) =
      when (item) {
        is PsiFile -> CMakeListsFileType.icon
        is CMakeBlock -> AllIcons.Nodes.Function
        else -> if (item.isValid && (item as CMakeCommand).command.startsWith("add_")) AllIcons.Nodes.Target else AllIcons.Nodes.Variable
      }

    override fun getChildren(): Array<StructureViewTreeElement> {
      if (!item.isValid) return emptyArray()
      return item.children
        .mapNotNull {
          when {
            it is CMakeBlock -> Entry(it)
            it is CMakeCommand && it != (item as? CMakeBlock)?.opening && it.children.firstOrNull() is CMakeSymbol -> Entry(it)
            else -> null
          }
        }
        .toTypedArray()
    }
  }
}

private fun PsiElement.label(): String =
  when (this) {
    is CMakeBlock -> opening.label()
    is CMakeCommand -> {
      val title = (children.firstOrNull() as? CMakeSymbol)?.name ?: arguments().joinToString(" ") { it.value }.take(80)
      "$command($title)"
    }
    else -> containingFile.name
  }

internal class CMakeBreadcrumbs : BreadcrumbsProvider, DumbAware {
  override fun getLanguages(): Array<Language> = arrayOf(CMakeLanguage)

  override fun acceptElement(element: PsiElement) =
    element is CMakeBlock ||
      element is CMakeCommand && element != (element.parent as? CMakeBlock)?.opening && element.children.firstOrNull() is CMakeSymbol

  override fun getElementInfo(element: PsiElement) = element.label()
}
