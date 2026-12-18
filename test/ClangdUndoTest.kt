package org.aosstudio.test

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.ex.DocumentEx
import com.intellij.openapi.project.Project
import com.intellij.platform.lsp.api.LspClientDescriptor
import com.intellij.platform.lsp.api.LspServerNotificationsHandler
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory
import com.intellij.util.ui.UIUtil
import java.lang.reflect.Proxy
import org.eclipse.lsp4j.*

class ClangdUndoTest : BasePlatformTestCase() {
  // clangd addresses documents by file URI, so the editor needs a local file.
  override fun createTempDirTestFixture() = IdeaTestFixtureFactory.getFixtureFactory().createTempDirTestFixture()

  fun testDiagnosticsDuringInlineRenameUndoAndRedo() {
    val file = myFixture.configureByText("frontend.h", "bool selectCandidate(int);\nMissing other;").virtualFile
    val document = myFixture.editor.document as DocumentEx
    // Use the installed plugin's client and document listener without starting a native server.
    val descriptor =
      file.fileType.javaClass.classLoader
        .loadClass("com.jetbrains.cidr.lang.Clangd\$Descriptor")
        .getDeclaredConstructor(Project::class.java)
        .apply { isAccessible = true }
        .newInstance(project) as LspClientDescriptor
    val uri = descriptor.getFileUri(file)
    val unrelated = Diagnostic(Range(Position(1, 0), Position(1, 7)), "Unknown type 'Missing'")
    val renamed = Diagnostic(Range(Position(0, 5), Position(0, 20)), "'chooseCandidate' declared here")

    fun parse(): PublishDiagnosticsParams {
      val diagnostics = if ("chooseCandidate" in document.text) listOf(unrelated, renamed) else listOf(unrelated)
      return PublishDiagnosticsParams(uri, diagnostics, document.modificationSequence)
    }

    var visible = emptyList<String>()
    val type = LspServerNotificationsHandler::class.java
    val handler =
      Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
        check(method.name == "publishDiagnostics")
        val update = args.single() as PublishDiagnosticsParams
        // IntelliJ discards diagnostics that don't match the current document version.
        if (update.version == document.modificationSequence) visible = update.diagnostics.map { it.message }
        null
      } as LspServerNotificationsHandler
    val client = descriptor.createLsp4jClient(handler)

    // Inline rename previews the new name, restores the old one and applies the workspace edit in one command.
    WriteCommandAction.runWriteCommandAction(project) {
      for (prefix in listOf("choose", "select", "choose")) document.replaceString(5, 11, prefix)
    }
    client.publishDiagnostics(parse())
    assertEquals(listOf(unrelated.message, renamed.message), visible)

    // Deliver each result one edit late. The first matches the final text, the second has the
    // same length but a different name. clangd skips publishing the identical final parse.
    var pending: PublishDiagnosticsParams? = null
    document.addDocumentListener(
      object : DocumentListener {
        override fun documentChanged(event: DocumentEvent) {
          val previous = pending
          pending = parse()
          if (previous != null) client.publishDiagnostics(previous)
        }
      },
      testRootDisposable,
    )

    myFixture.performEditorAction(IdeActions.ACTION_UNDO)
    UIUtil.dispatchAllInvocationEvents()
    assertEquals("bool selectCandidate(int);\nMissing other;", document.text)
    assertEquals(listOf(unrelated.message), visible)

    pending = null
    myFixture.performEditorAction(IdeActions.ACTION_REDO)
    UIUtil.dispatchAllInvocationEvents()
    assertEquals("bool chooseCandidate(int);\nMissing other;", document.text)
    assertEquals(listOf(unrelated.message, renamed.message), visible)
  }
}
