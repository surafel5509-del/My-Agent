package com.myaiphone.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelManifestTest {

    @Test
    fun `published weights name and checksum are the upstream values`() {
        assertEquals("needle3.cact", ModelManifest.FILE_NAME)
        assertEquals(64, ModelManifest.EXPECTED_SHA256.length)
        assertEquals(
            "c9d915eca282ed42d1a09b143b592adb4cc6744ffe2d294adf5cfc5548170c38",
            ModelManifest.EXPECTED_SHA256
        )
    }

    @Test
    fun `sha256 matches a known digest`() {
        // FIPS 180-4 test vector for "abc".
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            ModelManifest.sha256("abc".toByteArray())
        )
    }

    @Test
    fun `checksum comparison rejects anything else`() {
        assertTrue(ModelManifest.isChecksumValid(ModelManifest.EXPECTED_SHA256))
        assertFalse(ModelManifest.isChecksumValid("deadbeef"))
        assertFalse(ModelManifest.isChecksumValid(null))
    }

    @Test
    fun `snapshot text never claims readiness while uninstalled`() {
        assertTrue(ModelSnapshot().describe().contains("not installed"))
        assertTrue(ModelSnapshot(state = ModelState.READY).describe().contains("fully offline"))
    }
}
