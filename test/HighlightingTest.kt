package org.aosstudio.test

import com.intellij.codeInsight.highlighting.BraceMatchingUtil
import com.intellij.lang.folding.LanguageFolding
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiManager
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.TestApplicationManager
import com.intellij.util.IconUtil
import java.nio.file.Files
import junit.framework.TestCase

class HighlightingTest : TestCase() {
  fun testCMakeNavigationBeforeSync() {
    TestApplicationManager.getInstance()
    val root = Files.createTempDirectory("cmake")
    fun write(path: String, content: String = "") {
      val file = root.resolve(path)
      Files.createDirectories(file.parent)
      Files.writeString(file, content)
    }
    val script =
      """
      set(CMAKE_MODULE_PATH "${'$'}{CMAKE_CURRENT_SOURCE_DIR}/modules")
      include(Helper OPTIONAL)
      include(modules/config.cmake)
      list(PREPEND CMAKE_MODULE_PATH overrides)
      include(Helper)
      add_subdirectory("sub dir" output)
      unset(CMAKE_MODULE_PATH)
      # include(ignored)
      message("include(fake)")
      """
        .trimIndent()
    val included =
      """
      include("${'$'}{CMAKE_CURRENT_LIST_DIR}/Helper.cmake")
      INCLUDE("${'$'}{CMAKE_CURRENT_SOURCE_DIR}/Helper.cmake")
      include([=[other file.cmake]=])
      include(Helper)
      """
        .trimIndent()
    write("CMakeLists.txt", script)
    write("modules/config.cmake", included)
    write("sub dir/CMakeLists.txt", "include(Helper)")
    for (file in listOf("modules/Helper.cmake", "overrides/Helper.cmake", "Helper.cmake", "other file.cmake")) write(file)

    val directory = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root))
    val manager = PsiManager.getInstance(ProjectManager.getInstance().defaultProject)
    ReadAction.runBlocking<RuntimeException> {
      fun file(path: String) = requireNotNull(manager.findFile(requireNotNull(directory.findFileByRelativePath(path))))
      val main = file("CMakeLists.txt")
      val config = file("modules/config.cmake")
      assertEquals(file("modules/Helper.cmake"), main.findReferenceAt(script.indexOf("Helper"))?.resolve())
      assertEquals(file("overrides/Helper.cmake"), main.findReferenceAt(script.lastIndexOf("Helper"))?.resolve())
      val child = file("sub dir/CMakeLists.txt")
      assertEquals(child, main.findReferenceAt(script.indexOf("sub dir"))?.resolve())
      assertEquals(file("overrides/Helper.cmake"), child.findReferenceAt(child.text.indexOf("Helper"))?.resolve())
      for (word in listOf("OPTIONAL", "output", "ignored", "fake")) assertNull(word, main.findReferenceAt(script.indexOf(word)))
      assertEquals(file("modules/Helper.cmake"), config.findReferenceAt(included.indexOf("Helper"))?.resolve())
      assertEquals(file("Helper.cmake"), config.findReferenceAt(included.lastIndexOf("Helper.cmake"))?.resolve())
      assertEquals(file("modules/Helper.cmake"), config.findReferenceAt(included.lastIndexOf("Helper"))?.resolve())
      assertEquals(file("other file.cmake"), config.findReferenceAt(included.indexOf("other"))?.resolve())
    }
  }

  fun testCMakeEditingBeforeSync() {
    TestApplicationManager.getInstance()
    val scheme = EditorColorsManager.getInstance().globalScheme
    fun highlight(file: LightVirtualFile) =
      EditorHighlighterFactory.getInstance().createEditorHighlighter(file, scheme, null).apply { setText(file.content) }

    val script = "# comment\nif((READY) AND \"literal )\" AND [=[)]=])\ninclude(\"\${CMAKE_CURRENT_LIST_DIR}/dep.cmake\")\nendif()\n"
    for (name in listOf("CMakeLists.txt", "FindExample.cmake")) {
      val file = LightVirtualFile(name, script)
      assertEquals(name, "CMakeLists.txt", file.fileType.name)
      val editor = highlight(file)
      val identifier = editor.createIterator(script.indexOf("READY")).textAttributes
      for (token in listOf("comment", "if", "literal")) {
        assertFalse("$name: no highlighting for $token", identifier == editor.createIterator(script.indexOf(token)).textAttributes)
      }
      val it = editor.createIterator(script.indexOf('('))
      assertTrue(BraceMatchingUtil.matchBrace(script, file.fileType, it, true))
      assertEquals(script.indexOf(")\n"), it.start)
      val variable = editor.createIterator(script.indexOf('}'))
      assertTrue(BraceMatchingUtil.matchBrace(script, file.fileType, variable, false))
      assertEquals(script.indexOf('{'), variable.start)
    }
    val cache = LightVirtualFile("CMakeCache.txt", "// docs\nUSE_JNI:BOOL=ON\n")
    assertEquals("CMakeCache.txt", cache.fileType.name)
    val editor = highlight(cache)
    assertFalse(editor.createIterator(0).textAttributes == editor.createIterator(cache.content.indexOf("BOOL")).textAttributes)
    assertEquals("PLAIN_TEXT", LightVirtualFile("notes.txt", "").fileType.name)
  }

  fun testNestedCMakeFolds() {
    TestApplicationManager.getInstance()
    val project = ProjectManager.getInstance().defaultProject
    val inner = "\nmessage([=[\nendif()\n]=])\n#[[\nendfunction()\n]]\n"
    val outer = "\nIF (ON)${inner}endif()\n"
    val script = "function(run)${outer}endfunction()\n"
    ReadAction.runBlocking<RuntimeException> {
      val type = LightVirtualFile("test.cmake", script).fileType
      val file = PsiFileFactory.getInstance(project).createFileFromText("test.cmake", type, script)
      val folding = requireNotNull(LanguageFolding.INSTANCE.forLanguage(file.language))
      val ranges = folding.buildFoldRegions(file.node, file.viewProvider.document!!).map { it.range.substring(script) }
      assertTrue(ranges.toString(), ranges.containsAll(listOf(inner, outer)))
    }
  }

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
