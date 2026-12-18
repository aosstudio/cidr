package org.aosstudio.test

import com.intellij.codeInspection.ex.InspectionToolRegistrar
import com.intellij.openapi.application.PathManager
import com.intellij.psi.PsiNamedElement
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase

class JniInspectionTest : BasePlatformTestCase() {
  private fun enable() {
    val tools = InspectionToolRegistrar.getInstance().createTools().filter { it.shortName in setOf("JavaJni", "KotlinJni", "Jni") }
    myFixture.enableInspections(*tools.map { it.tool }.toTypedArray())
  }

  private fun messages() = myFixture.doHighlighting().mapNotNull { it.description }

  fun testRegisteredOverloadAndMissingMethod() {
    enable()
    val file =
      myFixture.addFileToProject(
        "app/src/main/java/pkg/Api.java",
        "package pkg; class Api { static native void run(int x); static native void run(long x); }",
      )
    myFixture.addFileToProject(
      "app/src/main/cpp/api.cpp",
      """
      JNINativeMethod table[] = {{"run","(I)V",(void*)invoke}};
      void init(JNIEnv *env) {
        auto cls = env->FindClass("pkg/Api");
        env->RegisterNatives(cls,table,1);
      }
      """
        .trimIndent(),
    )
    myFixture.configureFromExistingVirtualFile(file.virtualFile)
    val missing = myFixture.doHighlighting().filter { it.description?.contains("No JNI implementation") == true }
    assertEquals(missing.toString(), listOf(file.text.indexOf("run(long")), missing.map { it.startOffset })
    myFixture.editor.caretModel.moveToOffset(file.text.indexOf("run(int") + 1)
    assertEmpty(myFixture.filterAvailableIntentions("Create JNI implementation"))
  }

  fun testCLinkageAndLifecycle() {
    enable()
    myFixture.addFileToProject("pkg/Api.java", "package pkg; class Api { static native int run(long value); }")
    myFixture.configureByText(
      "jni.cpp",
      """
      // JNIEXPORT void JNI_OnLoad() {}
      JNIEXPORT void JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {}
      extern "C" {
        JNIEXPORT void JNICALL JNI_OnUnload(JavaVM *vm, void *) {}
      }
      JNIEXPORT jint JNICALL Java_pkg_Api_run(JNIEnv *env, jobject self, jint x) {}
      """
        .trimIndent(),
    )
    val warnings = messages()
    for (message in
      listOf(
        "JNI return type should be jint",
        "JNI export needs C linkage",
        "Expected JNI parameter type jclass",
        "Expected JNI parameter type jlong",
      )) assertTrue(warnings.toString(), message in warnings)
    assertEquals(1, warnings.count { it.contains("return type") })
  }

  fun testLookupFixAndIdChecks() {
    enable()
    myFixture.addFileToProject("pkg/Api.java", "package pkg; class Api { int count; long read(int x) { return x; } }")
    val body =
      """
      void inspect(JNIEnv *env,jobject obj) {
        auto cls = env->FindClass("pkg/Api");
        auto id = env->GetMethodID(cls,"read","(I)<caret>I");
        auto field = env->GetFieldID(cls,"count","I");
        env->GetLongField(obj,field);
        env->SetIntField(obj,field);
        env->NewObject(cls,id,5);
      }
      """
        .trimIndent()
    myFixture.configureByText("jni.cpp", body)
    val warnings = messages()
    for (message in
      listOf(
        "JNI descriptor does not match 'read'",
        "Expected GetIntField for this JNI ID",
        "NewObject requires a constructor ID",
        "Expected 1 value arguments after this JNI ID",
      )) assertTrue(warnings.toString(), message in warnings)
    myFixture.checkPreviewAndLaunchAction(myFixture.findSingleIntention("Replace with \"(I)J\""))
    myFixture.checkResult(body.replace("(I)<caret>I", "(I)J"))
  }

  fun testOverloadedMethodDescriptors() {
    myFixture.addFileToProject(
      "pkg/Api.java",
      "package pkg; class Api { native long read(int x); native void read(int[] x); static native void read(double x); }",
    )
    myFixture.configureByText(
      "jni.cpp",
      """void f(JNIEnv *env) {
      auto cls = env->FindClass("pkg/Api");
      env->GetMethodID(cls, "read", "<caret>");
    }""",
    )
    val variants = myFixture.completeBasic()?.map { it.lookupString }.orEmpty()
    assertTrue(variants.toString(), variants.containsAll(listOf("(I)J", "([I)V")))
    assertFalse("(D)V" in variants)
  }

  fun testInternalExternalName() {
    enable()
    PsiTestUtil.addLibrary(
      testRootDisposable,
      module,
      "Kotlin stdlib",
      PathManager.getHomePath() + "/plugins/Kotlin/kotlinc/lib",
      "kotlin-stdlib.jar",
    )
    myFixture.configureByText("Api.kt", "class Api { inte<caret>rnal external fun read(value: Int): Long }")
    assertTrue(messages().any { it.contains("mangle") })
    myFixture.checkPreviewAndLaunchAction(myFixture.findSingleIntention("Replace with @JvmName(\"read\") internal"))
    myFixture.checkResult("class Api { @JvmName(\"read\") internal external fun read(value: Int): Long }")
    assertFalse(messages().any { it.contains("mangle") })
    val native = myFixture.addFileToProject("api.cpp", "extern \"C\" jlong Java_Api_read(JNIEnv *, jobject, jint) {return 0;}")
    fun declaration() =
      requireNotNull(native.findReferenceAt(native.text.indexOf("Java_Api_read"))?.resolve() as? PsiNamedElement) { messages().toString() }
    myFixture.renameElement(declaration(), "readData", false, false)
    assertTrue(native.text, native.text.contains("Java_Api_read("))
    assertEquals("readData", declaration().name)
  }

  fun testCMethodIdScope() {
    enable()
    myFixture.configureByText(
      "api.c",
      """
      void read(JNIEnv *env, jclass c, jobject o) {
        jmethodID id = (*env)->GetMethodID(env, c, "read", "(I)J");
        (*env)->CallNonvirtualIntMethod(env, o, c, id, 1);
      }
      void other(JNIEnv *env, jmethodID id, jobject o) {
        (*env)->CallVoidMethod(env, o, id);
      }
      """
        .trimIndent(),
    )
    assertEquals(listOf("Expected CallNonvirtualLongMethod for this JNI ID"), messages().filter { it.contains("JNI ID") })
  }

  fun testNativeTableCompletion() {
    myFixture.addFileToProject("pkg/Api.java", "package pkg; class Api { native void send(); native int receive(); void helper() {} }")
    myFixture.configureByText(
      "jni.cpp",
      """
      JNINativeMethod api[] = {{"<caret>", "()V", (void*)impl}};
      void bind(JNIEnv *env) { env->RegisterNatives(env->FindClass("pkg/Api"), api, 1); }
      """
        .trimIndent(),
    )
    val methods = myFixture.completeBasic()?.map { it.lookupString }.orEmpty()
    assertTrue(methods.toString(), methods.containsAll(listOf("send", "receive")))
    assertFalse("helper" in methods)
  }
}
