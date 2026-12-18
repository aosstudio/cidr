# JNI editing

Place the caret on a Java `native` method name, a Kotlin `external` function name or its exported `Java_…` function in C or C++. Press **Ctrl+B** or click the gutter icon to go to the other side. For overloaded native methods, CIDR matches the JNI suffix against the JVM parameter types.

On the Java or Kotlin declaration, choose **Find Usages** (Alt+Shift+7 on KDE) to see the native implementation alongside callers. Use **Rename** (Shift+F6) on the declaration to update the export with it. A Kotlin method with a fixed `@JvmName` keeps its exported name.

## Create an implementation

In an Android source set, place the caret on a native method name and choose **Alt+Enter → Create JNI implementation**. If several C or C++ files are directly inside the source set's `cpp` or `jni` directories, select a destination. If there are none, CIDR creates `native-lib.cpp` in an existing directory or creates the `cpp` directory first.

Replace the placeholder body and make sure the file is part of your CMake or ndk-build target. CIDR leaves build scripts unchanged.

Navigation and rename use name-based binding. Before offering to generate a stub, CIDR also looks for a matching entry in a `JNINativeMethod` table passed to `RegisterNatives`. Wait for indexing to finish so the IDE can resolve parameter types.

## Check JNI bindings

Under **Settings → Editor → Inspections → JNI**, configure checks for missing implementations, Kotlin visibility, C linkage, native signatures and JNI calls. Press **Alt+Enter** on a warning to see available fixes. For example, if Kotlin would add a module suffix to an `internal external` member, you can pin its JVM name with `@JvmName`.

Inside a JNI string, use **Code → Code Completion → Basic** to complete a slash-separated class name in `FindClass`, a member name or a JVM descriptor. For example, after `auto cls = env->FindClass("java/lang/String");`, request completion in the last string of `env->GetMethodID(cls, "length", "")` to insert `()I`.

CIDR follows direct class and ID assignments in the same source file. It checks method and field lookups, calls, constructors and registration tables. Macros, computed strings, handles passed between files and registrations in prebuilt libraries can hide bindings from the editor. Check for those before creating a new implementation.

Long JNI export names fold to `Class.method`. Expand a fold to inspect the actual symbol. Parameter hints show the JVM types behind `jobject` and `jobjectArray` when the corresponding declaration is available.
