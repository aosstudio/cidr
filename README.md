# AOSStudio CIDR

AOSStudio CIDR integrates clangd for C/C++ editing and LLDB for native debugging. Developers can debug Java and C++ in the same session. The plugin supports Gradle projects using CMake or ndk-build and accepts C/C++ configurations from Bazel for Android Studio (ASwB) query sync.

## Compatibility

- The host-independent `android-ndk.jar` targets AOSStudio 2026.2.2 (IntelliJ Platform 262, JBR 25). It requires an IDE distribution with matching native tools for the host platform.
- The plugin uses the ID `com.android.tools.ndk` and provides the modules `com.intellij.cidr.lang` and `com.intellij.modules.cidr.debugger`. Only one provider of these IDs can be installed.
- Native and dual debugging currently support debuggable Android x86_64 app processes on devices and emulators that allow `run-as`.
