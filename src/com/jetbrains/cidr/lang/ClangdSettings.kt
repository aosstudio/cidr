package com.jetbrains.cidr.lang

import com.intellij.openapi.components.*
import com.intellij.openapi.options.BoundConfigurable
import com.intellij.openapi.project.Project
import com.intellij.platform.lsp.api.LspClientManager
import com.intellij.ui.dsl.builder.*
import com.intellij.util.concurrency.AppExecutorUtil

@Service(Service.Level.PROJECT)
@State(name = "ClangdSettings", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
internal class ClangdSettings : SimplePersistentStateComponent<ClangdSettings.Options>(Options()) {
  class Options : BaseState() {
    var tidy by property(true)
    var style by string("LLVM")
  }
}

internal class ClangdConfigurable(private val project: Project) : BoundConfigurable("C/C++") {
  override fun createPanel() = panel {
    val options = project.service<ClangdSettings>().state
    row {
      checkBox("Run clang-tidy checks")
        .bindSelected(options::tidy)
        .comment("Configure checks in .clang-tidy. Only checks supported by clangd run in the editor.")
    }
    row("clang-format fallback style:") {
      comboBox(listOf("LLVM", "Google", "Chromium", "Mozilla", "WebKit", "Microsoft", "GNU"))
        .bindItem(options::style)
        .comment("Used when clangd cannot find a .clang-format or _clang-format file.")
    }
  }

  override fun apply() {
    if (!isModified) return
    super.apply()
    AppExecutorUtil.getAppExecutorService().execute {
      if (!project.isDisposed) LspClientManager.getInstance(project).stopAndRestartClientsIfNeeded(Clangd::class.java)
    }
  }
}
