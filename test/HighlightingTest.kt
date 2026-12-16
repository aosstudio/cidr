package org.aosstudio.test

import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.TestApplicationManager
import junit.framework.TestCase

class HighlightingTest : TestCase() {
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
