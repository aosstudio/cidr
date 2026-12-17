# JNI navigation and refactoring

Place the caret on a Java `native` method name, a Kotlin `external` function name or its exported `Java_…` function in C or C++. Press **Ctrl+B** or click the gutter icon to go to the other side. For overloaded native methods, CIDR matches the JNI suffix against the JVM parameter types.

On the Java or Kotlin declaration, choose **Find Usages** (Alt+Shift+7 on KDE) to see the native implementation alongside callers. Use **Rename** (Shift+F6) on the declaration to update the export with it.

## Create an implementation

In an Android source set, place the caret on a native method name and choose **Alt+Enter → Create JNI implementation**. If several C or C++ files are directly inside the source set's `cpp` or `jni` directories, select a destination. If there are none, CIDR creates `native-lib.cpp` in an existing directory or creates the `cpp` directory first.

Replace the placeholder body and make sure the file is part of your CMake or ndk-build target. CIDR leaves build scripts unchanged.

These actions use name-based JNI binding. Check for dynamic registration with `RegisterNatives` before generating a stub. For overloaded methods, wait for indexing to finish and make sure the IDE can resolve all parameter types.
