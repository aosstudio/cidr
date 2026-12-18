# Native debugging

Build a debuggable app with matching native symbols. In **Run → Edit Configurations**, select the Android app and open **Debugger**. Choose **Native Only** or **Dual (Java + Native)**. Set a breakpoint on an executable line in the C++ source and start debugging. In a dual session, select the native session in the Debug window to use LLDB.

## Run LLDB commands

In the native session, open **Console → LLDB**. Type a command in the `(lldb)` field below the launch log and press **Enter**. Typing in the log also moves input to this field. Try `frame info`, `frame variable` or `thread backtrace` when stopped. Use the input dropdown to recall commands from this session.

To run commands automatically, enter one command per line in the run configuration's **Debugger** settings. Review shared configurations before running them. LLDB commands can run code on the host.

- **LLDB Startup Commands** runs before LLDB creates the target. For example, define `command alias whereami frame info`.
- **LLDB Post Attach Commands** runs after LLDB attaches, while the process is stopped. For example, use `process status` to inspect the initial stop.

## Stop on an address, a data access or an exception

Open **Console → Breakpoints**, choose a stop type and click **Add**. LLDB prints the result and the ID in **LLDB**.

- **Address** accepts an instruction address from disassembly.
- **Watch writes**, **Watch reads** and **Watch reads and writes** take an address or pointer expression such as `&counter` and a byte count. Choose the size of the value to watch. Hardware support, alignment and the number of available watchpoints vary by device. Remove a watchpoint before a local variable goes out of scope.
- **C++ throw** and **C++ catch** stop in the C++ runtime. Select a caller in **Frames** to find the application code.

These stops last for the current LLDB session. Use **List** to see IDs. To remove ID 2, run `watchpoint delete 2` for a data watchpoint or `breakpoint delete 2` for an address or exception breakpoint.

## Inspect a paused frame

Expand **Registers** in **Variables** for register groups. LLDB supplies summaries and expandable elements for supported standard library types such as `std::vector`. The available renderers depend on the bundled LLDB and the app's debug information.

In **Console → Inspect**, choose a view, enter a hexadecimal address or pointer expression and click **Show**. Results are snapshots. Refresh after stepping or changing frames.

| View | What to enter |
| --- | --- |
| Memory | An address and a byte count for a hexadecimal dump with printable characters. |
| Disassembly | An instruction count. Leave the address empty to start at the selected frame's instruction pointer. |
| Array | A pointer, element count and numeric type. Elements are contiguous and little-endian. |
| Image | A pointer, width, height and pixel layout. Use tightly packed 8-bit gray, RGB or RGBA data up to 4 MiB. For a padded image, inspect a contiguous copy. |
