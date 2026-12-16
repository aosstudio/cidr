package com.jetbrains.cidr.lang.preprocessor

import com.intellij.psi.*
import com.jetbrains.cidr.lang.psi.OCDirective

object OCHeaderGuardDetector {
  private val directive = Regex("""#\s*(\w+)\b(?:\s+([a-zA-Z_]\w*))?.*""")

  @JvmStatic
  fun findHeaderGuard(file: PsiFile, maybeWithoutLastEndif: Boolean): OCHeaderGuardInfo? {
    var opening: OCDirective? = null
    var macro: String? = null
    var defined = false
    var depth = 0
    for (node in generateSequence(file.firstChild) { it.nextSibling }) {
      if (node is PsiWhiteSpace || node is PsiComment) continue
      if (opening != null && depth == 0) return null
      if (node !is OCDirective) {
        if (!defined) return null
        continue
      }
      val match = directive.matchEntire(node.text) ?: return null
      val kind = match.groupValues[1]
      when {
        opening == null -> {
          if (kind != "ifndef") return null
          macro = match.groups[2]?.value ?: return null
          opening = node
          depth++
        }
        !defined -> {
          if (kind != "define" || macro != match.groups[2]?.value) return null
          defined = true
        }
        kind == "endif" -> depth--
        kind == "if" || kind == "ifdef" || kind == "ifndef" -> depth++
        depth == 1 && (kind == "else" || kind == "elif") -> return null
      }
    }
    if (opening == null || !defined || !(depth == 0 || maybeWithoutLastEndif && depth == 1)) return null
    return OCHeaderGuardInfo(opening)
  }
}
