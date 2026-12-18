package com.jetbrains.cidr.lang

import com.android.tools.ndk.NativeWorkspace
import com.intellij.ide.projectView.PresentationData
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.tree.AsyncTreeModel
import com.intellij.ui.tree.StructureTreeModel
import com.intellij.ui.treeStructure.SimpleNode
import com.intellij.ui.treeStructure.SimpleTree
import com.intellij.ui.treeStructure.SimpleTreeStructure
import com.intellij.util.indexing.*
import com.intellij.util.io.EnumeratorStringDescriptor
import com.intellij.util.io.externalizer.StringCollectionExternalizer
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.tree.TreeUtil
import com.jetbrains.cidr.lang.psi.DIRECTIVE
import com.jetbrains.cidr.lang.psi.OCParserDefinition
import java.awt.event.InputEvent

internal class OCIncludes : FileBasedIndexExtension<String, List<String>>() {
  override fun getName() = index

  override fun getVersion() = 1

  override fun dependsOnFileContent() = true

  override fun getInputFilter() = DefaultFileTypeSpecificInputFilter(OCFileType)

  override fun getKeyDescriptor() = EnumeratorStringDescriptor.INSTANCE

  override fun getValueExternalizer() = StringCollectionExternalizer.STRING_LIST_EXTERNALIZER

  override fun getIndexer() =
    DataIndexer<String, List<String>, FileContent> { content ->
      val paths = mutableMapOf<String, MutableList<String>>()
      val lexer = OCParserDefinition().createLexer(null)
      lexer.start(content.contentAsText)
      while (lexer.tokenType != null) {
        if (lexer.tokenType == DIRECTIVE) {
          include.matchAt(lexer.tokenText, 0)?.let {
            val path = it.groupValues[1].ifEmpty { it.groupValues[2] }
            paths.getOrPut(path.substringAfterLast('/')) { mutableListOf() }.add(if (it.groups[1] != null) path else "<$path>")
          }
        }
        lexer.advance()
      }
      paths
    }

  companion object {
    private val index = ID.create<String, List<String>>("cidr.includes")
    private val include = Regex("""#\s*include\s*(?:"([^"]+)"|<([^>]+)>)""")

    fun neighbors(project: Project, file: VirtualFile, incoming: Boolean): Set<VirtualFile> {
      val files = FileBasedIndex.getInstance()
      val active = NativeWorkspace.selected(project)
      val fs = LocalFileSystem.getInstance()
      fun resolve(source: VirtualFile, paths: Iterable<String>): Set<VirtualFile> {
        val relevant = active.filter { source.toNioPath() in it.files }.ifEmpty { active }
        val roots by lazy {
          relevant.asSequence().flatMap { it.headers }.distinct().mapNotNull { fs.findFileByIoFile(it.dir) }.toList()
        }
        return paths.mapNotNullTo(linkedSetOf()) { spelling ->
          val path = spelling.removeSurrounding("<", ">")
          val sibling = if (path == spelling) source.parent?.findFileByRelativePath(path) else null
          sibling ?: roots.firstNotNullOfOrNull { it.findFileByRelativePath(path) }
        }
      }
      if (!incoming) return resolve(file, files.getFileData(index, file, project).values.flatten())
      val candidates = files.getContainingFiles(index, file.name, GlobalSearchScope.projectScope(project))
      return candidates.filterTo(linkedSetOf()) { source ->
        file in resolve(source, files.getFileData(index, source, project)[file.name].orEmpty())
      }
    }
  }
}

internal class IncludeHierarchy : OCNavigation() {
  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    val file = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
    val tree = SimpleTree()
    tree.isRootVisible = false
    val pane = JBScrollPane(tree)
    pane.preferredSize = JBUI.size(540, 360)
    val popup =
      JBPopupFactory.getInstance()
        .createComponentPopupBuilder(pane, tree)
        .setRequestFocus(true)
        .setProject(project)
        .setTitle("Include Hierarchy: ${file.name}")
        .setResizable(true)
        .setMovable(true)
        .createPopup()
    val root =
      object : SimpleNode(project) {
        override fun getChildren() = arrayOf<SimpleNode>(Branch(this, file, false, popup), Branch(this, file, true, popup))
      }
    val model = StructureTreeModel(SimpleTreeStructure.Impl(root), popup)
    tree.model = AsyncTreeModel(model, popup)
    TreeUtil.expand(tree, 2)
    popup.showInBestPositionFor(e.dataContext)
  }

  private class Branch(parent: SimpleNode, val file: VirtualFile, val incoming: Boolean, val popup: JBPopup) : SimpleNode(parent) {
    override fun getEqualityObjects() = arrayOf<Any>(file, incoming)

    override fun update(presentation: PresentationData) {
      if (parent !is Branch) {
        presentation.presentableText = if (incoming) "Included By" else "Includes"
      } else {
        presentation.presentableText = file.name
        presentation.locationString = file.parent?.presentableUrl?.removePrefix("${project?.basePath}/")
        presentation.setIcon(file.fileType.icon)
      }
    }

    override fun getChildren(): Array<SimpleNode> {
      if (!file.isValid || popup.isDisposed) return NO_CHILDREN
      val files = OCIncludes.neighbors(project!!, file, incoming)
      val ancestors = generateSequence(this) { it.parent as? Branch }.map { it.file }.toSet()
      return files.filterNot { it in ancestors }.sortedBy { it.name }.map { Branch(this, it, incoming, popup) }.toTypedArray()
    }

    override fun handleDoubleClickOrEnter(tree: SimpleTree, event: InputEvent) {
      if (parent !is Branch || !file.isValid) return
      popup.cancel()
      OpenFileDescriptor(project!!, file).navigate(true)
    }
  }
}
