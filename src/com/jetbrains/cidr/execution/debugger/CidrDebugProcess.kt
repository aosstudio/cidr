package com.jetbrains.cidr.execution.debugger

import com.intellij.xdebugger.XDebugProcess
import com.intellij.xdebugger.XDebugSession

abstract class CidrDebugProcess protected constructor(session: XDebugSession) : XDebugProcess(session)
