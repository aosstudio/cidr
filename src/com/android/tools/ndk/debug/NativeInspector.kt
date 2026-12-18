package com.android.tools.ndk.debug

import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.XDebugSessionListener
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.Font
import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.HexFormat
import javax.swing.*
import org.eclipse.lsp4j.debug.*

internal class NativeInspector(private val session: XDebugSession) : JPanel(BorderLayout()), XDebugSessionListener {
  private val mode = ComboBox(arrayOf("Memory", "Disassembly", "Array", "Image"))
  private val address = JBTextField(22)
  private val count = JSpinner(SpinnerNumberModel(64, 1, 4096, 1))
  private val rowsField = JSpinner(SpinnerNumberModel(64, 1, 4096, 1))
  private val format = ComboBox(arrayOf("uint8", "int8", "int16", "int32", "int64", "float", "double"))
  private val pixels = ComboBox(arrayOf("Gray", "RGB", "RGBA"))
  private val units = JLabel()
  private val by = JLabel("×")
  private val result = JBScrollPane()
  private var revision = 0
  private var inspectedFrame: NativeStack.Frame? = null

  override fun sessionResumed() = invalidateFrame()

  override fun sessionStopped() = invalidateFrame()

  override fun stackFrameChanged() = invalidateFrame()

  private fun invalidateFrame() {
    SwingUtilities.invokeLater {
      if (inspectedFrame != null && (session.isStopped || !session.isSuspended || inspectedFrame !== session.currentStackFrame)) {
        revision++
        inspectedFrame = null
        result.setViewportView(JLabel("Frame changed. Pause and choose Show to refresh."))
      }
    }
  }

  init {
    val show = JButton("Show")
    val query =
      JPanel(BorderLayout()).apply {
        add(mode, BorderLayout.WEST)
        add(address, BorderLayout.CENTER)
        add(show, BorderLayout.EAST)
      }
    val controls =
      JPanel(FlowLayout(FlowLayout.LEFT)).apply {
        add(units)
        add(count)
        add(by)
        add(rowsField)
        add(format)
        add(pixels)
      }
    add(
      JPanel(BorderLayout()).apply {
        add(query, BorderLayout.NORTH)
        add(controls, BorderLayout.CENTER)
      },
      BorderLayout.NORTH,
    )
    add(result, BorderLayout.CENTER)
    mode.addActionListener { options() }
    options()
    show.addActionListener { inspect() }
    address.addActionListener { inspect() }
  }

  private fun options() {
    revision++
    inspectedFrame = null
    val image = mode.selectedItem == "Image"
    pixels.isVisible = image
    by.isVisible = image
    rowsField.isVisible = image
    format.isVisible = mode.selectedItem == "Array"
    units.text =
      when (mode.selectedItem) {
        "Memory" -> "Bytes"
        "Disassembly" -> "Instructions"
        "Array" -> "Elements"
        else -> "Width × height"
      }
    address.emptyText.text = if (mode.selectedItem == "Disassembly") "Current instruction or address" else "Address or pointer expression"
    result.setViewportView(null)
  }

  private fun inspect() {
    val token = ++revision
    inspectedFrame = null
    val selected = session.currentStackFrame as? NativeStack.Frame
    if (selected == null || !session.isSuspended) {
      result.setViewportView(JLabel("Pause in a native frame first."))
      return
    }
    val view = mode.selectedItem
    val columns = count.value as Int
    val rows = rowsField.value as Int
    val type = if (view == "Image") pixels.selectedItem.toString() else format.selectedItem.toString()
    val bytes =
      when (view) {
        "Image" ->
          columns *
            rows *
            when (type) {
              "RGB" -> 3
              "RGBA" -> 4
              else -> 1
            }
        "Array" ->
          columns *
            when (type) {
              "int16" -> 2
              "int32",
              "float" -> 4
              "int64",
              "double" -> 8
              else -> 1
            }
        else -> columns
      }
    if (bytes > 4 * 1024 * 1024) {
      result.setViewportView(JLabel("Choose an image of at most 4 MiB."))
      return
    }
    result.setViewportView(JLabel("Reading…"))
    inspectedFrame = selected
    val request =
      selected.address(address.text.trim(), view == "Disassembly").thenCompose { pointer ->
        if (view == "Disassembly") {
          selected.adapter
            .disassemble(
              DisassembleArguments().apply {
                memoryReference = pointer
                instructionCount = columns
                resolveSymbols = true
              },
            )
            .thenApply { response -> response.instructions.joinToString("\n") { "${it.address}  ${it.instruction}" } }
        } else {
          selected.adapter
            .readMemory(
              ReadMemoryArguments().apply {
                memoryReference = pointer
                this.count = bytes
              },
            )
            .thenApply { response ->
              val data = Base64.getDecoder().decode(response.data.orEmpty())
              require(data.isNotEmpty()) { "Cannot read $pointer" }
              if (view == "Memory") hexDump(response.address, data)
              else {
                require(data.size == bytes) { "Only ${data.size} of $bytes bytes were readable." }
                if (view == "Image") image(data, columns, rows, type) else array(data, columns, type)
              }
            }
        }
      }
    request.whenComplete { value, error ->
      SwingUtilities.invokeLater {
        if (revision != token || session.isStopped) return@invokeLater
        val content =
          when {
            selected !== session.currentStackFrame -> JLabel("Frame changed. Choose Show to refresh.")
            error != null -> JLabel(error.cause?.message ?: error.message)
            value is BufferedImage -> JLabel(ImageIcon(value))
            else ->
              JTextArea(value.toString()).apply {
                isEditable = false
                font = Font(Font.MONOSPACED, Font.PLAIN, font.size)
                caretPosition = 0
              }
          }
        result.setViewportView(content)
      }
    }
  }

  companion object {
    private fun hexDump(address: String, data: ByteArray): String {
      val start = address.removePrefix("0x").toULong(16)
      val hex = HexFormat.ofDelimiter(" ")
      return data.indices.step(16).joinToString("\n") { i ->
        val end = minOf(i + 16, data.size)
        val chars = (i until end).map { if (data[it] in 32..126) data[it].toInt().toChar() else '.' }.joinToString("")
        "0x${(start + i.toUInt()).toString(16)}  ${hex.formatHex(data, i, end).padEnd(47)}  $chars"
      }
    }

    fun array(data: ByteArray, count: Int, type: String): String {
      // All Android process ABIs supported by this debugger are little-endian.
      val buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
      return (0 until count).joinToString("\n") { i ->
        val value =
          when (type) {
            "int8" -> buffer.get()
            "int16" -> buffer.short
            "int32" -> buffer.int
            "int64" -> buffer.long
            "float" -> buffer.float
            "double" -> buffer.double
            else -> buffer.get().toInt() and 255
          }
        "[$i]  $value"
      }
    }

    fun image(data: ByteArray, width: Int, height: Int, type: String): BufferedImage {
      val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
      var offset = 0
      fun next() = data[offset++].toInt() and 255
      for (y in 0 until height) for (x in 0 until width) {
        val r = next()
        val g = if (type == "Gray") r else next()
        val b = if (type == "Gray") r else next()
        val a = if (type == "RGBA") next() else 255
        image.setRGB(x, y, (a shl 24) or (r shl 16) or (g shl 8) or b)
      }
      return image
    }
  }
}
