# Editing CMake files

You can edit and navigate CMake files before Gradle sync. The editor uses the bundled TextMate grammars for syntax highlighting.

## Editing

Use **Comment with Line Comment** in `CMakeLists.txt`, `*.cmake` and `CMakeCache.txt` to toggle `#` on the current line or all lines touched by a selection. With no selection, the caret moves down by default.

In `CMakeLists.txt` and `*.cmake` scripts, use **Comment with Block Comment** to wrap just the selected text in `#[[` and `]]`. Scripts also support bracket matching and folding for multiline commands, conditionals, loops, functions, macros and `block()` sections.

## File navigation

Place the caret on the first argument of `include()` or `add_subdirectory()` and use **Go to Declaration**. You can also Ctrl+click the argument on Linux and Windows or Command+click it on macOS.

| Example | Opens |
| --- | --- |
| `include("${CMAKE_CURRENT_LIST_DIR}/Helper.cmake")` | `Helper.cmake` beside the current script |
| `include("${CMAKE_CURRENT_SOURCE_DIR}/cmake/Setup.cmake")` | `cmake/Setup.cmake` under the current source directory |
| `include(CompilerSettings)` | The first `CompilerSettings.cmake` found on the project's `CMAKE_MODULE_PATH` |
| `add_subdirectory(src)` | `src/CMakeLists.txt` under the current source directory |

The editor resolves relative paths from the source directory. For an included script, it uses the nearest enclosing directory that contains a `CMakeLists.txt`. This can differ from the actual caller's directory when several projects share a script.

Navigation reads `CMAKE_MODULE_PATH` entries from `set()`, `unset()`, `list(APPEND …)` and `list(PREPEND …)`. It does not run CMake, evaluate arbitrary variables or conditions, or search the SDK's built-in modules.
