package com.jetbrains.cidr.lang.psi

import com.intellij.openapi.util.Key
import com.intellij.psi.PsiElement

interface OCCodeFragment : OCFile {
  companion object {
    @JvmField val CONTEXT = Key.create<PsiElement>("cidr.fragment.context")
  }
}
