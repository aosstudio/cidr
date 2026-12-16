package com.jetbrains.cidr.lang

interface OCLanguageKind {
  fun isCpp(): Boolean

  fun isObjC(): Boolean
}
