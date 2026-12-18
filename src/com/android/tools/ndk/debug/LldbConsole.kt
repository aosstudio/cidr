package com.android.tools.ndk.debug

import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.execution.ui.ExecutionConsole
import com.intellij.execution.ui.RunnerLayoutUi
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.TextFieldWithHistory
import com.intellij.ui.components.JBTextField
import com.intellij.ui.content.Content
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.UIUtil
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.ui.XDebugTabLayouter
import java.awt.AWTEvent
import java.awt.BorderLayout
import java.awt.event.KeyEvent
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JLayer
import javax.swing.JPanel
import javax.swing.JTabbedPane
import javax.swing.plaf.LayerUI

internal class LldbConsole(private val session: XDebugSession, private val execute: (String) -> Unit) : XDebugTabLayouter() {
  override fun registerConsoleContent(ui: RunnerLayoutUi, console: ExecutionConsole): Content {
    val input = TextFieldWithHistory()
    // Intercept printable input before the read-only editor consumes it. Leave search and shortcuts alone.
    val prompt =
      object : LayerUI<JComponent>() {
        override fun processKeyEvent(event: KeyEvent, layer: JLayer<out JComponent>) {
          if (event.id != KeyEvent.KEY_TYPED || event.isConsumed || !UIUtil.isReallyTypedEvent(event)) return
          if (event.component !== console.preferredFocusableComponent || session.isStopped) return
          event.consume()
          input.textEditor.requestFocusInWindow()
          input.textEditor.replaceSelection(event.keyChar.toString())
        }
      }
    val transcript = JLayer(console.component, prompt).apply { layerEventMask = AWTEvent.KEY_EVENT_MASK }
    input.textEditor.addActionListener {
      val command = input.text.trim()
      if (command.isNotEmpty() && !session.isStopped) {
        input.addCurrentTextToHistory()
        input.text = ""
        print("(lldb) $command", ConsoleViewContentType.USER_INPUT)
        execute(command)
      }
    }
    val line =
      JPanel(BorderLayout()).apply {
        add(JLabel("(lldb) "), BorderLayout.WEST)
        add(input, BorderLayout.CENTER)
      }
    val panel =
      JPanel(BorderLayout()).apply {
        add(transcript, BorderLayout.CENTER)
        add(line, BorderLayout.SOUTH)
      }
    val inspector = NativeInspector(session)
    session.addSessionListener(inspector, console)
    val tabs =
      JTabbedPane().apply {
        addTab("LLDB", panel)
        addTab("Inspect", inspector)
        addTab(
          "Breakpoints",
          stops { command ->
            selectedIndex = 0
            print("(lldb) $command", ConsoleViewContentType.USER_INPUT)
            execute(command)
          },
        )
      }
    return super.registerConsoleContent(
      ui,
      object : ExecutionConsole by console {
        override fun getComponent() = tabs

        override fun getPreferredFocusableComponent() = input.textEditor
      },
    )
  }

  // Absolute addresses belong to this process. Keep these stops in LLDB rather
  // than persisting them with the project's source breakpoints across launches.
  private fun stops(run: (String) -> Unit): JPanel {
    val kind = ComboBox(arrayOf("Address", "Watch writes", "Watch reads", "Watch reads and writes", "C++ throw", "C++ catch"))
    val address = JBTextField(24)
    address.emptyText.text = "Hex address or pointer expression"
    val size = ComboBox(arrayOf(1, 2, 4, 8))
    val add = JButton("Add")
    val list = JButton("List")
    fun update() {
      val exception = kind.selectedIndex >= 4
      address.isEnabled = !exception
      size.isEnabled = kind.selectedIndex in 1..3
      add.isEnabled = exception || address.text.isNotBlank()
    }
    kind.addActionListener { update() }
    address.document.addDocumentListener(
      object : com.intellij.ui.DocumentAdapter() {
        override fun textChanged(e: javax.swing.event.DocumentEvent) = update()
      },
    )
    update()
    add.addActionListener {
      val pointer = address.text.trim()
      val command =
        when (kind.selectedItem) {
          "Address" -> "breakpoint set --address ${NativeDebugProcess.quote(pointer)}"
          "C++ throw" -> "breakpoint set -E c++ --on-throw true --on-catch false"
          "C++ catch" -> "breakpoint set -E c++ --on-throw false --on-catch true"
          else -> {
            val access =
              when (kind.selectedItem) {
                "Watch writes" -> "write"
                "Watch reads" -> "read"
                else -> "read_write"
              }
            "watchpoint set expression -w $access -s ${size.selectedItem} -- $pointer"
          }
        }
      run(command)
    }
    list.addActionListener { run(if (size.isEnabled) "watchpoint list" else "breakpoint list") }
    return FormBuilder.createFormBuilder()
      .addLabeledComponent("Stop on", kind)
      .addLabeledComponent("Address", address)
      .addLabeledComponent("Bytes to watch", size)
      .addComponent(
        JPanel().apply {
          add(add)
          add(list)
        },
      )
      .addComponentFillVertically(JPanel(), 0)
      .panel
  }

  fun print(text: String, type: ConsoleViewContentType = ConsoleViewContentType.NORMAL_OUTPUT) {
    if (text.isNotEmpty() && !session.isStopped) session.consoleView.print(if (text.endsWith('\n')) text else "$text\n", type)
  }
}
