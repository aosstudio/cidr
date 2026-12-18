package com.jetbrains.cidr.lang

import com.intellij.codeInsight.hint.HintManager
import com.intellij.lang.refactoring.RefactoringSupportProvider
import com.intellij.openapi.actionSystem.*
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.TextRange
import com.intellij.platform.lsp.api.LspClientManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.refactoring.RefactoringActionHandler
import com.intellij.util.concurrency.AppExecutorUtil
import org.eclipse.lsp4j.DefinitionParams
import org.eclipse.lsp4j.DocumentSymbolParams

internal class CppAction : AnAction() {
  override fun getActionUpdateThread() = ActionUpdateThread.BGT

  override fun update(e: AnActionEvent) {
    val file = e.getData(CommonDataKeys.VIRTUAL_FILE)
    e.presentation.isEnabledAndVisible =
      file?.fileType == OCFileType && file.extension !in setOf("c", "m") && e.getData(CommonDataKeys.EDITOR) != null
  }

  override fun actionPerformed(e: AnActionEvent) {
    val action = ActionManager.getInstance().getId(this)?.substringAfterLast('.') ?: return
    change(e.getData(CommonDataKeys.EDITOR) ?: return, CppChange.valueOf(action))
  }
}

internal class CppRefactoring : RefactoringSupportProvider() {
  override fun isAvailable(context: PsiElement) = context.containingFile?.virtualFile?.extension !in setOf("c", "m")

  override fun getIntroduceVariableHandler(): RefactoringActionHandler = Handler(CppChange.IntroduceVariable)

  override fun getIntroduceConstantHandler(): RefactoringActionHandler = Handler(CppChange.IntroduceConstant)

  override fun getIntroduceParameterHandler(): RefactoringActionHandler = Handler(CppChange.IntroduceParameter)

  override fun getExtractMethodHandler(): RefactoringActionHandler = Handler(CppChange.ExtractFunction)

  private class Handler(val operation: CppChange) : RefactoringActionHandler {
    override fun invoke(project: Project, editor: Editor, file: PsiFile, dataContext: DataContext) = change(editor, operation)

    override fun invoke(project: Project, elements: Array<out PsiElement>, dataContext: DataContext) {
      dataContext.getData(CommonDataKeys.EDITOR)?.let { change(it, operation) }
    }
  }
}

private fun change(editor: Editor, operation: CppChange) {
  val project = editor.project ?: return
  val doc = editor.document
  val file = FileDocumentManager.getInstance().getFile(doc) ?: return
  fun hint(message: String) = HintManager.getInstance().showErrorHint(editor, message)
  val selection = editor.selectionModel
  val range = TextRange(selection.selectionStart, selection.selectionEnd)
  if (operation.suggestion != null && range.isEmpty) return hint("Select the C++ code to refactor")
  val stamp = doc.modificationStamp
  val text = doc.immutableCharSequence.toString()
  val name = operation.suggestion?.let { Messages.showInputDialog(project, "Name", operation.title, null, it, null)?.trim() ?: return }
  AppExecutorUtil.getAppExecutorService().execute {
    if (project.isDisposed) return@execute
    val client = LspClientManager.getInstance(project).getClients(Clangd::class.java).firstOrNull()
    val ast = client?.sendRequestSync { (it as ClangdServer).ast(DocumentSymbolParams(client.getDocumentIdentifier(file))) }
    val result =
      try {
        requireNotNull(ast) { "Wait for clangd to finish parsing the file after project sync" }
        val source = CppSource(text, ast)
        val edits =
          if (operation == CppChange.GenerateDefinitions) {
            val (pos, edit) = source.definition(range)
            val id = client.getDocumentIdentifier(file)
            val definitions = client.sendRequestSync { it.textDocumentService.definition(DefinitionParams(id, pos)) }
            val exists =
              definitions?.map(
                { locations -> locations.any { it.uri != id.uri || it.range.start != pos } },
                { links -> links.any { it.targetUri != id.uri || it.targetSelectionRange.start != pos } },
              )
            require(exists != true) { "clangd found an existing definition" }
            listOf(edit)
          } else source.plan(operation, range, name)
        Result.success(edits)
      } catch (e: IllegalArgumentException) {
        Result.failure(e)
      }
    ApplicationManager.getApplication()
      .invokeLater(
        {
          if (editor.isDisposed) return@invokeLater
          fun current(): Boolean {
            if (doc.modificationStamp == stamp) return true
            hint("The file changed. Run the action again.")
            return false
          }
          if (!current()) return@invokeLater
          val edits =
            result
              .getOrElse {
                hint(it.message ?: "Unsupported selection")
                return@invokeLater
              }
              .toMutableList()
          if (name == null) {
            val first = edits.first()
            val code =
              Messages.showMultilineInputDialog(project, "Review the generated C++ code", operation.title, first.code, null, null)
                ?: return@invokeLater
            if (code.isBlank()) return@invokeLater
            // The dialog trims the indentation and the newline before the closing brace.
            edits[0] = first.copy(code = first.code.replaceFirst(first.code.trim(), code.trim()))
          }
          if (editor.isDisposed || !FileDocumentManager.getInstance().requestWriting(doc, project) || !current()) return@invokeLater
          WriteCommandAction.writeCommandAction(project).withName(operation.title).run<RuntimeException> {
            for (edit in edits) doc.replaceString(edit.start, edit.end, edit.code)
          }
        },
        project.disposed,
      )
  }
}
