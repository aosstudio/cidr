package com.jetbrains.cidr.lang.jni

import com.intellij.codeInsight.daemon.RelatedItemLineMarkerInfo
import com.intellij.codeInsight.daemon.RelatedItemLineMarkerProvider
import com.intellij.codeInsight.navigation.NavigationGutterIconBuilder
import com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler
import com.intellij.extapi.psi.ASTWrapperPsiElement
import com.intellij.icons.AllIcons
import com.intellij.lang.ASTNode
import com.intellij.openapi.application.QueryExecutorBase
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.*
import com.intellij.psi.search.*
import com.intellij.psi.search.searches.MethodReferencesSearch
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.rename.RenamePsiElementProcessor
import com.intellij.util.IncorrectOperationException
import com.intellij.util.Processor
import com.jetbrains.cidr.lang.OCFileType
import java.util.Collections
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtNamedFunction

internal fun PsiElement.filesWith(word: String, scope: GlobalSearchScope): List<PsiFile> {
  if (word.isEmpty() || DumbService.isDumb(project)) return emptyList()
  val files = Collections.synchronizedList(mutableListOf<PsiFile>())
  PsiSearchHelper.getInstance(project).processAllFilesWithWord(word, scope, { files.add(it) }, true)
  return files
}

internal fun nativeScope(project: Project) =
  GlobalSearchScope.getScopeRestrictedByFileTypes(GlobalSearchScope.projectScope(project), OCFileType)

internal fun JniMethod.exports(includeAmbiguous: Boolean = false): List<JniExport> {
  val scope = nativeScope(source.project)
  fun find(name: String) =
    source.filesWith(name, scope).flatMap { file ->
      file.children.filterIsInstance<JniExport>().filter { it.textMatches(name) }
    }
  val short = if (overloaded && !includeAmbiguous) emptyList() else find(shortName)
  return short.ifEmpty { longName?.let(::find).orEmpty() }
}

internal class JniExport(node: ASTNode) : ASTWrapperPsiElement(node), PsiNamedElement {
  override fun getName() = text

  override fun setName(name: String): PsiElement {
    val file = PsiFileFactory.getInstance(project).createFileFromText("rename.cpp", OCFileType, "$name(JNIEnv *env, jobject self) {}")
    return replace(file.firstChild)
  }

  fun declaration(): JniMethod? {
    if (DumbService.isDumb(project)) return null
    val word = methodWord(text)
    val types = FileTypeManager.getInstance()
    val scope =
      GlobalSearchScope.getScopeRestrictedByFileTypes(
        GlobalSearchScope.projectScope(project),
        types.getFileTypeByExtension("java"),
        types.getFileTypeByExtension("kt"),
      )
    val matches =
      filesWith(word, scope).flatMap { file ->
        val declarations =
          when (file.language.id) {
            "JAVA" -> PsiTreeUtil.findChildrenOfType(file, PsiMethod::class.java)
            "kotlin" -> PsiTreeUtil.findChildrenOfType(file, KtNamedFunction::class.java)
            else -> emptyList()
          }
        declarations.filter { it.name == word }.mapNotNull { JniMethod.from(it) }.filter { it.matches(text) }
      }
    if (matches.isNotEmpty()) return matches.singleOrNull()
    // A Kotlin source rename can leave the JVM name pinned by @JvmName.
    val owner = containingFile.jniClass(decodedName(text).substringBeforeLast('.')) ?: return null
    return owner.findMethodsByName(word, false).mapNotNull { JniMethod.from(it) }.singleOrNull { it.fixedName && it.matches(text) }
  }

  override fun getReference() = referenceTo(null)

  fun referenceTo(target: JniMethod?): PsiReference =
    object : PsiReferenceBase<JniExport>(this, TextRange.from(0, textLength)) {
      override fun resolve() = (target ?: declaration())?.source

      override fun handleElementRename(newElementName: String): PsiElement {
        val method = target ?: declaration() ?: throw IncorrectOperationException("Cannot resolve JNI declaration")
        if (method.fixedName) return this@JniExport
        val name = method.renamed(text, newElementName)
        return setName(name)
      }
    }
}

private fun PsiElement.destinations(): List<PsiElement> {
  val export = parent as? JniExport
  if (export != null) return listOfNotNull(export.declaration()?.source)
  return nativeDeclaration()?.exports().orEmpty()
}

internal class JniNavigation : GotoDeclarationHandler {
  override fun getGotoDeclarationTargets(sourceElement: PsiElement?, offset: Int, editor: Editor): Array<PsiElement>? =
    sourceElement?.destinations()?.takeIf { it.isNotEmpty() }?.toTypedArray()
}

internal class JniMarkers : RelatedItemLineMarkerProvider() {
  override fun collectNavigationMarkers(element: PsiElement, result: MutableCollection<in RelatedItemLineMarkerInfo<*>>) {
    if (element.firstChild != null) return
    val targets = element.destinations()
    if (targets.isEmpty()) return
    val native = element.parent is JniExport
    val icon = if (native) AllIcons.Gutter.ImplementingMethod else AllIcons.Gutter.ImplementedMethod
    result.add(
      NavigationGutterIconBuilder.create(icon)
        .setTargets(targets)
        .setTooltipText(if (native) "Go to JNI declaration" else "Go to JNI implementation")
        .createLineMarkerInfo(element),
    )
  }
}

private fun usages(element: PsiElement, scope: SearchScope, consumer: Processor<in PsiReference>) {
  val method = JniMethod.from(element) ?: return
  for (export in method.exports()) {
    if (PsiSearchScopeUtil.isInScope(scope, export) && !consumer.process(export.referenceTo(method))) return
  }
}

internal class JniUsages : QueryExecutorBase<PsiReference, ReferencesSearch.SearchParameters>(true) {
  override fun processQuery(params: ReferencesSearch.SearchParameters, consumer: Processor<in PsiReference>) =
    usages(params.elementToSearch, params.scopeDeterminedByUser, consumer)
}

internal class JniMethodUsages : QueryExecutorBase<PsiReference, MethodReferencesSearch.SearchParameters>(true) {
  override fun processQuery(params: MethodReferencesSearch.SearchParameters, consumer: Processor<in PsiReference>) =
    usages(params.method, params.scopeDeterminedByUser, consumer)
}

// The JVM links native methods to exports even when source visibility is private.
internal class JniUseScope : UseScopeEnlarger() {
  override fun getAdditionalUseScope(element: PsiElement): SearchScope? {
    when (element) {
      is PsiMethod -> if (!element.hasModifierProperty(PsiModifier.NATIVE)) return null
      is KtNamedFunction -> if (!element.hasModifier(KtTokens.EXTERNAL_KEYWORD)) return null
      else -> return null
    }
    return nativeScope(element.project)
  }
}

// Kotlin limits references of private declarations to the Kotlin file, even for JNI.
internal class JniKotlinRename : RenamePsiElementProcessor() {
  override fun canProcessElement(element: PsiElement) = element is KtNamedFunction && element.hasModifier(KtTokens.EXTERNAL_KEYWORD)

  override fun prepareRenaming(element: PsiElement, newName: String, allRenames: MutableMap<PsiElement, String>, scope: SearchScope) {
    val method = JniMethod.from(element) ?: return
    if (method.fixedName) return
    for (export in method.exports()) {
      if (!PsiSearchScopeUtil.isInScope(scope, export)) allRenames[export] = method.renamed(export.text, newName)
    }
  }
}
