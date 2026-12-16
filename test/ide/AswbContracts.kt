package org.aosstudio.test

import com.android.sdklib.devices.Abi
import com.android.tools.ndk.run.NativeDebuggerAppContextProvider
import com.android.tools.ndk.run.SymbolDir
import com.android.tools.ndk.run.editor.NativeAndroidDebuggerState
import com.google.idea.bazel.cpp.CppSupportChecker
import com.google.idea.bazel.cpp.HeaderGuardHelper
import com.google.idea.bazel.cpp.qsync.CcProjectModelUpdater
import com.google.idea.blaze.android.run.BazelApplicationProjectContext
import com.google.idea.blaze.android.run.runner.BlazeAndroidDebuggerService
import com.google.idea.blaze.base.qsync.ReadonlyQuerySyncProject
import com.google.idea.blaze.base.scope.BlazeContext
import com.google.idea.blaze.base.settings.BlazeImportSettingsManager
import com.google.idea.blaze.base.settings.BuildSystemName
import com.google.idea.blaze.common.Label
import com.google.idea.blaze.qsync.project.ProjectPath
import com.google.idea.blaze.qsync.project.ProjectProto
import com.google.idea.blaze.qsync.project.ProjectProto.*
import com.intellij.lang.LanguageExtension
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiManager
import com.intellij.xdebugger.XDebuggerUtil
import com.intellij.xdebugger.evaluation.EvaluationMode
import com.jetbrains.cidr.execution.debugger.CidrDebuggerLanguageSupportManager
import com.jetbrains.cidr.execution.debugger.OCDebuggerLanguageSupport
import com.jetbrains.cidr.lang.*
import com.jetbrains.cidr.lang.toolchains.CidrCompilerSwitches
import com.jetbrains.cidr.lang.workspace.OCWorkspace
import com.jetbrains.cidr.project.workspace.CidrOwnModuleDetector
import java.lang.reflect.Proxy
import java.nio.file.Path

/** Run on a worker thread in a disposable, indexed Studio project with the public ASwB plugin loaded. */
object AswbContracts {
  @JvmStatic
  fun run(project: Project, toolchain: Path, source: VirtualFile, header: VirtualFile) {
    NativeContracts.main(emptyArray())
    val root = Path.of(checkNotNull(project.basePath))
    BlazeImportSettingsManager.getInstanceForTestingOnly(project).setImportSettingsForTests(root, BuildSystemName.Bazel)
    sync(project, root, toolchain, source)
    ReadAction.nonBlocking<Unit> { checkFiles(project, source, header) }.inSmartMode(project).executeSynchronously()
    checkDebugger(project, root, source)
  }

  private fun sync(project: Project, root: Path, toolchain: Path, source: VirtualFile) {
    val host = CidrCompilerSwitches(listOf("--target=x86_64-linux-gnu"))
    check(!CppSupportChecker.isSupportedCppConfiguration(host, root)) { "Accepted host compiler" }
    val resolver = ProjectPath.Resolver(root, root, root)
    // Supply only the path resolver. The updater, flag resolution, workspace and compiler are real.
    val type = ReadonlyQuerySyncProject::class.java
    val query =
      Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
        if (method.name != "getProjectPathResolver") throw UnsupportedOperationException(method.toString())
        resolver
      } as ReadonlyQuerySyncProject
    val updater = CcProjectModelUpdater.create(project)
    val path = ProjectPath.WorkspaceRelativeProjectPath(root.relativize(source.toNioPath()), Path.of(""))
    val clang = ProjectPath.AbsoluteProjectPath(toolchain.resolve("bin/clang++"), Path.of(""))
    val sysroot = ProjectPath.AbsoluteProjectPath(toolchain.resolve("sysroot"), Path.of(""))
    val settings = CcCompilerSettings(clang, "flags")
    val context = CcCompilationContext("jni", "JNI", mapOf(CcLanguage.CPP to settings))
    val label = Label("", "app", "jni")
    val target = CcTarget(label, mapOf(path to CcSourceFile(path, CcLanguage.CPP)), mapOf("jni" to context))
    for (version in listOf("1", "2")) {
      val flags =
        CcCompilerFlagSet(
          listOf(
            CcCompilerStringFlag("--target=", "x86_64-linux-android24"),
            CcCompilerPathFlag("--sysroot=", sysroot),
            CcCompilerStringFlag("-DANSWER=", version),
          ),
        )
      val builder = ProjectProto.Project.Builder()
      builder.ccWorkspace = CcWorkspace(mapOf(label to target), mapOf("flags" to flags))
      BlazeContext.create().use { progress ->
        updater.updateProjectModel(query, builder.build(), progress)
      }
      runReadActionBlocking {
        val configs = OCWorkspace.getInstance(project).getConfigurations("ASwB")
        check(configs.size == 1) { "Expected one active configuration" }
        val actual =
          checkNotNull(configs.single().getCompilerSettings(CLanguageKind.CPP, source.url))
            .compilerSwitches
            .getList(CidrCompilerSwitches.Format.RAW)
        val expected =
          listOf(
            "--target=x86_64-linux-android24",
            "--sysroot=${toolchain.resolve("sysroot")}",
            "-DANSWER=$version",
          )
        check(actual == expected) { "Expected $expected, got $actual" }
      }
    }
  }

  private fun checkFiles(project: Project, source: VirtualFile, header: VirtualFile) {
    val psi = PsiManager.getInstance(project)
    val include =
      ExtensionPointName.create<OCIncludeHelper>("cidr.lang.includeHelper").extensionList.first {
        it.javaClass.simpleName == "BlazeIncludeHelper"
      }
    check(
      include.showInCompletion(checkNotNull(psi.findFile(header))) == OCIncludeHelpers.ShowInCompletion.DEFAULT &&
        include.showInCompletion(checkNotNull(psi.findFile(source))) == OCIncludeHelpers.ShowInCompletion.DON_NOT_SHOW,
    ) {
      "Incorrect include candidates"
    }
    val module = ModuleManager.getInstance(project).modules.first()
    val detectors = ExtensionPointName.create<CidrOwnModuleDetector>("cidr.lang.ownModuleDetector").extensionList
    check(detectors.any { it.javaClass.simpleName == "BlazeOwnModuleDetector" && it.isOwnModule(module) }) {
      "Missing workspace module"
    }
    val start = "// sample\n#ifndef SAMPLE_H\n#define SAMPLE_H\n#if 1\nint n;\n#endif\n"
    val complete = start + "#endif\n"
    val factory = PsiFileFactory.getInstance(project)
    for (text in listOf(start, complete, complete + "int outside;\n", complete.replace("define SAMPLE_H", "define OTHER_H"))) {
      val file = factory.createFileFromText("sample.h", OCFileType, text)
      for (partial in listOf(false, true)) {
        val node = HeaderGuardHelper.findBeginIfndefHeaderGuardDirective(file, partial)
        val expected = text == complete || partial && text == start
        check(
          expected == (node != null) && (node == null || node.containingFile === file && node.text == "#ifndef SAMPLE_H"),
        ) {
          "Header guard with partial=$partial in $text"
        }
      }
    }
  }

  private fun checkDebugger(project: Project, root: Path, source: VirtualFile) {
    check(BlazeAndroidDebuggerService.isNdkPluginLoaded()) { "NDK plugin missing" }
    val service = BlazeAndroidDebuggerService.DefaultDebuggerService(project)
    val state = service.getDebuggerState(service.getDebugger(true)) as NativeAndroidDebuggerState
    check(state.workingDir == root.toString()) { "Wrong LLDB working directory" }
    val provider =
      ExtensionPointName.create<NativeDebuggerAppContextProvider>(
          "com.android.tools.ndk.run.NativeDebuggerAppContextProvider",
        )
        .getExtensionList(project)
        .first { it.javaClass.simpleName == "BazelNativeDebuggerAppContextProvider" }
    val symbols = listOf(SymbolDir.WithoutSubdirectories(root.resolve("symbols").toFile()))
    val deployed = BazelApplicationProjectContext.forDeployedApplication(project, "demo.jni", null, symbols)
    val running = BazelApplicationProjectContext.forRunningApplication(project, "demo.jni") { symbols }
    for (app in listOf(deployed, running)) {
      val ctx = checkNotNull(provider.getNativeDebuggerAppContext(app))
      check(
        ctx.project === project &&
          ctx.applicationId == "demo.jni" &&
          ctx.getSymDirs(listOf(Abi.X86_64)) == symbols &&
          ctx.sourceMap == mapOf("/proc/self/cwd" to root.toString()),
      ) {
        "Missing application symbols or source map"
      }
    }
    CidrDebuggerLanguageSupportManager.getInstance().createEditor(project, null)
    val language = OCLanguage.getInstance()
    val support =
      LanguageExtension<OCDebuggerLanguageSupport>("cidr.debugger.languageSupport").allForLanguageOrAny(language).first {
        it.javaClass.simpleName == "BlazeAndroidNativeDebuggerLanguageSupport"
      }
    val editor = checkNotNull(support.createEditor(null))
    val debugger = XDebuggerUtil.getInstance()
    val position = debugger.createPosition(source, 0)
    ApplicationManager.getApplication().invokeAndWait {
      runReadActionBlocking {
        for (mode in EvaluationMode.entries) {
          val expression = debugger.createExpression("message()", language, null, mode)
          val doc = editor.createDocument(project, expression, position, mode, null)
          val file = PsiDocumentManager.getInstance(project).getPsiFile(doc)
          check(doc.text == "message()" && file?.language === language) { mode }
        }
      }
    }
  }
}
