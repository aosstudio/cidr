package org.aosstudio.test

import com.intellij.openapi.util.TextRange
import com.jetbrains.cidr.lang.*
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.eclipse.lsp4j.*
import org.eclipse.lsp4j.jsonrpc.Launcher

/** Check the spelling ranges returned by the shipped clangd, then compile the edits with the NDK. */
object CppEditsTest {
  @JvmStatic
  fun main(args: Array<String>) {
    val (clangd, output) = args
    val text =
      """
      class Point {
        int x, y;
        const int level = 2;
      public:
        int getX() const { return x; }
        int count() const { long n = 1; return n; }
        int sum(int a) const { return /* offset 😀 */ a * 3 + y; }
        bool positive(int a) const { return a && a > 1; }
      };
      """
        .trimIndent()
    val uri = Path.of(output).toUri().toString()
    val process =
      ProcessBuilder(clangd, "--log=error", "--background-index=0", "--enable-config=0", "--clang-tidy=0")
        .redirectError(ProcessBuilder.Redirect.INHERIT)
        .start()
    val executor = Executors.newVirtualThreadPerTaskExecutor()
    val root =
      try {
        val client =
          Launcher.Builder<ClangdServer>()
            .setLocalService(this)
            .setRemoteInterface(ClangdServer::class.java)
            .setInput(process.inputStream)
            .setOutput(process.outputStream)
            .setExecutorService(executor)
            .create()
        client.startListening()
        val server = client.remoteProxy
        server.initialize(InitializeParams().apply { capabilities = ClientCapabilities() }).get(30, TimeUnit.SECONDS)
        server.initialized(InitializedParams())
        server.textDocumentService.didOpen(DidOpenTextDocumentParams(TextDocumentItem(uri, "cpp", 1, text)))
        val tree = checkNotNull(server.ast(DocumentSymbolParams(TextDocumentIdentifier(uri))).get(30, TimeUnit.SECONDS))
        server.shutdown().get(30, TimeUnit.SECONDS)
        server.exit()
        process.waitFor(5, TimeUnit.SECONDS)
        tree
      } finally {
        process.destroy()
        executor.shutdownNow()
      }
    val source = CppSource(text, root)
    fun select(code: String) = TextRange.from(text.indexOf(code), code.length)
    val edits =
      source.plan(CppChange.GenerateGetterAndSetter, select("Point"), null) +
        source.plan(CppChange.ExtractFunction, select("a * 3"), "scale") +
        source.plan(CppChange.IntroduceTypedef, select("long"), "Count")
    val code = StringBuilder(text)
    for (edit in edits) code.replace(edit.start, edit.end, edit.code)
    check("setLevel" !in code && "getLevel" in code)
    check(runCatching { source.plan(CppChange.IntroduceVariable, select("a > 1"), "test") }.exceptionOrNull() is IllegalArgumentException)
    code.append("\nint use(Point &p) { p.setY(2); return p.getY() + p.sum(4); }\n")
    Path.of(output).toFile().writeText(code.toString())
  }

  @org.eclipse.lsp4j.jsonrpc.services.JsonNotification("textDocument/publishDiagnostics")
  fun diagnostics(params: PublishDiagnosticsParams) {
    check(params.diagnostics.none { it.severity == DiagnosticSeverity.Error }) { params.diagnostics }
  }
}
