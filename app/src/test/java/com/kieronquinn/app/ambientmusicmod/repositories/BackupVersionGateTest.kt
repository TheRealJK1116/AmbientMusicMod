package com.kieronquinn.app.ambientmusicmod.repositories

import com.google.gson.Gson
import com.kieronquinn.app.ambientmusicmod.model.backup.Backup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the backup restore version gate ([isBackupVersionCompatible]) and the
 * Gson mapping of the `version` field it reads.
 */
class BackupVersionGateTest {

    private val gson = Gson()

    @Test
    fun currentSchemaVersionIsAccepted() {
        assertTrue(isBackupVersionCompatible(Backup.VERSION))
        assertTrue(isBackupVersionCompatible(1))
    }

    @Test
    fun olderOrNewerSchemaVersionsAreRejected() {
        assertFalse(isBackupVersionCompatible(0))
        assertFalse(isBackupVersionCompatible(2))
        assertFalse(isBackupVersionCompatible(Int.MAX_VALUE))
    }

    @Test
    fun gsonMapsTheVersionFieldUsedByTheGate() {
        val current = gson.fromJson("""{"version":1}""", Backup::class.java)
        assertTrue(isBackupVersionCompatible(current.version))

        val future = gson.fromJson("""{"version":99}""", Backup::class.java)
        assertFalse(isBackupVersionCompatible(future.version))
    }

    @Test
    fun backupConstantIsPinnedToSchemaVersionOne() {
        // If the schema is ever bumped, restoreBackup must migrate older files —
        // this pins the gate to the documented contract.
        assertEquals(1, Backup.VERSION)
    }
}
