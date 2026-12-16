package org.aosstudio.test

import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.openapi.util.IconLoader
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.TestApplicationManager
import com.intellij.util.IconUtil
import junit.framework.TestCase

class HighlightingTest : TestCase() {
  fun testSourceAndHeaderIcons() {
    TestApplicationManager.getInstance()
    IconLoader.activate()
    try {
      fun pixels(extension: String): List<Int> {
        val file = LightVirtualFile("sample.$extension", "")
        val image = IconUtil.toBufferedImage(IconUtil.computeFileIcon(file, 0, null))
        val pixels = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
        assertTrue(file.name, pixels.any { it ushr 24 != 0 })
        return pixels.asList()
      }
      assertEquals(4, listOf("c", "cpp", "h", "hpp").map(::pixels).distinct().size)
      assertEquals(pixels("cpp"), pixels("cc"))
      assertEquals(pixels("hpp"), pixels("hh"))
    } finally {
      IconLoader.deactivate()
    }
  }

  fun testHighlightingWithoutClangd() {
    TestApplicationManager.getInstance()
    val scheme = EditorColorsManager.getInstance().globalScheme
    val source = "// comment\nconst char *message = \"hello\";\n"
    for (name in listOf("sample.cpp", "sample.c", "sample.h")) {
      val file = LightVirtualFile(name, source)
      assertEquals(name, "Android C/C++", file.fileType.name)
      val highlighter = EditorHighlighterFactory.getInstance().createEditorHighlighter(file, scheme, null)
      highlighter.setText(source)
      fun attributes(token: String) = highlighter.createIterator(source.indexOf(token)).textAttributes
      val identifier = attributes("message")
      for (token in listOf("comment", "const", "hello")) {
        assertFalse("$name: no highlighting for $token", identifier == attributes(token))
      }
    }
  }
}
