package com.jetbrains.cidr.lang

object OCFileTypeHelpers {
  private val headers = setOf("h", "hh", "hpp", "hxx", "h++", "inl", "ipp", "tpp")

  @JvmStatic fun isHeaderFile(name: String) = name.substringAfterLast('.', "").lowercase() in headers
}
