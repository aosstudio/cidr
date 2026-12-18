package com.jetbrains.cidr.lang

import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.ex.DocumentEx
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Key

// Inline rename replays the template edits inside a single undo. clangd may parse the
// restored text early and skip publishing it again at the last document version.
internal class ClangdUndo : DocumentListener {
  override fun beforeDocumentChange(event: DocumentEvent) {
    val document = event.document as? DocumentEx ?: return
    if (FileDocumentManager.getInstance().getFile(document)?.fileType != OCFileType) return
    val project = CommandProcessor.getInstance().currentCommandProject
    if (project == null || !UndoManager.getInstance(project).isUndoOrRedoInProgress) {
      document.putUserData(history, null)
      return
    }
    val versions = document.getUserData(history) ?: linkedMapOf<Int, CharSequence>().also { document.putUserData(history, it) }
    // Bound the retained immutable snapshots even if clangd is unavailable during a large undo.
    if (versions.size >= 128) versions.remove(versions.keys.first())
    versions[document.modificationSequence] = document.immutableCharSequence
  }

  companion object {
    private val history = Key.create<MutableMap<Int, CharSequence>>("cidr.clangd.undo")

    fun hasHistory(document: DocumentEx) = document.getUserData(history) != null

    fun reconcile(document: DocumentEx, version: Int): Int {
      val versions = document.getUserData(history) ?: return version
      val current = document.modificationSequence
      if (version != current) {
        val text = versions[version] ?: return version
        if (!text.contentEquals(document.immutableCharSequence)) return version
      }
      document.putUserData(history, null)
      return current
    }
  }
}
