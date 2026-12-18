package com.jetbrains.cidr.lang.jni

import com.intellij.psi.*
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.ClassUtil
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtNamedFunction

// A partially resolved light method must not turn into a shorter, valid-looking descriptor.
internal fun PsiType.descriptor(): String? {
  val type = ClassUtil.getBinaryPresentation(this)
  if (type.trimStart('[').isNotEmpty()) return type
  if (this is PsiArrayType) return componentType.descriptor()?.let { "[$it" }
  return when (canonicalText) {
    "java.lang.String",
    "java.lang.Object",
    "java.lang.Throwable" -> "L${canonicalText.replace('.','/')};"
    else -> null
  }
}

internal fun PsiMethod.descriptor(): String? {
  val args = parameterList.parameters.map { it.type.descriptor() ?: return null }
  val result = if (isConstructor) "V" else returnType?.descriptor() ?: return null
  return args.joinToString("", "(", ")$result")
}

internal val JniMethod.unstableName: Boolean
  get() {
    val fn = source as? KtNamedFunction ?: return false
    return !fn.isTopLevel &&
      fn.hasModifier(KtTokens.INTERNAL_KEYWORD) &&
      !fixedName &&
      fn.annotationEntries.none { it.shortName?.asString() == "PublishedApi" }
  }

internal fun JniMethod.isMissing(): Boolean {
  if (unstableName || exports(includeAmbiguous = true).isNotEmpty()) return false
  val descriptor by lazy { method.descriptor() }
  return source.filesWith("RegisterNatives", nativeScope(source.project)).none { file ->
    val code = JniSource.of(file)
    code.calls.any { call ->
      call.api == "RegisterNatives" &&
        code.className(call) == owner.replace('.', '/') &&
        code.entries(call).any {
          it.entry.firstOrNull()?.literal == method.name && (!overloaded || it.entry.getOrNull(1)?.literal == descriptor)
        }
    }
  }
}

internal fun PsiFile.jniClass(name: String): PsiClass? =
  ClassUtil.findPsiClassByJVMName(manager, name.replace('/', '.'))
    ?: JavaPsiFacade.getInstance(project).findClass(name.replace('/', '.').replace('$', '.'), GlobalSearchScope.allScope(project))

internal data class Member(val name: String, val signature: String?, val static: Boolean, val method: PsiMethod? = null)

internal fun PsiClass.members(field: Boolean, registered: Boolean = false): List<Member> {
  if (field) return allFields.map { Member(it.name, it.type.descriptor(), it.hasModifierProperty(PsiModifier.STATIC)) }
  val result = mutableListOf<Member>()
  if (!registered && !isInterface && constructors.isEmpty() && containingClass == null && !isEnum)
    result.add(Member("<init>", "()V", false))
  for (method in constructors + allMethods) {
    if (registered && !method.hasModifierProperty(PsiModifier.NATIVE)) continue
    result.add(
      Member(
        if (method.isConstructor) "<init>" else method.name,
        method.descriptor(),
        method.hasModifierProperty(PsiModifier.STATIC),
        method,
      ),
    )
  }
  return result
}

private val type = Regex("""\[*(?:[ZBCSIJFD]|L[^;(.\[)\s]+;)""")

private fun String.types(): List<String>? {
  val parts = type.findAll(this).map { it.value }.toList()
  return parts.takeIf { it.joinToString("") == this }
}

internal data class Signature(val parameters: List<String>, val result: String) {
  companion object {
    fun parse(text: String, field: Boolean): Signature? {
      if (field) return if (type.matches(text)) Signature(emptyList(), text) else null
      if (!text.startsWith('(') || ')' !in text) return null
      val ret = text.substringAfter(')')
      if (ret != "V" && !type.matches(ret)) return null
      return Signature(text.substringBefore(')').drop(1).types() ?: return null, ret)
    }
  }
}

internal fun String.apiType() =
  when (this) {
    "Z" -> "Boolean"
    "B" -> "Byte"
    "C" -> "Char"
    "S" -> "Short"
    "I" -> "Int"
    "J" -> "Long"
    "F" -> "Float"
    "D" -> "Double"
    "V" -> "Void"
    else -> "Object"
  }
