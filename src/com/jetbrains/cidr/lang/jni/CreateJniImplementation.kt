package com.jetbrains.cidr.lang.jni

import com.intellij.codeInsight.intention.PsiElementBaseIntentionAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.psi.*

private fun PsiType.jniType(): String =
  when (this) {
    is PsiArrayType -> if (componentType is PsiPrimitiveType) componentType.jniType() + "Array" else "jobjectArray"
    is PsiPrimitiveType -> if (canonicalText == "void") "void" else "j$canonicalText"
    else ->
      when ((this as? PsiClassType)?.rawType()?.canonicalText) {
        "java.lang.String",
        "String" -> "jstring"
        "java.lang.Class",
        "Class" -> "jclass"
        "java.lang.Throwable",
        "Throwable" -> "jthrowable"
        else -> "jobject"
      }
  }

private fun JniMethod.stub(name: String, cpp: Boolean) = buildString {
  val returnType = method.returnType!!.jniType()
  if (cpp) append("extern \"C\" ")
  append("JNIEXPORT $returnType JNICALL\n$name(JNIEnv *env, ")
  append(if (static) "jclass clazz" else "jobject thiz")
  method.parameterList.parameters.forEachIndexed { i, param -> append(", ${param.type.jniType()} arg$i") }
  append(") {\n    // TODO: Implement ${method.name}\n")
  if (returnType != "void") append("    return 0;\n")
  append("}\n")
}

private fun PsiElement.sourceSet() =
  generateSequence(containingFile.containingDirectory) { it.parentDirectory }
    .firstOrNull { (it.name == "java" || it.name == "kotlin") && it.parentDirectory?.parentDirectory?.name == "src" }
    ?.parentDirectory

internal class CreateJniImplementation : PsiElementBaseIntentionAction() {
  override fun getFamilyName() = "Create JNI implementation"

  override fun getText() = familyName

  override fun startInWriteAction() = false

  override fun isAvailable(project: Project, editor: Editor?, element: PsiElement): Boolean {
    if (DumbService.isDumb(project)) return false
    val jni = element.nativeDeclaration() ?: return false
    return editor != null &&
      jni.method.returnType != null &&
      element.sourceSet() != null &&
      (!jni.overloaded || jni.longName != null) &&
      jni.exports(includeAmbiguous = true).isEmpty()
  }

  override fun invoke(project: Project, editor: Editor?, element: PsiElement) {
    val jni = element.nativeDeclaration() ?: return
    val name = if (jni.overloaded) jni.longName ?: return else jni.shortName
    val sourceSet = element.sourceSet() ?: return
    val dirs = listOfNotNull(sourceSet.findSubdirectory("cpp"), sourceSet.findSubdirectory("jni"))
    val files = dirs.flatMap { it.files.toList() }.filter { it.virtualFile.extension in setOf("cpp", "cc", "cxx", "c") }
    if (files.size <= 1) {
      insert(jni, name, sourceSet, dirs.firstOrNull(), files.singleOrNull())
      return
    }
    val paths = files.associateBy { "${it.containingDirectory.name}/${it.name}" }
    JBPopupFactory.getInstance()
      .createPopupChooserBuilder(paths.keys.sorted())
      .setTitle("Destination for $name")
      .setItemChosenCallback { path ->
        insert(jni, name, sourceSet, null, paths.getValue(path))
      }
      .createPopup()
      .showInBestPositionFor(requireNotNull(editor))
  }

  private fun insert(jni: JniMethod, name: String, sourceSet: PsiDirectory, dir: PsiDirectory?, target: PsiFile?) {
    if (
      DumbService.isDumb(sourceSet.project) ||
        !jni.source.isValid ||
        !sourceSet.isValid ||
        target?.isValid == false ||
        jni.exports(includeAmbiguous = true).isNotEmpty()
    )
      return
    val project = sourceSet.project
    val code = jni.stub(name, target?.virtualFile?.extension != "c")
    val command = WriteCommandAction.writeCommandAction(project, *listOfNotNull(target).toTypedArray()).withName(familyName)
    val destination =
      command.compute<OpenFileDescriptor, RuntimeException> {
        val file = target ?: (dir ?: sourceSet.createSubdirectory("cpp")).createFile("native-lib.cpp")
        val manager = PsiDocumentManager.getInstance(project)
        val document = requireNotNull(manager.getDocument(file))
        if (!Regex("""(?m)^\h*#\h*include\h*[<"]jni\.h[>"]""").containsMatchIn(document.charsSequence))
          document.insertString(0, "#include <jni.h>\n")
        val offset = document.textLength
        val separator = if (document.charsSequence.endsWith('\n')) "\n" else "\n\n"
        document.insertString(offset, separator + code)
        manager.commitDocument(document)
        OpenFileDescriptor(project, file.virtualFile, offset + separator.length + code.indexOf("TODO"))
      }
    FileEditorManager.getInstance(project).openTextEditor(destination, true)
  }
}
