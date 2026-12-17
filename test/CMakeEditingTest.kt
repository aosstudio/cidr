package org.aosstudio.test

import com.intellij.application.options.CodeStyle
import com.intellij.codeInspection.ex.InspectionToolRegistrar
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.codeStyle.CodeStyleManager
import com.intellij.refactoring.move.moveFilesOrDirectories.MoveFilesOrDirectoriesProcessor
import com.intellij.refactoring.safeDelete.SafeDeleteProcessor
import com.intellij.testFramework.fixtures.BasePlatformTestCase

class CMakeEditingTest : BasePlatformTestCase() {
  fun testFormattingPreservesLiteralContents() {
    val literal = "\" a   \${name}\n  b \" [=[  foo\n    # bar\n]=] a\\ b"
    val file =
      myFixture.configureByText(
        "CMakeLists.txt",
        "if ( ON )\nmessage (  $literal  ) # note\n  else()\nadd_library( app\nmain.cpp\n )\n  endif()\n",
      )
    val settings = CodeStyle.createTestSettings()
    val options = requireNotNull(settings.getCommonSettings(file.language).indentOptions)
    options.INDENT_SIZE = 2
    options.CONTINUATION_INDENT_SIZE = 4
    CodeStyle.runWithLocalSettings(
      project,
      settings,
      Runnable {
        repeat(2) {
          WriteCommandAction.runWriteCommandAction(project) { CodeStyleManager.getInstance(project).reformat(file) }
          myFixture.checkResult("if(ON)\n  message($literal) # note\nelse()\n  add_library(app\n      main.cpp\n  )\nendif()\n")
        }
      },
    )
  }

  fun testRenameAcrossIncludeAndShadowedVariable() {
    val helper = myFixture.addFileToProject("config.cmake", "set(PREFIX old)\nfunction(show PREFIX)\nmessage(\${PREFIX})\nendfunction()")
    val main = myFixture.addFileToProject("CMakeLists.txt", "include(config.cmake)\nmessage(\"\${PREFIX}/\${PREFIX}\")")
    val symbol = requireNotNull(main.findReferenceAt(main.text.indexOf("PREFIX"))?.resolve())
    myFixture.renameElement(symbol, "NEW_PREFIX", false, false)
    assertEquals("include(config.cmake)\nmessage(\"\${NEW_PREFIX}/\${NEW_PREFIX}\")", main.text)
    assertEquals("set(NEW_PREFIX old)\nfunction(show PREFIX)\nmessage(\${PREFIX})\nendfunction()", helper.text)
  }

  fun testMoveSource() {
    val source = myFixture.addFileToProject("src/native.cpp", "")
    val dir = myFixture.addFileToProject("jni code/other.cpp", "").containingDirectory
    val main =
      myFixture.addFileToProject(
        "CMakeLists.txt",
        "list(APPEND SOURCES src/native.cpp)\nadd_library(app SHARED src/native.cpp)\ntarget_sources(app PRIVATE \"\${CMAKE_CURRENT_SOURCE_DIR}/src/native.cpp\")",
      )
    assertEquals(source, main.findReferenceAt(main.text.indexOf("native"))?.resolve())
    MoveFilesOrDirectoriesProcessor(project, arrayOf(source), dir, true, false, false, null, null).run()
    assertEquals(
      "list(APPEND SOURCES \"jni code/native.cpp\")\nadd_library(app SHARED \"jni code/native.cpp\")\ntarget_sources(app PRIVATE \"\${CMAKE_CURRENT_SOURCE_DIR}/jni code/native.cpp\")",
      main.text,
    )
  }

  fun testSafeDeleteUnusedFunction() {
    val broken = myFixture.configureByText("broken.cmake", "function(obsolete)\nmessage(hello)\nset(KEEP ON)")
    assertFalse(SafeDeleteProcessor.validElement(broken.findElementAt(broken.text.indexOf("obsolete"))!!.parent))
    val file = myFixture.configureByText("helper.cmake", "function(obsolete)\nmessage(hello)\nendfunction()\nset(KEEP ON)")
    val declaration = file.findElementAt(file.text.indexOf("obsolete"))!!.parent
    assertTrue(SafeDeleteProcessor.validElement(declaration))
    SafeDeleteProcessor.createInstance(project, null, arrayOf(declaration), false, false).run()
    assertEquals("set(KEEP ON)", file.text.trim())
  }

  fun testBlockFixAndVariableDiagnostics() {
    val inspections =
      InspectionToolRegistrar.getInstance().createTools().filter {
        it.shortName in setOf("CMakeBlockArguments", "CMakeVariable", "CMakeDeprecatedCommand")
      }
    myFixture.enableInspections(*inspections.map { it.tool }.toTypedArray())
    val body = "set(PREFIX path)\nif(ON)\n  message(\"\${prefix}\" [=[\${prefix}]=] \${FROM_GRADLE})\n  subdirs(src)\n"
    myFixture.configureByText("CMakeLists.txt", body + "endif(<caret>OFF)")
    val problems = myFixture.doHighlighting().mapNotNull { it.description }
    assertTrue(problems.toString(), problems.any { "Deprecated CMake command" in it })
    assertEquals(1, problems.count { "case-sensitive" in it })
    myFixture.checkPreviewAndLaunchAction(myFixture.findSingleIntention("Remove mismatched block arguments"))
    myFixture.checkResult(body + "endif()")
  }

  fun testUnclosedCommands() {
    myFixture.configureByText("broken.cmake", "if(ON)\nmessage(\"a ) b\"")
    val messages = myFixture.doHighlighting().map { it.description }
    assertTrue(messages.toString(), messages.containsAll(listOf("Expected ')' to close message()", "Expected endif()")))
  }
}
