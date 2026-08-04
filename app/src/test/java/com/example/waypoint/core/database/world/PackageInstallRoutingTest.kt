package com.example.waypoint.core.database.world

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageInstallRoutingTest {
    @Test fun missingOrLegacyInvalidDatabaseUsesAtomicPackageInstaller() {
        assertTrue(WorldDatabaseStartup.DatabaseMissing.requiresAtomicPackageInstall())
        val invalid = WorldDatabaseStartup.ExistingDatabaseInvalid("legacy v0.1.0")
        assertTrue(invalid.requiresAtomicPackageInstall())
        assertEquals("legacy v0.1.0", invalid.packageInstallError())
    }

    @Test fun readyAndActiveValidationStatesDoNotReopenPackageInstaller() {
        assertFalse(WorldDatabaseStartup.Validating.requiresAtomicPackageInstall())
        assertFalse(WorldDatabaseStartup.Ready(WorldDatabaseDiagnostics(null, 0, emptyMap(), 0, "test")).requiresAtomicPackageInstall())
    }
}