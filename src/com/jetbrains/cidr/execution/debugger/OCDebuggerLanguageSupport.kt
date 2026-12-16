package com.jetbrains.cidr.execution.debugger

import com.intellij.execution.configurations.RunProfile
import com.intellij.xdebugger.evaluation.XDebuggerEditorsProvider

abstract class OCDebuggerLanguageSupport {
  abstract fun createEditor(profile: RunProfile?): XDebuggerEditorsProvider?
}
