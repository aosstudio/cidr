package com.jetbrains.cidr.lang.jni

import com.intellij.codeInspection.*
import com.intellij.openapi.project.Project
import com.intellij.psi.*
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtNamedFunction

private class Replace(val old: String, val replacement: String) : LocalQuickFix {
  override fun getFamilyName() = "Replace with $replacement"

  override fun applyFix(project: Project, descriptor: ProblemDescriptor) {
    val element = descriptor.psiElement ?: return
    val doc = element.containingFile.viewProvider.document ?: return
    val range = descriptor.textRangeInElement?.shiftRight(element.textRange.startOffset) ?: element.textRange
    if (range.endOffset <= doc.textLength && doc.getText(range) == old) doc.replaceString(range.startOffset, range.endOffset, replacement)
  }
}

internal open class JavaJniInspection : LocalInspectionTool() {
  override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean) =
    object : PsiElementVisitor() {
      override fun visitElement(element: PsiElement) {
        val native = JniMethod.from(element) ?: return
        val name = native.source.nameIdentifier ?: return
        if (native.unstableName) {
          val fn = element as? KtNamedFunction ?: return
          val modifier = fn.modifierList?.getModifier(KtTokens.INTERNAL_KEYWORD) ?: return
          holder.registerProblem(
            modifier,
            "Kotlin can mangle an internal external function's JVM name with the module name",
            Replace("internal", "@JvmName(\"${fn.name}\") internal"),
          )
        } else if (native.isMissing()) {
          holder.registerProblem(name, "No JNI implementation found in this project for '${native.method.name}'")
        }
      }
    }
}

internal class KotlinJniInspection : JavaJniInspection()

internal class JniInspection : LocalInspectionTool() {
  override fun runForWholeFile() = true

  override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean) =
    object : PsiElementVisitor() {
      override fun visitFile(file: PsiFile) {
        Checker(file, holder).check()
      }
    }
}

private class Checker(val file: PsiFile, val holder: ProblemsHolder) {
  val code = JniSource.of(file)

  private fun warn(token: Token, message: String, fix: String? = null) {
    if (fix == null) holder.registerProblem(file, token.range, message)
    else holder.registerProblem(file, token.range, message, Replace(token.text, fix))
  }

  fun check() {
    val exports = if (code.functions.isEmpty()) emptyMap() else file.children.filterIsInstance<JniExport>().associateBy { it.textOffset }
    for (fn in code.functions) {
      val name = fn.name.text
      when {
        name == "JNI_OnLoad" || name == "JNI_OnUnload" ->
          signature(fn, if (name == "JNI_OnLoad") "jint" else "void", listOf("JavaVM*", "void*"))
        name.startsWith("Java_") -> {
          if (!fn.linkage && file.virtualFile?.extension in setOf("cpp", "cc", "cxx", "c++", "mm"))
            warn(fn.first, "JNI export needs C linkage", "extern \"C\" ${fn.first.text}")
          val method = exports[fn.name.start]?.declaration() ?: continue
          checkMethod(fn, method.method, method.static)
        }
      }
    }
    for (call in code.calls) when {
      call.api == "FindClass" -> findClass(call)
      call.lookup -> member(call, call.args.drop(1), false)
      call.api == "RegisterNatives" -> {
        val entries = code.entries(call)
        val count = call.args.getOrNull(2)
        if (entries.isNotEmpty() && count != null && (count.text.toIntOrNull() ?: 0) > entries.size)
          warn(count, "RegisterNatives count exceeds the table size", entries.size.toString())
        for (row in entries) member(call, row.entry, true)
      }
      else -> use(call)
    }
  }

  private fun checkMethod(fn: JniFunction, method: PsiMethod, static: Boolean) {
    val ret = method.returnType?.jniType() ?: return
    val params = listOf("JNIEnv*", if (static) "jclass" else "jobject") + method.parameterList.parameters.map { it.type.jniType() }
    signature(fn, ret, params)
  }

  private fun signature(fn: JniFunction, ret: String, params: List<String>) {
    if (fn.result.text != ret && fn.result.text != "auto") warn(fn.result, "JNI return type should be $ret", ret)
    if (fn.params.size != params.size) warn(fn.name, "Expected ${params.size} JNI parameters, found ${fn.params.size}")
    for ((arg, expected) in fn.params.zip(params)) {
      val match = Regex("""^(?:const\s+)?(\w+(?:\s*\*)?)""").find(arg.text)?.groups?.get(1) ?: continue
      if (match.value.replace(Regex("\\s"), "") != expected)
        warn(Token(match.value, arg.start + match.range.first), "Expected JNI parameter type $expected", expected.replace("*", " *"))
    }
  }

  private fun findClass(call: JniCall) {
    val arg = call.args.firstOrNull() ?: return
    val name = arg.literal ?: return
    if ('.' in name) {
      warn(arg, "FindClass uses '/' between package names", "\"${name.replace('.','/')}\"")
      return
    }
    if (name.startsWith("[")) {
      if (Signature.parse(name, true) == null) warn(arg, "Invalid array class descriptor")
      return
    }
    if (name.startsWith("L") && name.endsWith(";")) {
      warn(arg, "FindClass expects a binary class name", "\"${name.drop(1).dropLast(1)}\"")
      return
    }
    if (file.jniClass(name) == null) warn(arg, "Cannot resolve JNI class '$name'")
  }

  private fun member(call: JniCall, args: List<Token>, registered: Boolean) {
    val id = args.firstOrNull() ?: return
    val name = id.literal ?: return
    val descriptor = args.getOrNull(1) ?: return
    val value = descriptor.literal ?: return
    val owner = code.className(call)?.let { file.jniClass(it) }
    val named = owner?.members(call.field, registered)?.filter { it.name == name }
    val candidates = named?.filter { registered || it.static == call.static }
    val choices = candidates?.mapNotNull { it.signature }?.distinct()
    val suggestion = choices?.singleOrNull()?.let { "\"$it\"" }
    if (Signature.parse(value, call.field) == null) {
      warn(descriptor, "Invalid JNI descriptor '$value'", suggestion)
      return
    }
    if (name == "<init>" && (call.static || !value.endsWith(")V"))) {
      warn(id, "JNI constructors must be instance methods returning void")
      return
    }
    if (named == null || candidates == null) return
    if (named.isEmpty()) {
      warn(id, "Cannot resolve ${if(registered)"native " else ""}member '$name' in ${owner.name}")
      return
    }
    if (candidates.isEmpty()) {
      val expected = if (call.static) call.api.replace("Static", "") else call.api.replaceFirst("Get", "GetStatic")
      warn(call.name, "Use $expected for '$name'", expected)
      return
    }
    if (candidates.none { it.signature == value } && candidates.all { it.signature != null }) {
      warn(descriptor, "JNI descriptor does not match '$name'", suggestion)
      return
    }
    if (!registered) return
    val target = args.getOrNull(2) ?: return
    val symbol = Regex("""\w+""").findAll(target.text).lastOrNull()?.value ?: return
    val fn = code.functions.singleOrNull { it.name.text == symbol } ?: return
    val method = candidates.firstOrNull { it.signature == value } ?: return
    checkMethod(fn, method.method ?: return, method.static)
  }

  private fun use(call: JniCall) {
    val api = call.api
    val nonvirtual = api.startsWith("CallNonvirtual")
    val pos = if (nonvirtual) 2 else 1
    val id = call.args.getOrNull(pos) ?: return
    val lookup = code.binding(id, call)?.takeIf { it.lookup } ?: return
    val field = api.endsWith("Field")
    if (lookup.field != field) {
      warn(id, if (field) "Expected a field ID" else "Expected a method ID")
      return
    }
    val name = lookup.args.getOrNull(1)?.literal
    val constructor = api.startsWith("NewObject")
    if (name != null && constructor != (name == "<init>")) {
      warn(id, if (constructor) "NewObject requires a constructor ID" else "Use NewObject with a constructor ID")
      return
    }
    val signature = lookup.args.getOrNull(2)?.literal?.let { Signature.parse(it, field) } ?: return
    val suffix = api.last().takeIf { it == 'A' || it == 'V' }?.toString().orEmpty()
    val kind = if (lookup.static) "Static" else if (nonvirtual) "Nonvirtual" else ""
    val type = signature.result.apiType()
    val expected =
      when {
        field -> api.take(3) + kind + type + "Field"
        constructor -> "NewObject$suffix"
        else -> "Call$kind${type}Method$suffix"
      }
    if (api != expected) warn(call.name, "Expected $expected for this JNI ID", expected.takeIf { call.static == lookup.static })
    val count =
      when {
        field -> if (api.startsWith("Set")) 1 else 0
        suffix.isNotEmpty() -> 1
        else -> signature.parameters.size
      }
    if (call.args.size != pos + 1 + count) warn(id, "Expected $count value arguments after this JNI ID")
    val cls = code.binding(call.args.getOrNull(if (nonvirtual) 1 else 0), call)
    val owner = code.className(lookup)
    if (
      (constructor || nonvirtual) &&
        cls?.api == "FindClass" &&
        owner != null &&
        cls.args.firstOrNull()?.literal?.let { it != owner } == true
    )
      warn(id, "JNI ID was looked up on a different class")
  }
}
