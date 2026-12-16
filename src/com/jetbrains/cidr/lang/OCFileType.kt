package com.jetbrains.cidr.lang

import com.intellij.ide.FileIconProvider
import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.JBColor
import com.intellij.util.IconUtil
import javax.swing.Icon

object OCFileType : LanguageFileType(OCLanguage) {
  override fun getName() = "Android C/C++"

  override fun getDescription() = "Android C/C++ source or header"

  override fun getDefaultExtension() = "cpp"

  override fun getIcon(): Icon = cppSource
}

private fun setiIcon(glyph: String, color: JBColor): Icon = IconLoader.createLazy {
  val icon = IconLoader.getIcon("/icons/seti/$glyph.svg", OCFileType::class.java)
  IconUtil.colorize(icon, color, keepBrightness = false)
}

private val source = JBColor(0x498BA7, 0x519ABA)
private val header = JBColor(0x9068B0, 0xA074C4)
private val objective = JBColor(0xB7B73B, 0xCBCB41)
private val cSource = setiIcon("c", source)
private val cppSource = setiIcon("cpp", source)
private val cHeader = setiIcon("c", header)
private val cppHeader = setiIcon("cpp", header)
private val objectiveC = setiIcon("c", objective)
private val objectiveCpp = setiIcon("cpp", objective)

internal class OCFileIconProvider : FileIconProvider {
  override fun getIcon(file: VirtualFile, flags: Int, project: Project?): Icon? {
    if (file.isDirectory || file.fileType !== OCFileType) return null
    return when (file.extension?.lowercase()) {
      "c" -> cSource
      "h" -> cHeader
      "m" -> objectiveC
      "mm" -> objectiveCpp
      else -> if (OCFileTypeHelpers.isHeaderFile(file.name)) cppHeader else cppSource
    }
  }
}
