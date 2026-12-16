package com.jetbrains.cidr.project.workspace

import com.intellij.openapi.module.Module

fun interface CidrOwnModuleDetector {
  fun isOwnModule(module: Module): Boolean
}
