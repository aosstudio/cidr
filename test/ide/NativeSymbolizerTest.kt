package org.aosstudio.test

import com.android.tools.nativeSymbolizer.DynamicSymbolSource
import com.android.tools.nativeSymbolizer.SymbolFilesLocator
import com.android.tools.nativeSymbolizer.createNativeSymbolizer
import java.io.File
import kotlin.system.exitProcess

/** Exercise Studio's tool locator, process protocol and source lookup in a temporary installation. */
object NativeSymbolizerTest {
  @JvmStatic
  fun main(args: Array<String>) {
    try {
      verify(args.toList().chunked(4))
    } catch (failure: Throwable) {
      failure.printStackTrace()
      exitProcess(1)
    }
    // Studio 262 stops the symbolizer child but keeps its executor until the IDE exits.
    exitProcess(0)
  }

  private fun verify(cases: List<List<String>>) {
    val source = DynamicSymbolSource()
    for ((arch, directory) in cases) source.add(arch, File(directory))
    val tool = createNativeSymbolizer(SymbolFilesLocator(source))
    try {
      val module = File("/data/app/sample/lib/libsample.so")
      for ((arch, _, address, expected) in cases) {
        val offset = address.toULong(16).toLong()
        val symbol = tool.symbolize(arch, module, offset)
        check(
          symbol != null && symbol.name == expected && File(symbol.sourceFile).name == "symbols.cpp" && symbol.lineNumber > 0,
        ) {
          "Unexpected symbol for $arch at $offset: $symbol"
        }
        println("$arch $symbol")
      }
    } finally {
      tool.stop()
    }
  }
}
