package com.jetbrains.cidr.lang

import com.intellij.codeInsight.hint.HintManager
import com.intellij.openapi.actionSystem.*
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspClientManager
import com.intellij.util.concurrency.AppExecutorUtil
import java.net.URI
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import org.eclipse.lsp4j.DocumentSymbolParams
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.jsonrpc.services.JsonRequest
import org.eclipse.lsp4j.services.LanguageServer

internal interface ClangdServer : LanguageServer {
  @JsonRequest("textDocument/ast") fun ast(params: DocumentSymbolParams): CompletableFuture<CppNode?>

  @JsonRequest("textDocument/switchSourceHeader") fun switchSourceHeader(file: TextDocumentIdentifier): CompletableFuture<String>
}

internal abstract class OCNavigation : AnAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    e.presentation.isEnabledAndVisible = e.project != null && e.getData(CommonDataKeys.VIRTUAL_FILE)?.fileType == OCFileType
  }
}

internal class SwitchHeaderSource : OCNavigation() {
  override fun actionPerformed(e: AnActionEvent) {
    val project = e.project ?: return
    val file = e.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
    val editor = e.getData(CommonDataKeys.EDITOR)
    AppExecutorUtil.getAppExecutorService().execute {
      if (project.isDisposed) return@execute
      val target = counterpart(project, file)
      ApplicationManager.getApplication()
        .invokeLater(
          {
            if (target != null && target.isValid) OpenFileDescriptor(project, target).navigate(true)
            else if (editor != null && !editor.isDisposed)
              HintManager.getInstance().showInformationHint(editor, "No matching header or source file")
          },
          project.disposed,
        )
    }
  }

  private fun counterpart(project: Project, file: VirtualFile): VirtualFile? {
    val client = LspClientManager.getInstance(project).getClients(Clangd::class.java).firstOrNull()
    if (client != null) {
      val id = client.getDocumentIdentifier(file)
      val uri = client.sendRequestSync { (it as ClangdServer).switchSourceHeader(id) }
      if (!uri.isNullOrEmpty() && uri.startsWith("file:")) {
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(Path.of(URI(uri)))?.let {
          return it
        }
      }
    }
    return runReadActionBlocking {
      file.parent?.children?.singleOrNull {
        it.fileType == OCFileType &&
          it.nameWithoutExtension == file.nameWithoutExtension &&
          OCFileTypeHelpers.isHeaderFile(it.name) != OCFileTypeHelpers.isHeaderFile(file.name)
      }
    }
  }
}
