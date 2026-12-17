package org.aosstudio.test

import com.intellij.psi.PsiFile
import com.intellij.testFramework.fixtures.BasePlatformTestCase

class JniNavigationTest : BasePlatformTestCase() {
  private fun PsiFile.declaration(symbol: String) = requireNotNull(findReferenceAt(text.indexOf(symbol))?.resolve()) { symbol }

  fun testOverloadRename() {
    val java = myFixture.addFileToProject("pkg/A_B.java", "package pkg; class A_B { native int read(int[] v); native int read(long v); }")
    val array = "Java_pkg_A_1B_read___3I"
    val scalar = "Java_pkg_A_1B_read__J"
    val cpp =
      myFixture.addFileToProject(
        "jni.cpp",
        """
      // $array(JNIEnv *env, jobject self, jintArray v) {}
      const char *name = "$array";
      jint $array(JNIEnv *env, jobject self, jintArray v);
      jint $array(JNIEnv *env, jobject self, jintArray v) { return 0; }
      jint $scalar(JNIEnv *env, jobject self, jlong v) { return 1; }
      """
          .trimIndent(),
      )
    val declaration = cpp.declaration("${array}(JNIEnv *env, jobject self, jintArray v) { return")
    assertEquals(java, declaration.containingFile)
    assertEquals(java.text.indexOf("read(int"), declaration.textOffset)
    assertEquals(java.text.indexOf("read(long"), cpp.declaration(scalar).textOffset)
    assertEquals(1, myFixture.findUsages(declaration).size)
    val before = cpp.text
    myFixture.renameElement(declaration, "read_array", false, false)
    assertEquals(
      before.replace(
        "${array}(JNIEnv *env, jobject self, jintArray v) { return",
        "Java_pkg_A_1B_read_1array___3I(JNIEnv *env, jobject self, jintArray v) { return",
      ),
      cpp.text,
    )
  }

  fun testJvmStaticInNamedCompanion() {
    val kotlin =
      myFixture.addFileToProject(
        "sample/Fcitx.kt",
        "package sample\nclass Fcitx { private companion object JNI { @JvmStatic external fun saveFcitxState() } }",
      )
    val cpp =
      myFixture.addFileToProject(
        "native-lib.cpp",
        "extern \"C\" JNIEXPORT void JNICALL\nJava_sample_Fcitx_saveFcitxState(JNIEnv *env, jclass clazz) {}",
      )
    val method = cpp.declaration("Java_sample_Fcitx_saveFcitxState")
    assertEquals(kotlin, method.containingFile)
    assertEquals(kotlin.text.indexOf("saveFcitxState"), method.textOffset)
    assertEquals(1, myFixture.findUsages(method).size)
    myFixture.renameElement(method, "saveState", false, false)
    assertTrue(cpp.text, cpp.text.contains("Java_sample_Fcitx_saveState("))
  }

  fun testCreateOverloadedCImplementation() {
    val java =
      myFixture.addFileToProject(
        "app/src/main/java/pkg/Api.java",
        "package pkg; class Api { static native long send(int[] data); static native long send(int v); }",
      )
    val c = myFixture.addFileToProject("app/src/main/jni/bridge.c", "// Native methods\n")
    myFixture.configureFromExistingVirtualFile(java.virtualFile)
    myFixture.editor.caretModel.moveToOffset(java.text.indexOf("send") + 2)
    myFixture.launchAction(myFixture.findSingleIntention("Create JNI implementation"))
    assertTrue(c.text, c.text.contains("JNIEXPORT jlong JNICALL"))
    assertTrue(c.text, c.text.contains("Java_pkg_Api_send___3I(JNIEnv *env, jclass clazz, jintArray"))
    assertFalse(c.text, c.text.contains("extern \"C\""))
    assertEquals(java, c.declaration("Java_pkg_Api_send___3I").containingFile)
  }
}
