package com.android.tools.ndk.run.editor

import com.android.tools.idea.execution.common.debug.impl.java.AndroidJavaDebugger

open class HybridAndroidDebugger : NativeAndroidDebugger(AndroidJavaDebugger()) {
  override fun getId() = "Hybrid"

  override fun getDisplayName() = "Dual (Java + Native)"
}
