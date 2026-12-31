package com.jetbrains.cidr.lang

import com.android.tools.ndk.Compilation
import com.android.tools.ndk.NativeWorkspace
import com.google.gson.stream.JsonWriter
import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.ex.DocumentEx
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.Lsp4jClient
import com.intellij.platform.lsp.api.LspIntegrationProvider
import com.intellij.platform.lsp.api.LspServerNotificationsHandler
import com.intellij.platform.lsp.api.ProjectWideLspClientDescriptor
import com.intellij.platform.lsp.api.customization.LspCustomization
import com.intellij.platform.lsp.api.customization.LspDocumentHighlightsSupport
import com.intellij.platform.lsp.api.customization.LspFormattingSupport
import com.intellij.platform.lsp.api.customization.LspRenameSupport
import com.intellij.platform.lsp.api.customization.LspSemanticTokensSupport
import com.intellij.psi.PsiFile
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.SemanticTokenTypes

class Clangd : LspIntegrationProvider {
  override fun fileOpened(project: Project, file: VirtualFile, clientStarter: LspIntegrationProvider.LspClientStarter) {
    if (file.fileType != OCFileType || !TrustedProjects.isProjectTrusted(project)) return
    if (NativeWorkspace.selected(project).any { it.commands.isNotEmpty() }) {
      clientStarter.ensureClientStarted(Descriptor(project))
    }
  }

  private class Descriptor(project: Project) : ProjectWideLspClientDescriptor(project, "clangd") {
    override val lsp4jServerClass = ClangdServer::class.java

    override fun createLsp4jClient(handler: LspServerNotificationsHandler) =
      Lsp4jClient(
        object : LspServerNotificationsHandler by handler {
          override fun publishDiagnostics(params: PublishDiagnosticsParams) {
            val version = params.version
            val file = if (version == null || project.isDisposed) null else findFileByUri(params.uri)
            val document = file?.let { FileDocumentManager.getInstance().getCachedDocument(it) as? DocumentEx }
            if (version == null || document == null || !ClangdUndo.hasHistory(document)) {
              handler.publishDiagnostics(params)
              return
            }
            // A single undo can yield read access between template edits. Wait for the EDT
            // to finish the command before comparing the server snapshot with the final text.
            ApplicationManager.getApplication()
              .invokeLater(
                {
                  params.version = ClangdUndo.reconcile(document, version)
                  handler.publishDiagnostics(params)
                },
                project.disposed,
              )
          }
        },
      )

    override val lspCustomization =
      object : LspCustomization() {
        override val renameCustomizer =
          object : LspRenameSupport() {
            override fun shouldRunRename(psiFile: PsiFile) = psiFile.fileType == OCFileType
          }

        override val documentHighlightsCustomizer =
          object : LspDocumentHighlightsSupport() {
            override fun shouldAskServerForDocumentHighlights(psiFile: PsiFile) = psiFile.fileType == OCFileType
          }

        override val semanticTokensCustomizer =
          object : LspSemanticTokensSupport() {
            private val macro = TextAttributesKey.createTextAttributesKey("OC.MACRONAME", DefaultLanguageHighlighterColors.METADATA)
            private val namespace =
              TextAttributesKey.createTextAttributesKey("OC.NAMESPACE", DefaultLanguageHighlighterColors.INSTANCE_FIELD)

            // The platform default only requests tokens for plain text and TextMate PSI.
            override fun shouldAskServerForSemanticTokens(psiFile: PsiFile) = psiFile.fileType == OCFileType

            override fun getTextAttributesKey(tokenType: String, modifiers: List<String>): TextAttributesKey? =
              when (tokenType) {
                SemanticTokenTypes.Macro -> macro
                SemanticTokenTypes.Namespace -> namespace
                else -> super.getTextAttributesKey(tokenType, modifiers)
              }
          }

        override val formattingCustomizer =
          object : LspFormattingSupport() {
            // clangd advertises formatting statically, without per-file registration.
            override fun shouldFormatThisFileExclusivelyByServer(
              file: VirtualFile,
              ideCanFormatThisFileItself: Boolean,
              serverExplicitlyWantsToFormatThisFile: Boolean,
            ) = isSupportedFile(file)
          }
      }

    override fun isSupportedFile(file: VirtualFile) = file.fileType == OCFileType

    override fun getLanguageId(file: VirtualFile) = if (file.extension == "c") "c" else "cpp"

    override fun createCommandLine(): GeneralCommandLine {
      val plugin = checkNotNull(PluginManagerCore.getPlugin(PluginId.getId("com.android.tools.ndk")))
      val binary = if (System.getProperty("os.name").startsWith("Windows")) "clangd.exe" else "clangd"
      val clangd = plugin.pluginPath.resolve("clang/bin").resolve(binary)
      val dir = Path.of(PathManager.getSystemPath(), "android-ndk", project.locationHash)
      val active = runReadActionBlocking { NativeWorkspace.selected(project) }
      if (active.isEmpty()) throw ExecutionException("No synchronized native configuration")
      try {
        Files.createDirectories(dir)
        val temp = Files.createTempFile(dir, "commands", ".json")
        try {
          writeDatabase(temp, active)
          Files.move(
            temp,
            dir.resolve("compile_commands.json"),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
          )
        } finally {
          Files.deleteIfExists(temp)
        }
      } catch (ex: IOException) {
        throw ExecutionException("Cannot prepare clangd compilation database", ex)
      }
      val settings = project.service<ClangdSettings>().state
      return GeneralCommandLine(
        clangd.toString(),
        "--compile-commands-dir=$dir",
        "--clang-tidy=${settings.tidy}",
        "--fallback-style=${settings.style}",
      )
    }

    private fun writeDatabase(path: Path, active: List<Compilation>) {
      JsonWriter(Files.newBufferedWriter(path)).use { json ->
        json.beginArray()
        for (compilation in active) {
          for (command in compilation.commands) {
            json.beginObject()
            json.name("directory").value(command.directory.toString())
            json.name("file").value(command.file.toString())
            json.name("arguments").beginArray().value(command.compiler.toString())
            for (flag in command.flags) json.value(flag)
            // AGP stores the translation unit separately from the IDE flags.
            json.value("-c").value(command.file.toString()).endArray()
            json.endObject()
          }
        }
        json.endArray()
      }
    }
  }
}
