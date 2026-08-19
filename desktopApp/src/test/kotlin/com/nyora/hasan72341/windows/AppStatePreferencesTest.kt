package com.nyora.windows

import com.nyora.hasan72341.shared.NyoraFacade
import com.nyora.hasan72341.shared.data.JsonStore
import com.nyora.hasan72341.shared.extension.JvmExtensionRuntime
import com.nyora.hasan72341.shared.repository.JsonLibraryRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

class AppStatePreferencesTest {
    @Test
    fun restoresPersistedDataDrivenCatalogueUrlDuringInitialization() = runBlocking {
        val originalHome = System.getProperty("user.home")
        val originalOsName = System.getProperty("os.name")
        val temporaryHome = Files.createTempDirectory("nyora-windows-prefs-test-")
        val expectedUrl = "https://catalogue.example/restored.json"
        val preferencesDir = temporaryHome.resolve("Library/Application Support/Nyora")
        preferencesDir.createDirectories()
        preferencesDir.resolve("appPrefs.json").writeText(
            """{"dataDrivenCatalogueUrl":"$expectedUrl"}""",
        )
        System.setProperty("user.home", temporaryHome.toString())
        System.setProperty("os.name", "Mac OS X")

        var state: AppState? = null
        try {
            val facade = NyoraFacade(
                repository = JsonLibraryRepository(JsonStore(temporaryHome.resolve("library.json"))),
                runtime = JvmExtensionRuntime(),
            )
            state = AppState(facade, "http://127.0.0.1:1")

            assertEquals(expectedUrl, state.dataDrivenCatalogueUrl)
        } finally {
            state?.scope?.coroutineContext?.get(Job)?.cancelAndJoin()
            if (originalHome == null) System.clearProperty("user.home")
            else System.setProperty("user.home", originalHome)
            if (originalOsName == null) System.clearProperty("os.name")
            else System.setProperty("os.name", originalOsName)
            temporaryHome.toFile().deleteRecursively()
        }
    }
}
