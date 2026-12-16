package com.android.tools.ndk.debug

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.xdebugger.breakpoints.XBreakpointProperties
import com.intellij.xdebugger.breakpoints.XLineBreakpointType
import com.jetbrains.cidr.lang.OCFileType

class NativeBreakpointType :
  XLineBreakpointType<XBreakpointProperties<*>>(
    "android-native-line",
    "Android C/C++ Line Breakpoints",
  ) {
  override fun canPutAt(file: VirtualFile, line: Int, project: Project) = file.fileType == OCFileType

  override fun createBreakpointProperties(file: VirtualFile, line: Int): XBreakpointProperties<*>? = null
}
