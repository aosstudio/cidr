package org.aosstudio.test

import com.intellij.testFramework.fixtures.BasePlatformTestCase

class CppEditorTest : BasePlatformTestCase() {

  fun testDoxygenForDeclarationAndContinuation() {
    myFixture.configureByText("point.h", "  /**<caret>\n  int move(const Point &origin, int distance = 0);")
    myFixture.type('\n')
    myFixture.checkResult(
      "  /**\n   * <caret>\n   * @param origin\n   * @param distance\n   * @return\n   */\n  int move(const Point &origin, int distance = 0);",
    )
    myFixture.type("Move.\nMore.")
    assertTrue(myFixture.editor.document.text.contains("   * Move.\n   * More."))
    myFixture.configureByText("point.c", "/*!<caret> */\nvoid reset(void);")
    myFixture.type('\n')
    myFixture.checkResult("/*!\n * <caret>\n */\nvoid reset(void);")
  }

  fun testDoxygenDoesNotCloseExistingBlocksOrInterpretRawStrings() {
    myFixture.configureByText("point.cpp", "/**<caret>\n * Notes\n */")
    myFixture.type('\n')
    myFixture.checkResult("/**\n * <caret>\n * Notes\n */")
    myFixture.configureByText("point.cpp", "const char *example = R\"(\n/**<caret>\n)\";")
    myFixture.type('\n')
    myFixture.checkResult("const char *example = R\"(\n/**\n<caret>\n)\";")
  }

  fun testDoxygenCompletionIsLimitedToDocumentation() {
    myFixture.configureByText("point.h", "/// @re<caret>")
    myFixture.completeBasic()
    assertContainsElements(myFixture.lookupElementStrings.orEmpty(), "return", "retval", "ref")
    com.intellij.codeInsight.lookup.LookupManager.getInstance(project).hideActiveLookup()
    myFixture.configureByText("point.cpp", "// @re<caret>")
    myFixture.completeBasic()
    assertFalse("retval" in myFixture.lookupElementStrings.orEmpty())
    myFixture.checkResult("// @re<caret>")
  }
}
