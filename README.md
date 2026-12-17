# AOSStudio CIDR

AOSStudio CIDR integrates clangd for C/C++ editing and LLDB for native debugging. Developers can debug Java and C++ in the same session. The plugin supports Gradle projects using CMake or ndk-build and accepts C/C++ configurations from Bazel for Android Studio (ASwB) query sync.

You can edit `CMakeLists.txt`, `*.cmake` and `CMakeCache.txt` with syntax highlighting and line comments before Gradle sync. CMake scripts also support block comments, bracket matching and code folding.

## Compatibility

- The host-independent `android-ndk.jar` targets AOSStudio 2026.2.2 (IntelliJ Platform 262, JBR 25). It requires an IDE distribution with matching native tools for the host platform.
- The plugin uses the ID `com.android.tools.ndk` and provides the modules `com.intellij.cidr.lang` and `com.intellij.modules.cidr.debugger`. Only one provider of these IDs can be installed.
- Native and dual debugging support debuggable `arm64-v8a`, `armeabi-v7a`, `x86_64` and `x86` app processes on Android 9 (API 28) or later. The device or emulator must allow `run-as`. The IDE needs an Android `lldb-server` and the project needs unstripped libraries matching the app process ABI, which can differ from the device's primary ABI.
