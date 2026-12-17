package com.jetbrains.cidr.lang.jni

import com.intellij.psi.*
import com.intellij.psi.util.ClassUtil
import org.jetbrains.kotlin.asJava.toLightMethods
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration

// JNI escapes UTF-16 code units, including each half of a surrogate pair.
private fun escape(text: String) = buildString {
  for (c in text) when (c) {
    in 'a'..'z',
    in 'A'..'Z',
    in '0'..'9' -> append(c)
    '/' -> append('_')
    '_' -> append("_1")
    ';' -> append("_2")
    '[' -> append("_3")
    else -> append("_0").append(c.code.toString(16).padStart(4, '0'))
  }
}

private val escapes = Regex("_0([A-Fa-f0-9]{4})|_[123]|_")

// Decode only to select index candidates. Always compare the complete encoded name.
internal fun methodWord(export: String) =
  escapes
    .replace(export.removePrefix("Java_")) {
      when (it.value) {
        "_" -> "."
        "_1" -> "_"
        "_2" -> ";"
        "_3" -> "["
        else -> it.groupValues[1].toInt(16).toChar().toString()
      }
    }
    .substringBefore("..")
    .substringAfterLast('.')

internal class JniMethod
private constructor(
  val source: PsiNameIdentifierOwner,
  val method: PsiMethod,
  owner: String,
  val static: Boolean,
) {
  private val prefix = "Java_" + escape(owner.replace('.', '/')) + "_"
  val shortName = prefix + escape(method.name)
  val overloaded by lazy {
    method.containingClass!!.findMethodsByName(method.name, false).count { it.hasModifierProperty(PsiModifier.NATIVE) } > 1
  }
  val longName by lazy {
    val types = method.parameterList.parameters.map { ClassUtil.getBinaryPresentation(it.type) }
    if (types.any { it.trimStart('[').isEmpty() }) null else shortName + "__" + escape(types.joinToString(""))
  }

  fun matches(export: String) = if (export == shortName) !overloaded else export == longName

  fun renamed(export: String, name: String) = prefix + escape(name) + export.removePrefix(shortName)

  companion object {
    fun from(declaration: PsiElement): JniMethod? {
      if (declaration !is PsiMethod && declaration !is KtNamedFunction) return null
      if (declaration is PsiMethod && !declaration.hasModifierProperty(PsiModifier.NATIVE)) return null
      val source = declaration.navigationElement
      val method =
        when (source) {
          is PsiMethod -> source
          is KtNamedFunction -> {
            if (!source.hasModifier(KtTokens.EXTERNAL_KEYWORD)) return null
            source.toLightMethods().firstOrNull { it.hasModifierProperty(PsiModifier.NATIVE) }
          }
          else -> null
        } ?: return null
      var owner = method.containingClass ?: return null
      val jvmStatic = source is KtNamedFunction && source.annotationEntries.any { it.shortName?.asString() == "JvmStatic" }
      // A companion's light method may point to the instance bridge, even for a named companion.
      if (jvmStatic && (owner.navigationElement as? KtObjectDeclaration)?.isCompanion() == true)
        owner = owner.containingClass ?: return null
      return JniMethod(
        source as PsiNameIdentifierOwner,
        method,
        ClassUtil.getJVMClassName(owner) ?: return null,
        jvmStatic || method.hasModifierProperty(PsiModifier.STATIC),
      )
    }
  }
}

internal fun PsiElement.nativeDeclaration(): JniMethod? {
  val owner = parent as? PsiNameIdentifierOwner ?: return null
  if (this != owner.nameIdentifier) return null
  return JniMethod.from(owner)
}
