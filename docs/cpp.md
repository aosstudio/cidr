# C/C++ editing

Sync the Android project and open a C or C++ file in the project. In trusted projects, clangd uses the compile commands for the selected variant and ABI. Wait for indexing to finish before searching across files.

## Add C++ to an Android module

In the Project window, right-click an Android Gradle module and choose **Add C++ to Module**. This action appears after sync for modules without a linked native build. Link an existing `CMakeLists.txt` or `Android.mk`, or choose an empty directory for a new CMake shared library. Check the CMake version before confirming. CIDR suggests the newest version in the project's SDK. Leave it blank to use the Gradle plugin's default. Confirming updates the module's Gradle script and starts a sync.

Right-click a directory and choose **New → C/C++ Source File** or **C/C++ Header File**. A source file can include a matching new header. To update CMake, choose a target under **Add to target**. This option lists literal, top-level library and executable definitions in the nearest configured `CMakeLists.txt`. Edit conditional targets, variable-based source lists and `Android.mk` by hand.

After changing a source list, choose **Refresh Linked C++ Projects**. Until the active variant and ABI include the source, an editor banner offers to open the build script or refresh the project. Headers need no separate compile command.

In the Project window options, clear **Show Files Unknown to CMake** to limit the Android view's **cpp** tree to files in the active CMake model. This can hide headers that are only included from source. The option leaves ndk-build directories unchanged.

During native debugging, a warning identifies the optimization flag for an optimized source file. If stepping skips lines or variables are unavailable, rebuild the target with `-O0` and restart debugging.

## Navigate

- Choose **Navigate → Switch Header/Source** to open the counterpart suggested by clangd. If clangd has no match, CIDR looks for a single matching file with the same base name in the same directory.
- Choose **Navigate → Include Hierarchy** to see the headers a file includes and the project files that include it. Expand a file to follow the next level. Press **Enter** or double-click a file to open it.
- Place the caret on a symbol and use **Find Usages**, **Rename**, **Call Hierarchy** or **Type Hierarchy**. Use **File Structure** to jump between declarations in the current file.

The include tree follows literal quoted and angle-bracket includes. It searches the including directory first for quoted names, then uses the synchronized header paths. It skips unresolved paths and macro-generated names. Both sides of a conditional can appear.

## Write and review code

Use **Parameter Info** inside a call and **Quick Documentation** on a symbol. Clangd also supplies type and parameter hints, folding ranges and context actions. For example, place the caret on an inferred `auto` type and use **Alt+Enter** to replace it with its deduced type when available.

Type `/**` or `/*!` on a line immediately above a function and press **Enter**. CIDR adds a documentation block with parameter and return tags for simple declarations. Check the tags for complex C++ signatures. Enter continues documentation lines, including `///` and `//!`. Use **Basic Completion** after `@` or `\` in documentation comments to complete common Doxygen commands.

## Generate C++ code

Place the caret inside a class or struct and choose **Code → Generate** (Alt+Insert on Linux). To use only certain fields, select their declarations first. Review or edit the proposed code before accepting. One **Undo** reverts the generated code and any added includes.

- **Constructor** uses the fields in declaration order. **Destructor** adds a defaulted destructor.
- **Getter**, **Setter** and **Getter and Setter** skip existing accessor names. Setters skip const and reference fields.
- **Equality Operators** compares the fields. **Relational Operators** orders them lexicographically. **Stream Output Operator** writes field names and values to an output stream. Select fields that support the requested operations.
- For **Generate Definitions**, put the caret on a function declaration ending in a semicolon. Edit the proposed body to implement the function in place. CIDR checks for an existing definition using clangd. Let indexing finish first.

## Refactor a C++ selection

Select code inside a function and choose **Refactor → Extract/Introduce** or search for the action with **Find Action**. Use a fresh name. Each action edits the current file and replaces the selection only.

| Action | Selection and result |
| --- | --- |
| Introduce Variable or Constant | Select a complete expression in a simple statement. The local declaration goes immediately before that statement. Check the evaluation order if the statement has side effects. |
| Introduce Parameter | Select a numeric, character or boolean literal in a standalone function or inline method. The new trailing parameter uses the literal as its default. Existing calls keep their spelling. Changing the signature can affect function pointers and binary compatibility. |
| Introduce Macro | Select a single-line expression. A parenthesized macro surrounds the use with `#define` and `#undef`. |
| Introduce Type Alias | Select an explicit type such as `int` in a local declaration. The action introduces a local `using` alias. |
| Extract Method | Select an expression or complete expression statements in the outer block of a non-template function. The helper takes referenced variables by reference. |
| Extract Lambda | Select an expression or complete expression statements. The local lambda captures by reference. Use this for selections that need the current object in an out-of-class method. |

These actions use the active clangd configuration. Review the result before committing, especially for macros, overloaded functions and types that cannot be copied or default constructed.

## Checks and formatting

Under **Settings → Languages & Frameworks → C/C++**, choose whether to run clang-tidy checks and select a fallback style for **Reformat Code**. Applying a change restarts clangd for this project.

Checks are enabled by default. Use `.clang-tidy` to select checks supported by clangd. A project `.clang-format` or `_clang-format` takes precedence over the fallback style, which defaults to LLVM.
