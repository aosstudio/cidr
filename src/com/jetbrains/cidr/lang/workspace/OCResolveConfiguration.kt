package com.jetbrains.cidr.lang.workspace

import com.android.tools.ndk.Compilation
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtilCore
import com.jetbrains.cidr.lang.CLanguageKind
import com.jetbrains.cidr.lang.OCLanguageKind
import com.jetbrains.cidr.lang.workspace.OCCompilerSettings.Settings
import java.nio.file.Path
import java.util.Collections
import java.util.EnumMap

interface OCResolveConfiguration {
  fun getCompilerSettings(language: OCLanguageKind, url: String): OCCompilerSettings?

  interface ModifiableModel {
    fun getLanguageCompilerSettings(language: OCLanguageKind): OCCompilerSettings.ModifiableModel

    fun addSource(url: String, language: OCLanguageKind): OCCompilerSettings.ModifiableModel
  }

  @JvmRecord
  data class Snapshot(
    val name: String,
    val defaults: Map<CLanguageKind, Settings>,
    val sources: Map<Path, Settings>,
    val compilation: Compilation,
  ) : OCResolveConfiguration {
    override fun getCompilerSettings(language: OCLanguageKind, url: String): OCCompilerSettings? {
      val file = sources[Path.of(VfsUtilCore.urlToPath(url)).normalize()]
      return file?.takeIf { it.language == language } ?: defaults[language]
    }
  }

  class Builder(private val project: Project, private val name: String) : ModifiableModel {
    private val languages = EnumMap<CLanguageKind, OCCompilerSettings.Builder>(CLanguageKind::class.java)
    private val files = linkedMapOf<Path, OCCompilerSettings.Builder>()
    private lateinit var defaults: Map<CLanguageKind, Settings>
    private lateinit var sources: Map<Path, Settings>
    private lateinit var compilation: Compilation

    override fun getLanguageCompilerSettings(language: OCLanguageKind): OCCompilerSettings.ModifiableModel =
      languages.getOrPut(language as CLanguageKind) { OCCompilerSettings.Builder(language) }

    override fun addSource(url: String, language: OCLanguageKind): OCCompilerSettings.ModifiableModel {
      val settings = OCCompilerSettings.Builder(language as CLanguageKind)
      files[Path.of(VfsUtilCore.urlToPath(url)).normalize()] = settings
      return settings
    }

    fun prepare() {
      defaults = buildMap { languages.mapValuesTo(this) { (_, settings) -> settings.freeze(null) } }
      sources = buildMap {
        files.mapValuesTo(this) { (_, settings) -> settings.freeze(defaults[settings.language]) }
      }
      setIncludes(emptyMap())
    }

    fun trusted() = TrustedProjects.isProjectTrusted(project)

    fun settings(): Set<Settings> = defaults.values.toSet() + sources.values

    fun setIncludes(includes: Map<Settings, List<Path>>) {
      val flags = mutableMapOf<Settings, List<String>>()
      val commands = sources.map { (file, settings) ->
        val args =
          flags.getOrPut(settings) {
            buildList {
              addAll(settings.switches.arguments())
              add("-x")
              add(settings.language.clangName)
              for (path in includes[settings].orEmpty()) {
                add("-isystem")
                add(path.toString())
              }
            }
          }
        Compilation.Command(settings.directory, file, settings.executable, args)
      }
      compilation = Compilation(Collections.unmodifiableList(commands), sources.keys, emptySet())
    }

    fun freeze() = Snapshot(name, defaults, sources, compilation)
  }
}
