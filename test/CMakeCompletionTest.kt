package org.aosstudio.test

import com.intellij.testFramework.fixtures.BasePlatformTestCase

class CMakeCompletionTest : BasePlatformTestCase() {
  private fun variants(text: String, vararg expected: String): List<String> {
    myFixture.configureByText("CMakeLists.txt", text)
    val items = myFixture.completeBasic()?.map { it.lookupString }.orEmpty()
    for (name in expected) assertTrue("Missing $name in $text", name in items)
    return items
  }

  fun testCommandAndArguments() {
    variants("target_link_<caret>", "target_link_libraries", "target_link_options")
    variants("include(Helper <caret>)", "OPTIONAL", "RESULT_VARIABLE", "NO_POLICY_SCOPE")
    val libraries =
      variants(
        "add_library(plugin SHARED x.cpp)\nadd_library(runtime STATIC lib.cpp)\ntarget_link_libraries(plugin <caret>)",
        "PRIVATE",
        "PUBLIC",
        "INTERFACE",
        "runtime",
      )
    assertFalse("A target cannot link to itself", "plugin" in libraries)
  }

  fun testModulesInUnfinishedInclude() {
    myFixture.addFileToProject("modules/FindLocal.cmake", "set(FOUND ON)")
    variants("set(CMAKE_MODULE_PATH modules)\ninclude(Find<caret>", "FindLocal", "FindThreads")
    variants("set(CMAKE_MODULE_PATH modules)\nfind_package(<caret>)", "Local", "Threads")
  }

  fun testVariableInsideQuotedPath() {
    variants("set(LOCAL_DIR x)\ninclude(\"\${<caret>}/helper.cmake\")", "CMAKE_CURRENT_LIST_DIR", "LOCAL_DIR")
    myFixture.configureByText("CMakeLists.txt", "include(\"\${CMAKE_CURRENT_LIST_DI<caret>}/helper.cmake\")")
    myFixture.completeBasic()
    if (myFixture.lookup != null) myFixture.finishLookup('\n')
    myFixture.checkResult("include(\"\${CMAKE_CURRENT_LIST_DIR}/helper.cmake\")")
  }
}
