package com.jetbrains.cidr.lang.psi

import com.intellij.extapi.psi.PsiFileBase
import com.intellij.openapi.fileTypes.FileType
import com.intellij.psi.FileViewProvider
import com.intellij.psi.PsiElement
import com.jetbrains.cidr.lang.OCFileType
import com.jetbrains.cidr.lang.OCLanguage

internal open class OCFileImpl(provider: FileViewProvider) : PsiFileBase(provider, OCLanguage), OCFile {
  override fun getFileType(): FileType = OCFileType

  class Fragment(provider: FileViewProvider) : OCFileImpl(provider), OCCodeFragment {
    override fun getContext(): PsiElement? = viewProvider.virtualFile.getUserData(OCCodeFragment.CONTEXT)
  }
}
