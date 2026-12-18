# C/C++ editing

Sync the Android project and open a C or C++ file in the project. In trusted projects, clangd uses the compile commands for the selected variant and ABI. Wait for indexing to finish before searching across files.

## Navigate

- Choose **Navigate → Switch Header/Source** to open the counterpart suggested by clangd. If clangd has no match, CIDR looks for a single matching file with the same base name in the same directory.
- Choose **Navigate → Include Hierarchy** to see the headers a file includes and the project files that include it. Expand a file to follow the next level. Press **Enter** or double-click a file to open it.
- Place the caret on a symbol and use **Find Usages**, **Rename**, **Call Hierarchy** or **Type Hierarchy**. Use **File Structure** to jump between declarations in the current file.

The include tree follows literal quoted and angle-bracket includes. It searches the including directory first for quoted names, then uses the synchronized header paths. It skips unresolved paths and macro-generated names. Both sides of a conditional can appear.

## Write and review code

Use **Parameter Info** inside a call and **Quick Documentation** on a symbol. Clangd also supplies type and parameter hints, folding ranges and context actions. For example, place the caret on an inferred `auto` type and use **Alt+Enter** to replace it with its deduced type when available.

Type `/**` or `/*!` on a line immediately above a function and press **Enter**. CIDR adds a documentation block with parameter and return tags for simple declarations. Check the tags for complex C++ signatures. Enter continues documentation lines, including `///` and `//!`. Use **Basic Completion** after `@` or `\` in documentation comments to complete common Doxygen commands.

## Checks and formatting

Under **Settings → Languages & Frameworks → C/C++**, choose whether to run clang-tidy checks and select a fallback style for **Reformat Code**. Applying a change restarts clangd for this project.

Checks are enabled by default. Use `.clang-tidy` to select checks supported by clangd. A project `.clang-format` or `_clang-format` takes precedence over the fallback style, which defaults to LLVM.
