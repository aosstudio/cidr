package com.jetbrains.cidr.lang

enum class CLanguageKind(@JvmField val clangName: String) : OCLanguageKind {
  C("c"),
  CPP("c++"),
  OBJ_C("objective-c"),
  OBJ_CPP("objective-c++");

  override fun isCpp() = this == CPP || this == OBJ_CPP

  override fun isObjC() = this == OBJ_C || this == OBJ_CPP
}
