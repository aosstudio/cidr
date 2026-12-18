package com.jetbrains.cidr.lang.jni

import com.intellij.codeInsight.completion.*
import com.intellij.codeInsight.hints.InlayInfo
import com.intellij.codeInsight.hints.InlayParameterHintsProvider
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.lang.ASTNode
import com.intellij.lang.folding.FoldingBuilderEx
import com.intellij.lang.folding.FoldingDescriptor
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbService
import com.intellij.psi.*
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.AllClassesSearch
import com.intellij.psi.util.ClassUtil

internal class JniCompletion : CompletionContributor() {
  override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
    if (parameters.completionType != CompletionType.BASIC) return
    val file = parameters.originalFile
    val code = JniSource.of(file)
    val offset = parameters.offset
    fun prefix(token: Token?): String? {
      if (token == null || !token.text.startsWith('"') || offset !in token.start + 1..token.end) return null
      return token.text.take(offset - token.start).drop(1).takeUnless { '"' in it }
    }
    for (call in code.calls) {
      when {
        call.api == "FindClass" -> {
          val typed = prefix(call.args.firstOrNull()) ?: continue
          val suggestions = result.withPrefixMatcher(typed)
          val project = file.project
          val scope = GlobalSearchScope.projectScope(project)
          fun suggest(cls: PsiClass) {
            val binary = ClassUtil.getJVMClassName(cls)?.replace('.', '/') ?: return
            suggestions.addElement(LookupElementBuilder.create(binary).withTypeText("JNI class"))
          }
          AllClassesSearch.search(scope, project).forEach(::suggest)
          if ('/' in typed) {
            val pkg = JavaPsiFacade.getInstance(project).findPackage(typed.substringBeforeLast('/').replace('/', '.'))
            pkg?.getClasses(GlobalSearchScope.allScope(project))?.forEach {
              if (!scope.contains(it.containingFile.virtualFile)) suggest(it)
            }
          }
          return
        }
        call.lookup -> completeMember(file, code, call, call.args.drop(1), result, ::prefix)
        call.api == "RegisterNatives" -> for (row in code.entries(call)) completeMember(file, code, call, row.entry, result, ::prefix)
      }
    }
  }

  private fun completeMember(
    file: PsiFile,
    code: JniSource,
    call: JniCall,
    args: List<Token>,
    result: CompletionResultSet,
    prefix: (Token?) -> String?,
  ) {
    val namePrefix = prefix(args.firstOrNull())
    val descriptorPrefix = prefix(args.getOrNull(1))
    val typed = namePrefix ?: descriptorPrefix ?: return
    val owner = code.className(call)?.let { file.jniClass(it) } ?: return
    val table = call.api == "RegisterNatives"
    val members = owner.members(call.field, table).filter { table || it.static == call.static }
    val matches = result.withPrefixMatcher(typed)
    for (m in members) {
      if (namePrefix != null) matches.addElement(LookupElementBuilder.create(m.name).withTypeText(owner.name))
      else if (m.name == args.first().literal && m.signature != null)
        matches.addElement(LookupElementBuilder.create(m.signature).withTypeText(m.name))
    }
  }
}

internal class JniFolding : FoldingBuilderEx(), DumbAware {
  override fun buildFoldRegions(root: PsiElement, document: Document, quick: Boolean) =
    root.children.filterIsInstance<JniExport>().map { FoldingDescriptor(it.node, it.textRange) }.toTypedArray()

  override fun getPlaceholderText(node: ASTNode): String {
    val name = decodedName(node.text)
    return name.substringBeforeLast('.').substringAfterLast('.') + "." + name.substringAfterLast('.')
  }

  override fun isCollapsedByDefault(node: ASTNode) = true
}

internal class JniHints : InlayParameterHintsProvider {
  override fun getDefaultBlackList() = emptySet<String>()

  override fun isBlackListSupported() = false

  override fun getParameterHints(element: PsiElement): List<InlayInfo> {
    if (element !is JniExport || DumbService.isDumb(element.project)) return emptyList()
    val fn = JniSource.of(element.containingFile).functions.firstOrNull { it.name.start == element.textOffset } ?: return emptyList()
    val parameters = element.declaration()?.method?.parameterList?.parameters ?: return emptyList()
    return fn.params.drop(2).zip(parameters.asList()).mapNotNull { (arg, param) ->
      if (param.type.jniType() in setOf("jobject", "jobjectArray")) InlayInfo(param.type.presentableText, arg.start) else null
    }
  }
}
