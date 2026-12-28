package com.fahad.offlineagent

import android.app.Application
import androidx.room.Room
import com.fahad.offlineagent.agent.AgentEngine
import com.fahad.offlineagent.agent.AgentTools
import com.fahad.offlineagent.data.AppDatabase
import com.fahad.offlineagent.data.MIGRATION_1_2
import com.fahad.offlineagent.data.MIGRATION_2_3
import com.fahad.offlineagent.data.MIGRATION_3_4
import com.fahad.offlineagent.data.MIGRATION_4_5
import com.fahad.offlineagent.data.MemoryManager
import com.fahad.offlineagent.data.ModelDownloader
import com.fahad.offlineagent.data.ModelStore
import com.fahad.offlineagent.data.SettingsStore

class AgentApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}

/** Manual DI: one engine for the whole process (the model is big, load it once). */
class AppContainer(app: Application) {
    private val db by lazy {
        Room.databaseBuilder(app, AppDatabase::class.java, "agent.db")
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
    }
    val modelStore = ModelStore(app)
    val modelDownloader by lazy { ModelDownloader(app, modelStore) }
    val settingsStore = SettingsStore(app)
    val localSearchManager by lazy { com.fahad.offlineagent.data.LocalSearchManager(db.noteDao(), memory) }
    val agent by lazy {
        AgentEngine(
            context = app,
            store = modelStore,
            tools = AgentTools(app, db.noteDao()),
            settings = settingsStore,
            localSearch = localSearchManager,
        )
    }
    val historyDao by lazy { db.historyDao() }
    val noteDao by lazy { db.noteDao() }
    val memoryDao by lazy { db.memoryDao() }
    val memory by lazy { MemoryManager(memoryDao) }
}
