# Editing CMake files

You can edit and navigate CMake files before Gradle sync. The editor uses the bundled TextMate grammars for syntax highlighting.

## Editing

Use **Comment with Line Comment** in `CMakeLists.txt`, `*.cmake` and `CMakeCache.txt` to toggle `#` on the current line or all lines touched by a selection. With no selection, the caret moves down by default.

In `CMakeLists.txt` and `*.cmake` scripts, use **Comment with Block Comment** to wrap just the selected text in `#[[` and `]]`. Scripts also support bracket matching and folding for multiline commands, conditionals, loops, functions, macros and `block()` sections.

## Creating scripts

In the Project view, right-click a directory and choose **New → CMakeLists.txt**. If the file already exists, Studio opens it without replacing its contents.

At the start of a command, type a live template abbreviation and press Tab to expand it. Press Tab again to move between fields.

| Abbreviation | Template |
| --- | --- |
| `cmproject` | Minimum CMake version and project name |
| `cmlib` | Shared library and source files |
| `cmfunc` | Function definition |
| `cmif` | Conditional block |

## Formatting and inspections

Choose **Code → Reformat Code** to format a script or selection. The default KDE shortcut is Alt+Shift+L. Configure tabs, indentation and continuation indentation under **Settings → Editor → Code Style → CMake**. The formatter preserves whitespace inside quoted and bracket arguments.

Studio reports incomplete commands and unclosed blocks. Under **Settings → Editor → Inspections → CMake**, you can configure warnings for deprecated commands, variable references and mismatched closing arguments. For example, place the caret on `OFF` in `endif(OFF)` following `if(ON)`, press Alt+Enter and choose **Remove mismatched block arguments**.

Variable checks report unclosed references and possible case mistakes such as `${prefix}` after `set(PREFIX path)`. A name supplied by Gradle or a toolchain may have no declaration in the script.

## Completion and help

In a CMake script, choose **Code → Code Completion → Basic** to see suggestions at the caret. This also works if your input method uses Ctrl+Space. The following shortcuts use the default Linux keymap.

| Action | Shortcut | Example |
| --- | --- | --- |
| Basic Completion | Ctrl+Space | Type `target_link_` to see matching commands. Inside `include()`, choose a module or file. After the target name in `target_link_libraries()`, choose a library or a keyword such as `PRIVATE`. |
| Parameter Info | Ctrl+P | Place the caret inside a command's parentheses to see signature variants and the current argument. |
| Quick Documentation | Ctrl+Q | Place the caret on a built-in command, variable or module name to read its description. |

Completion includes earlier declarations in the current script, such as variables in `${…}`, functions, macros and targets. Project modules come from the same search paths used for navigation. For example, a module named `FindExample.cmake` contributes `FindExample` to `include()` and `Example` to `find_package()`.

The editor uses an offline reference adapted from the CMake 3.31.6 help files under the [BSD 3-Clause license](../resources/cmake/Copyright.txt). Suggestions and signature summaries may differ from the CMake version selected by your project.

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

## Symbol navigation

Use these actions in `CMakeLists.txt` and `*.cmake` files. Studio selects a default keymap based on your desktop environment. Check **Settings → Keymap** for the active shortcuts.

| Action | KDE | XWin | Example |
| --- | --- | --- | --- |
| Go to Declaration | Ctrl+B or Ctrl+click | Ctrl+B or Ctrl+click | Follow a function or macro call, a variable in `${NAME}`, or a target in `target_link_libraries()` to its declaration. |
| Find Usages | Alt+Shift+7 | Alt+F7 | Place the caret on a declared name to find references across included scripts and subdirectories. |
| File Structure | Ctrl+0 | Ctrl+F12 | Browse declarations nested under functions, macros, loops and conditionals. |

The editor breadcrumbs show the enclosing blocks. Click a breadcrumb to jump to the start of that block.

Navigation follows the same paths as file navigation. An included script shares the caller's variables. A subdirectory inherits variables from its parent and can shadow them. Function and macro names are case-insensitive. Variable and target names are case-sensitive.

The editor reads declarations in source order without running the build. It visits each script once, using the first reachable inclusion. Results can differ from the configured build for conditional definitions, repeated includes, generated names and assignments that depend on invoking a function or macro.

## Refactoring

- Place the caret on a function, macro, variable or target and choose **Refactor → Rename** (Shift+F6). Check the preview for dynamically constructed names or paths.
- Use **Safe Delete** (Alt+Delete on KDE) on a declaration to check references before removing it. Deleting a function or macro removes its entire block.
- To move a source file, use **Refactor → Move** with reference search enabled. Studio updates direct source paths in `add_library()`, `add_executable()` and `target_sources()`, as well as existing C/C++ files in `set()`, `list(APPEND …)` and `list(PREPEND …)`. Paths starting with `${CMAKE_CURRENT_LIST_DIR}/` or `${CMAKE_CURRENT_SOURCE_DIR}/` are supported. Review paths built from other variables or generator expressions manually.
