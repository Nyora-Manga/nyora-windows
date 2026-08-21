package com.nyora.windows

import com.nyora.windows.bridge.BackupRestoreMode
import com.nyora.windows.bridge.BackupRestorePlanDto
import com.nyora.windows.bridge.BackupRestoreResultDto
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BackupRestoreSessionTest {
    @Test
    fun portableBackupNamesUseNyorabkInsteadOfJson() {
        assertEquals("C:/tmp/nyora-backup.nyorabk", withNyoraBackupExtension("C:/tmp/nyora-backup"))
        assertEquals("C:/tmp/archive.NYORABK", withNyoraBackupExtension("C:/tmp/archive.NYORABK"))
    }

    @Test
    fun previewDefaultsToMergeAndMustFinishBeforeApply() = runBlocking {
        val archive = byteArrayOf(0x50, 0x4b, 0x80.toByte(), 0xff.toByte())
        val events = mutableListOf<String>()
        val session = session(archive, events)

        assertFailsWith<IllegalStateException> { session.apply() }
        val plan = session.preview("C:/tmp/library.nyorabk")
        val result = session.apply()

        assertEquals(BackupRestoreMode.Merge, session.mode)
        assertEquals(BackupRestoreMode.Merge, plan.mode)
        assertEquals(BackupRestoreMode.Merge, result.plan.mode)
        assertEquals(listOf("read", "plan:merge", "apply:merge"), events)
    }

    @Test
    fun explicitReplaceReplansBufferedArchiveBeforeApply() = runBlocking {
        val archive = byteArrayOf(0x50, 0x4b, 0x80.toByte(), 0xff.toByte())
        val events = mutableListOf<String>()
        val session = session(archive, events)

        session.preview("C:/tmp/library.nyorabk")
        val replacePlan = session.changeMode(BackupRestoreMode.Replace)
        session.apply()

        assertEquals(BackupRestoreMode.Replace, replacePlan.mode)
        assertEquals(listOf("read", "plan:merge", "plan:replace", "apply:replace"), events)
    }

    @Test
    fun nonPortableExtensionIsRejectedBeforeReading() = runBlocking {
        val events = mutableListOf<String>()
        val session = session(byteArrayOf(1), events)

        val error = assertFailsWith<IllegalArgumentException> {
            session.preview("C:/tmp/legacy.json")
        }

        assertEquals("Choose a .nyorabk backup file.", error.message)
        assertEquals(emptyList(), events)
    }

    private fun session(archive: ByteArray, events: MutableList<String>) = BackupRestoreSession(
        readBackup = {
            events += "read"
            archive.copyOf()
        },
        planBackup = { bytes, mode ->
            assertContentEquals(archive, bytes)
            events += "plan:${mode.queryValue}"
            plan(mode)
        },
        applyBackup = { bytes, mode ->
            assertContentEquals(archive, bytes)
            events += "apply:${mode.queryValue}"
            BackupRestoreResultDto(plan = plan(mode), applied = mapOf("favourites" to 2))
        },
    )

    private fun plan(mode: BackupRestoreMode) = BackupRestorePlanDto(
        mode = mode,
        archiveId = "12345678-1234-1234-1234-123456789abc",
        createdAt = "2026-08-21T12:00:00Z",
        platform = "windows",
    )
}
