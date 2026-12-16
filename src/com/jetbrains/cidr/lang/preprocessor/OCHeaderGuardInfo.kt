package com.jetbrains.cidr.lang.preprocessor

import com.jetbrains.cidr.lang.psi.OCDirective

@JvmRecord
data class OCHeaderGuardInfo(val opening: OCDirective) {
  fun getBeginIfndefDirective() = opening
}
