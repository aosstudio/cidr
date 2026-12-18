package com.android.tools.ndk

import com.android.tools.idea.gradle.model.ndk.v2.IdeNativeAbi
import com.android.tools.idea.gradle.project.facet.ndk.NativeSourceRootType
import com.android.tools.idea.gradle.project.facet.ndk.NdkFacet
import com.android.tools.idea.gradle.project.model.NdkModuleModel
import com.android.tools.idea.gradle.project.model.V2NdkModel
import com.android.tools.idea.gradle.project.model.VariantAbi
import com.android.tools.idea.gradle.project.sync.GradleSyncListenerWithRoot
import com.android.tools.idea.ndk.*
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspClientManager
import com.intellij.ui.EditorNotifications
import com.intellij.util.concurrency.AppExecutorUtil
import com.jetbrains.cidr.lang.Clangd
import com.jetbrains.cidr.lang.OCLanguage
import com.jetbrains.cidr.lang.workspace.OCWorkspace
import java.io.File
import java.util.stream.Stream
import kotlin.streams.asStream

internal val NdkModuleModel.buildScript
  get() = (ndkModel as? V2NdkModel)?.nativeModule?.externalNativeBuildFile

// Follow only lists reported by the active Android model, stopping at the linked project.
internal fun Module.nativeBuildFile(directory: VirtualFile): VirtualFile? {
  val script = NdkModuleModel.get(this)?.buildScript ?: return null
  val root = script.parentFile.toPath()
  if (!directory.toNioPath().startsWith(root)) return null
  val files = NativeWorkspace.selected(this)?.files ?: return null
  return generateSequence(directory) { it.parent }
    .takeWhile { it.toNioPath().startsWith(root) }
    .mapNotNull { it.findChild(script.name) }
    .firstOrNull { it.toNioPath() in files } ?: LocalFileSystem.getInstance().findFileByIoFile(script)
}

class NativeWorkspace : NativeWorkspaceProvider, GradleSyncListenerWithRoot {
  override fun syncSucceeded(project: Project, rootProjectPath: String) = refresh(project)

  // Studio also sends this event after switching to a cached variant.
  override fun syncSkipped(project: Project) = refresh(project)

  private fun refresh(project: Project) {
    runReadActionBlocking {
      if (!project.isDisposed) {
        ModuleManager.getInstance(project).modules.forEach { it.putUserData(ACTIVE, null) }
      }
    }
    ApplicationManager.getApplication()
      .invokeLater(
        {
          if (!project.isDisposed) {
            facets(project).forEach(::registerSourceRoot)
            EditorNotifications.getInstance(project).updateAllNotifications()
          }
        },
        project.disposed,
      )
    AppExecutorUtil.getAppExecutorService().execute {
      val active = runReadActionBlocking { if (project.isDisposed) emptyList() else selected(project) }
      // AGP may create a build directory outside the watched roots. Refresh missing VFS nodes outside the read action.
      val fs = LocalFileSystem.getInstance()
      for (data in active) {
        for (path in data.files) {
          if (project.isDisposed) return@execute
          if (fs.findFileByNioFile(path) == null) fs.refreshAndFindFileByNioFile(path)
        }
      }
      if (!project.isDisposed) LspClientManager.getInstance(project).stopAndRestartClientsIfNeeded(Clangd::class.java)
    }
  }

  // Android's cpp node reads roots from the source-set module.
  private fun registerSourceRoot(facet: NdkFacet) {
    val model = facet.ndkModuleModel ?: return
    val script = model.buildScript ?: return
    val module = ModuleManager.getInstance(facet.module.project).findModuleByName(model.moduleName) ?: return
    val directory = script.parentFile ?: return
    val root = LocalFileSystem.getInstance().findFileByIoFile(directory) ?: return
    if (root in ModuleRootManager.getInstance(module).getSourceRoots(NativeSourceRootType)) return
    ModuleRootModificationUtil.updateModel(module) { roots ->
      val content =
        roots.contentEntries.firstOrNull { entry ->
          entry.file?.let { VfsUtilCore.isAncestor(it, root, false) } == true
        } ?: roots.addContentEntry(root.url, true)
      content.addSourceFolder(root.url, NativeSourceRootType, true)
    }
  }

  override fun getAdditionalNativeFiles(module: Module): Set<VirtualFile> {
    val data = selected(module) ?: return emptySet()
    val roots = ModuleRootManager.getInstance(module).getSourceRoots(NativeSourceRootType).map { it.toNioPath() }
    val fs = LocalFileSystem.getInstance()
    return data.files
      .asSequence()
      .filter { path -> roots.none { path.startsWith(it) } }
      .mapNotNull { fs.findFileByNioFile(it) }
      .toCollection(linkedSetOf())
  }

  override fun shouldShowInProjectView(module: Module, file: File): Boolean {
    val path = file.toPath().normalize()
    val model = NdkFacet.getInstance(module)?.ndkModuleModel ?: return false
    val moduleDir = model.rootDirPath.toPath()
    if (path.startsWith(moduleDir.resolve(".cxx")) || path.startsWith(moduleDir.resolve("build"))) return false
    if (!ShowUnknownFiles.enabled(module.project) && model.buildScript?.name == "CMakeLists.txt") {
      active(module)?.let {
        return path in it.compilation.files || path in it.directories
      }
    }
    val roots = ModuleRootManager.getInstance(module).getSourceRoots(NativeSourceRootType)
    return roots.any { path.startsWith(it.toNioPath()) } || selected(module)?.files?.contains(path) == true
  }

  override fun getNativeHeaderDirs(project: Project, moduleVariantAbi: ModuleVariantAbi): Set<NativeHeaderDir> {
    val module = ModuleManager.getInstance(project).findModuleByName(moduleVariantAbi.moduleName) ?: return emptySet()
    val facet = NdkFacet.getInstance(module) ?: return emptySet()
    return read(facet, VariantAbi(moduleVariantAbi.variantName, moduleVariantAbi.abiName))?.headers.orEmpty()
  }

  override fun getCompilerSettings(project: Project, filter: (ModuleVariantAbi) -> Boolean): Stream<NativeCompilerSetting> {
    val fs = LocalFileSystem.getInstance()
    return sequence {
      for (facet in facets(project)) {
        val name = facet.ndkModuleModel?.moduleName ?: continue
        for (key in configurations(facet).keys) {
          val id = ModuleVariantAbi(name, key.variant, key.abi)
          if (!filter(id)) continue
          val data = read(facet, key) ?: continue
          for (command in data.commands) {
            val source = fs.findFileByNioFile(command.file) ?: continue
            yield(
              NativeCompilerSetting(
                id,
                command.language(),
                command.compiler.toFile(),
                command.directory.toFile(),
                command.flags,
                source,
              ),
            )
          }
        }
      }
    }
      .asStream()
  }

  private class Snapshot(val abi: IdeNativeAbi, val compilation: Compilation) {
    // Filtering is called once per tree entry, including the directories leading to known files.
    val directories by lazy {
      buildSet {
        for (file in compilation.files) {
          var dir = file.parent
          while (dir != null && add(dir)) dir = dir.parent
        }
      }
    }
  }

  companion object {
    private val ACTIVE = Key.create<Snapshot>("com.android.tools.ndk.active")

    private fun facets(project: Project) =
      ModuleManager.getInstance(project).modules.asSequence().mapNotNull { NdkFacet.getInstance(it) }.distinct()

    private fun configurations(facet: NdkFacet): Map<VariantAbi, IdeNativeAbi> =
      (facet.ndkModuleModel?.ndkModel as? V2NdkModel)?.abiByVariantAbi.orEmpty()

    private fun read(facet: NdkFacet, key: VariantAbi?) = snapshot(facet, key)?.compilation

    private fun snapshot(facet: NdkFacet, key: VariantAbi?): Snapshot? {
      val abi = configurations(facet)[key ?: return null] ?: return null
      if (!abi.sourceFlagsFile.isFile) return null
      if (key != facet.selectedVariantAbi) return Compilation.load(abi)?.let { Snapshot(abi, it) }
      val module = facet.module
      val snapshot = module.getUserData(ACTIVE)
      if (snapshot != null && snapshot.abi === abi) return snapshot
      val data = Compilation.load(abi) ?: return null
      return Snapshot(abi, data).also { module.putUserData(ACTIVE, it) }
    }

    @JvmStatic
    fun selected(project: Project): List<Compilation> {
      if (OCLanguage.LANGUAGE_SUPPORT_DISABLED.get(project, false)) return emptyList()
      return OCWorkspace.getInstance(project).compilations().ifEmpty {
        facets(project).mapNotNull { read(it, it.selectedVariantAbi) }.toList()
      }
    }

    private fun active(module: Module) = NdkFacet.getInstance(module)?.let { snapshot(it, it.selectedVariantAbi) }

    internal fun selected(module: Module) = active(module)?.compilation
  }
}
