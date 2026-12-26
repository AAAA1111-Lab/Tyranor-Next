package com.tyranor.next.core.settings

import com.tyranor.next.core.game.storage.GameOverridePartitions
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QlieSettingsTest {
    @Test
    fun serializedDefaultsMatchHostProtocol() {
        val json = QlieSettings.Defaults.toJson()

        assertEquals(6, json.length())
        assertTrue(json.getBoolean("externalSaveRedirect"))
        assertFalse(json.getBoolean("unlockGalleryLogs"))
        assertEquals("", json.getString("pcSystemDataFile"))
        assertTrue(json.getBoolean("audio"))
        assertTrue(json.getBoolean("floatingControls"))
        assertEquals("", json.getString("fontFile"))
    }

    @Test
    fun overridesRoundTripThroughGameStorageAndFollowGlobalPerField() {
        val overrides = JSONObject(
            """{"externalSaveRedirect":false,"unlockGalleryLogs":true,"pcSystemDataFile":"/storage/emulated/0/Saves/SystemData.dat","audio":false,"floatingControls":false,"fontFile":""}""",
        )
        val blob = JSONObject().put(GameOverridePartitions.KEY_QLIE_SETTINGS, overrides)
        val reassembled = GameOverridePartitions.assemble(GameOverridePartitions.split("game", blob, 1L))
        val global = QlieSettings.Defaults.copy(
            floatingControls = true,
            fontFile = "/storage/emulated/0/Fonts/global.ttf",
        )
        val resolved = PerGameSettingsStore.toQlieOverride(reassembled).withFallback(global)

        assertEquals(false, resolved.externalSaveRedirect)
        assertEquals(true, resolved.unlockGalleryLogs)
        assertEquals("/storage/emulated/0/Saves/SystemData.dat", resolved.pcSystemDataFile)
        assertEquals("/storage/emulated/0/Saves/SystemData.dat", resolved.effectivePcSystemDataFile())
        assertEquals(false, resolved.audio)
        assertEquals(false, resolved.floatingControls)
        // Explicit empty string overrides a non-empty global font back to the built-in default font.
        assertEquals("", resolved.fontFile)
        assertEquals(0, QlieSettings().toJson().length())

        // Disabling unlockGalleryLogs suppresses pcSystemDataFile in launch JSON without erasing stored path.
        val suppressed = resolved.copy(unlockGalleryLogs = false)
        assertEquals("", suppressed.effectivePcSystemDataFile())
        assertEquals("", suppressed.toLaunchJson().getString("pcSystemDataFile"))
    }

    @Test
    fun corruptedAndMalformedStoredValuesAreIgnored() {
        assertEquals(QlieSettings(), QlieSettings.fromStoredJson(null))
        assertEquals(QlieSettings(), QlieSettings.fromStoredJson("{broken"))
        val parsed = QlieSettings.fromStoredJson(
            """{"externalSaveRedirect":"yes","unlockGalleryLogs":1,"pcSystemDataFile":42,"audio":"no","floatingControls":false,"fontFile":123}""",
        )
        assertNull(parsed.externalSaveRedirect)
        assertNull(parsed.unlockGalleryLogs)
        assertNull(parsed.pcSystemDataFile)
        assertNull(parsed.audio)
        assertEquals(false, parsed.floatingControls)
        assertNull(parsed.fontFile)
        assertEquals(QlieSettings.Defaults, QlieSettings.fromStoredJson(null).withFallback(QlieSettings.Defaults))
    }

    @Test
    fun normalizePathSanitizesTraversalControlCharsAndLength() {
        assertEquals("", QlieSettings.normalizePath(null))
        assertEquals("", QlieSettings.normalizePath("   "))
        assertEquals("/storage/emulated/0/Fonts/a.otf", QlieSettings.normalizePath("  /storage/emulated/0/Fonts/a.otf  "))
        assertEquals("", QlieSettings.normalizePath("/storage/emulated/0/../secret.ttf"))
        assertEquals("", QlieSettings.normalizePath("/storage/emulated/0/./secret.ttf"))
        assertEquals("", QlieSettings.normalizePath("/storage/emulated/0/a\u0000.ttf"))
        assertEquals("", QlieSettings.normalizePath("/storage/emulated/0/a.ttf\u0000"))
        assertEquals("", QlieSettings.normalizePath("/storage/emulated/0/a\n.ttf"))
        assertEquals("", QlieSettings.normalizePath("/storage/emulated/0/a.ttf\n"))
        assertEquals("", QlieSettings.normalizePath("/data/data/com.tyranor.next/files/a.ttf"))
        assertEquals("", QlieSettings.normalizePath("/storage/emulated/0/Android/data/pkg/a.ttf"))
        assertEquals("", QlieSettings.normalizePath("/storage/emulated/0/Android/obb/pkg/a.ttf"))
        assertEquals("", QlieSettings.normalizePath("/storage/emulated/0"))
        assertEquals("", QlieSettings.normalizePath("/storage/emulated/10"))
        assertEquals("", QlieSettings.normalizePath("/storage/1234-5678"))
        assertEquals("", QlieSettings.normalizePath("/storage/emulated/0/" + "a".repeat(QlieSettings.MAX_PATH_LENGTH)))
    }

    @Test
    fun validatesNativeSystemDataEnvelopeHeader() {
        val valid = ByteArray(28)
        valid[0] = 0x4e
        valid[1] = 0x4d
        valid[2] = 0x32
        valid[3] = 0xfd.toByte()
        val sig = "IMOSYSDATA12".toByteArray(Charsets.US_ASCII)
        System.arraycopy(sig, 0, valid, 12, sig.size)
        assertTrue(QlieSettings.isNativeSystemDataHeader(valid))

        assertFalse(QlieSettings.isNativeSystemDataHeader(ByteArray(27)))
        val badTag = valid.copyOf().also { it[0] = 0x00 }
        assertFalse(QlieSettings.isNativeSystemDataHeader(badTag))
        val badSig = valid.copyOf().also { it[12] = 'X'.code.toByte() }
        assertFalse(QlieSettings.isNativeSystemDataHeader(badSig))
        val crysirror = "CrySirrorQLIEsd\u0000012345678901".toByteArray(Charsets.US_ASCII)
        assertFalse(QlieSettings.isNativeSystemDataHeader(crysirror))
    }
}
