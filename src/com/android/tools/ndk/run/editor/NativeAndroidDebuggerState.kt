package com.android.tools.ndk.run.editor

import com.android.tools.idea.execution.common.debug.AndroidDebuggerState
import com.android.tools.idea.run.ValidationError
import com.intellij.execution.Executor
import java.io.File
import org.jdom.Element
import org.jetbrains.android.facet.AndroidFacet

open class NativeAndroidDebuggerState : AndroidDebuggerState() {
  @JvmField var SYMBOL_DIRS = ""
  @JvmField var WORKING_DIR = ""
  @JvmField var SOURCE_ROOT = ""
  private var startup = emptyList<String>()
  private var postAttach = emptyList<String>()

  fun getUserStartupCommands() = startup

  fun setUserStartupCommands(commands: Collection<String>) {
    startup = commands.filter { it.isNotBlank() }
  }

  fun getUserPostAttachCommands() = postAttach

  fun setUserPostAttachCommands(commands: Collection<String>) {
    postAttach = commands.filter { it.isNotBlank() }
  }

  override fun readExternal(element: Element) {
    super.readExternal(element)
    fun commands(name: String) = element.getChildren(name).mapNotNull { it.getAttributeValue("${name}_attr") }
    setUserStartupCommands(commands("startup_commands"))
    setUserPostAttachCommands(commands("post_attach_commands"))
  }

  override fun writeExternal(element: Element) {
    super.writeExternal(element)
    fun write(name: String, commands: List<String>) {
      element.removeChildren(name)
      for (command in commands) element.addContent(Element(name).setAttribute("${name}_attr", command))
    }
    write("startup_commands", startup)
    write("post_attach_commands", postAttach)
  }

  var symbolDirs: List<String>
    get() = SYMBOL_DIRS.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    set(paths) {
      SYMBOL_DIRS = paths.joinToString("\n")
    }

  var workingDir: String
    get() = WORKING_DIR
    set(path) {
      WORKING_DIR = path
    }

  override fun validate(facet: AndroidFacet, executor: Executor?): List<ValidationError> {
    if (WORKING_DIR.isNotBlank() && !File(WORKING_DIR).isDirectory) {
      return listOf(ValidationError.fatal("Choose an existing local LLDB working directory."))
    }
    return super.validate(facet, executor)
  }
}
