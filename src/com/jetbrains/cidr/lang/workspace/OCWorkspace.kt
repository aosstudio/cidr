package com.jetbrains.cidr.lang.workspace

import com.android.tools.ndk.Compilation
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project

interface OCWorkspace : Disposable {
  companion object {
    @JvmStatic fun getInstance(project: Project): OCWorkspace = project.getService(Impl::class.java)
  }

  val modificationTrackers: OCWorkspaceModificationTrackers

  fun getConfigurations(client: String): List<OCResolveConfiguration>

  fun compilations(): List<Compilation>

  fun getModifiableModel(client: String, clear: Boolean): ModifiableModel

  interface ModifiableModel : Disposable {
    fun setClientVersion(value: Int)

    fun addConfiguration(id: String, name: String, variant: OCVariant?): OCResolveConfiguration.ModifiableModel

    fun preCommit()

    fun commit(): Boolean
  }

  @Service(Service.Level.PROJECT)
  class Impl(private val project: Project) : OCWorkspace {
    private data class Client(val version: Int, val configurations: Map<String, OCResolveConfiguration.Snapshot>)

    override val modificationTrackers = OCWorkspaceModificationTrackersImpl(project)
    private val clients = linkedMapOf<String, Client>()
    @Volatile private var active = emptyList<Compilation>()

    override fun dispose() {
      clients.clear()
      active = emptyList()
    }

    override fun getConfigurations(client: String): List<OCResolveConfiguration> =
      clients[client]?.let { java.util.List.copyOf(it.configurations.values) }.orEmpty()

    override fun compilations() = active

    override fun getModifiableModel(client: String, clear: Boolean): ModifiableModel = Update(client, clear)

    private inner class Update(private val client: String, private val clear: Boolean) : ModifiableModel {
      private val changes = linkedMapOf<String, OCResolveConfiguration.Builder>()
      private var version = 0
      private var closed = false

      override fun setClientVersion(value: Int) {
        version = value
      }

      override fun addConfiguration(
        id: String,
        name: String,
        variant: OCVariant?,
      ): OCResolveConfiguration.ModifiableModel = OCResolveConfiguration.Builder(project, name).also { changes[id] = it }

      override fun preCommit() {
        ApplicationManager.getApplication().assertIsNonDispatchThread()
        changes.values.forEach { it.prepare() }
      }

      override fun commit(): Boolean {
        ApplicationManager.getApplication().assertWriteAccessAllowed()
        check(!closed) { "Workspace update already closed" }
        closed = true
        val previous = clients[client]
        val next = buildMap {
          if (!clear && previous != null) putAll(previous.configurations)
          changes.forEach { (id, model) -> put(id, model.freeze()) }
        }
        val snapshot = Client(version, next)
        if (snapshot == previous) return false
        clients[client] = snapshot
        active = buildList {
          for (data in clients.values) {
            for (config in data.configurations.values) {
              if (config.compilation.commands.isNotEmpty()) add(config.compilation)
            }
          }
        }
        modificationTrackers.fireWorkspaceChanged(OCWorkspaceEventImpl(true, true, true, previous?.version != version))
        return true
      }

      override fun dispose() {
        closed = true
        changes.clear()
      }
    }
  }
}
