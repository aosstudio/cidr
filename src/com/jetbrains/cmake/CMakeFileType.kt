package com.jetbrains.cmake

import com.intellij.lang.Commenter
import com.intellij.lang.Language
import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.openapi.util.IconLoader

object CMakeLanguage : Language("CMake")

object CMakeCacheLanguage : Language("CMakeCache")

object CMakeListsFileType : LanguageFileType(CMakeLanguage) {
  override fun getName() = "CMakeLists.txt"

  override fun getDescription() = "CMake script"

  override fun getDefaultExtension() = "cmake"

  override fun getIcon() = IconLoader.getIcon("/icons/cmake.svg", javaClass)
}

object CMakeCacheFileType : LanguageFileType(CMakeCacheLanguage) {
  override fun getName() = "CMakeCache.txt"

  override fun getDescription() = "CMake cache"

  override fun getDefaultExtension() = "txt"

  override fun getIcon() = IconLoader.getIcon("/icons/cmakeCache.svg", javaClass)
}

internal open class CMakeCacheCommenter : Commenter {
  override fun getLineCommentPrefix() = "#"

  override fun getBlockCommentPrefix(): String? = null

  override fun getBlockCommentSuffix(): String? = null

  override fun getCommentedBlockCommentPrefix(): String? = null

  override fun getCommentedBlockCommentSuffix(): String? = null
}

internal class CMakeCommenter : CMakeCacheCommenter() {
  override fun getBlockCommentPrefix() = "#[["

  override fun getBlockCommentSuffix() = "]]"
}
