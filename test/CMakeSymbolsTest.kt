package org.aosstudio.test

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.testFramework.fixtures.BasePlatformTestCase

class CMakeSymbolsTest : BasePlatformTestCase() {
  private fun PsiFile.definition(fragment: String, name: String) =
    requireNotNull(findReferenceAt(text.indexOf(fragment) + fragment.indexOf(name))?.resolve()) { fragment }

  fun testModuleAndSubdirectory() {
    val module =
      myFixture.addFileToProject("cmake/Helpers.cmake", "function(Configure target)\nendfunction()\nmacro(enable_jni)\nendmacro()")
    val child =
      myFixture.addFileToProject("lib/CMakeLists.txt", "add_library(native-lib SHARED lib.cpp)\nCONFIGURE(native-lib)\nenable_jni()")
    val main =
      myFixture.addFileToProject(
        "CMakeLists.txt",
        "include(cmake/Helpers.cmake)\nadd_subdirectory(lib)\nconfigure(app)\ntarget_link_libraries(app PRIVATE native-lib)",
      )
    val function = child.definition("CONFIGURE", "CONFIGURE")
    assertEquals(module, function.containingFile)
    assertEquals(module.text.indexOf("Configure"), function.textOffset)
    assertEquals(module.text.indexOf("enable_jni"), child.definition("enable_jni", "enable_jni").textOffset)
    assertEquals(setOf(main, child), ReferencesSearch.search(function).findAll().map { it.element.containingFile }.toSet())
    val library = main.definition("native-lib", "native-lib")
    assertEquals(child, library.containingFile)
    assertEquals(child.text.indexOf("native-lib"), library.textOffset)

    val document = requireNotNull(module.viewProvider.document)
    WriteCommandAction.runWriteCommandAction(project) {
      document.insertString(0, "# updated module\n")
      PsiDocumentManager.getInstance(project).commitDocument(document)
    }
    assertEquals(module.text.indexOf("Configure"), main.definition("configure(app)", "configure").textOffset)
  }

  fun testVariableShadowing() {
    val child = myFixture.addFileToProject("src/CMakeLists.txt", "if(NAME)\nset(NAME local)\nmessage(\${NAME})\nendif()")
    val main =
      myFixture.addFileToProject(
        "CMakeLists.txt",
        """
        set(NAME global)
        function(show NAME)
          message("param=${'$'}{NAME}")
        endfunction()
        add_subdirectory(src)
        message("global=${'$'}{NAME}")
        message([=[${'$'}{NAME}]=] "\${'$'}{NAME}") # ${'$'}{NAME}
        """
          .trimIndent(),
      )
    val outer = main.definition("global=\${NAME}", "NAME")
    assertEquals(main.text.indexOf("NAME"), outer.textOffset)
    assertEquals(main.text.indexOf("NAME)"), main.definition("param=\${NAME}", "NAME").textOffset)
    assertEquals(child.text.indexOf("NAME local"), child.definition("\${NAME}", "NAME").textOffset)
    assertEquals(outer, child.definition("if(NAME)", "NAME"))
    assertEquals(2, myFixture.findUsages(outer).size)
  }

  fun testDirectoryLocalImports() {
    val script = "add_library(SDK::core STATIC IMPORTED)\ntarget_link_libraries(app PRIVATE SDK::core)"
    val left = myFixture.addFileToProject("left/CMakeLists.txt", script)
    val right = myFixture.addFileToProject("right/CMakeLists.txt", script)
    myFixture.addFileToProject("CMakeLists.txt", "add_subdirectory(left)\nadd_subdirectory(right)")
    for (file in listOf(left, right)) {
      val target = file.definition("PRIVATE SDK::core", "SDK::core")
      assertEquals(file, target.containingFile)
      assertEquals(1, myFixture.findUsages(target).size)
    }
  }
}
