package com.jetbrains.cidr.lang

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFileSystemItem
import com.intellij.util.Processor

interface OCIncludeHelper {
  fun showInCompletion(item: PsiFileSystemItem): OCIncludeHelpers.ShowInCompletion

  fun processContainingFramework(project: Project, file: VirtualFile, processor: Processor<PsiFileSystemItem>): Boolean
}
