package com.jetbrains.cidr.lang.toolchains

class CidrCompilerSwitches(arguments: List<String>) {
  enum class Format {
    RAW,
  }

  private val arguments = java.util.List.copyOf(arguments)

  fun arguments(): List<String> = arguments

  fun getList(format: Format): List<String> = arguments

  override fun equals(other: Any?) = other is CidrCompilerSwitches && arguments == other.arguments

  override fun hashCode() = arguments.hashCode()

  override fun toString() = "CidrCompilerSwitches[arguments=$arguments]"
}
