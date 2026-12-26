package com.tyranor.next.core.game.save

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.save.sync.SaveContentHash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipOutputStream
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GameSaveImportUnwrapTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun unwrapsSingleTopLevelDirectory() {
        val extracted = temporaryFolder.newFolder("extracted")
        val wrapper = extracted.resolve("save").apply { mkdirs() }
        wrapper.resolve("global.rpgsave").writeText("a")

        val root = GameSaveManager.unwrapOuterDirs(extracted, EngineType.RPG_MV)
        assertEquals(wrapper.absolutePath, root.absolutePath)
    }

    @Test
    fun keepsRootWhenMultipleTopLevelEntries() {
        val extracted = temporaryFolder.newFolder("extracted")
        extracted.resolve("global.rpgsave").writeText("a")
        extracted.resolve("file1.rpgsave").writeText("b")

        val root = GameSaveManager.unwrapOuterDirs(extracted, EngineType.RPG_MV)
        assertEquals(extracted.absolutePath, root.absolutePath)
    }

    @Test
    fun keepsRootWhenSingleTopLevelEntryIsFile() {
        val extracted = temporaryFolder.newFolder("extracted")
        extracted.resolve("global.rpgsave").writeText("a")

        val root = GameSaveManager.unwrapOuterDirs(extracted, EngineType.RPG_MV)
        assertEquals(extracted.absolutePath, root.absolutePath)
    }

    @Test
    fun keepsEmptyRoot() {
        val extracted = temporaryFolder.newFolder("extracted")
        val root = GameSaveManager.unwrapOuterDirs(extracted, EngineType.RPG_MV)
        assertEquals(extracted.absolutePath, root.absolutePath)
        assertTrue(root.listFiles().isNullOrEmpty())
    }

    @Test
    fun unwrapsMultipleNestedWrapperDirs() {
        // www/save/ 这类多层包装也要剥到内容根
        val extracted = temporaryFolder.newFolder("extracted")
        val inner = extracted.resolve("www/save").apply { mkdirs() }
        inner.resolve("global.rpgsave").writeText("a")

        val root = GameSaveManager.unwrapOuterDirs(extracted, EngineType.RPG_MV)
        assertEquals(inner.absolutePath, root.absolutePath)
    }

    @Test
    fun stopsUnwrappingWhenSiblingPresent() {
        val extracted = temporaryFolder.newFolder("extracted")
        val save = extracted.resolve("save").apply { mkdirs() }
        save.resolve("global.rpgsave").writeText("a")
        extracted.resolve("readme.txt").writeText("x")

        val root = GameSaveManager.unwrapOuterDirs(extracted, EngineType.RPG_MV)
        assertEquals(extracted.absolutePath, root.absolutePath)
    }

    @Test
    fun nonRpgEngineKeepsStructureUnchanged() {
        // 非 RPG 引擎（如 Artemis 顶层 system/）不得剥离，否则文件结构被改写
        val extracted = temporaryFolder.newFolder("extracted")
        val system = extracted.resolve("system").apply { mkdirs() }
        system.resolve("data.xp3").writeText("a")

        val root = GameSaveManager.unwrapOuterDirs(extracted, EngineType.ARTEMIS)
        assertEquals(extracted.absolutePath, root.absolutePath)
    }

    @Test
    fun doesNotUnwrapOriginalDirWrapper() {
        // 导入包仅含 original/（转化留底目录）时绝不下钻：下钻会绕过 excludeFor 对
        // 目录名的过滤，把历史留底当活动存档复制，用旧备份覆盖当前存档
        val extracted = temporaryFolder.newFolder("extracted")
        val original = extracted.resolve("original").apply { mkdirs() }
        original.resolve("global.rpgsave").writeText("STALE")

        val root = GameSaveManager.unwrapOuterDirs(extracted, EngineType.RPG_MV)
        assertEquals(extracted.absolutePath, root.absolutePath)
    }

    @Test
    fun doesNotUnwrapDeletedDirWrapper() {
        // 同上：deleted/（删除归置目录）也不得穿越
        val extracted = temporaryFolder.newFolder("extracted")
        val deleted = extracted.resolve("deleted").apply { mkdirs() }
        deleted.resolve("file1.rpgsave").writeText("REMOVED")

        val root = GameSaveManager.unwrapOuterDirs(extracted, EngineType.RPG_MV)
        assertEquals(extracted.absolutePath, root.absolutePath)
    }

    @Test
    fun unwrapsThroughWrapperAroundOriginalDir() {
        // save/original/ 两层包装：save 是包装目录可下钻，original 是语义目录停下——
        // 语义目录本身不被剥离，其内容也不会被误当活动存档根
        val extracted = temporaryFolder.newFolder("extracted")
        val original = extracted.resolve("save/original").apply { mkdirs() }
        original.resolve("global.rpgsave").writeText("STALE")

        val root = GameSaveManager.unwrapOuterDirs(extracted, EngineType.RPG_MV)
        assertEquals(original.parentFile?.absolutePath, root.absolutePath)
    }

    @Test
    fun unwrapsSingleTopLevelDirectoryForEasyRpg() {
        val extracted = temporaryFolder.newFolder("extracted")
        val wrapper = extracted.resolve("saves").apply { mkdirs() }
        wrapper.resolve("Save01.lsd").writeText("save-1")
        wrapper.resolve("Save02.lsd").writeText("save-2")

        val root = GameSaveManager.unwrapOuterDirs(extracted, EngineType.EASYRPG)
        assertEquals(wrapper.absolutePath, root.absolutePath)
    }

    @Test
    fun unwrapsNestedWrapperDirsForEasyRpg() {
        val extracted = temporaryFolder.newFolder("extracted")
        val inner = extracted.resolve("Ruina/saves").apply { mkdirs() }
        inner.resolve("Save01.lsd").writeText("save-1")

        val root = GameSaveManager.unwrapOuterDirs(extracted, EngineType.EASYRPG)
        assertEquals(inner.absolutePath, root.absolutePath)
    }

    @Test
    fun unwrapsOriginalNamedWrapperForEasyRpg() {
        val extracted = temporaryFolder.newFolder("extracted")
        val original = extracted.resolve("original").apply { mkdirs() }
        original.resolve("Save01.lsd").writeText("save-1")

        val root = GameSaveManager.unwrapOuterDirs(extracted, EngineType.EASYRPG)
        assertEquals(original.absolutePath, root.absolutePath)
    }

    @Test
    fun keepsRootWhenFlatEasyRpgSavesPresent() {
        val extracted = temporaryFolder.newFolder("extracted")
        extracted.resolve("Save01.lsd").writeText("save-1")
        extracted.resolve("Save02.lsd").writeText("save-2")

        val root = GameSaveManager.unwrapOuterDirs(extracted, EngineType.EASYRPG)
        assertEquals(extracted.absolutePath, root.absolutePath)
    }

    @Test
    fun qliePreservesSingleSubdirectoryWithoutSaveDataWrapperForExportRoundTrip() {
        val extracted = temporaryFolder.newFolder("extracted_qlie_roundtrip")
        val profile = extracted.resolve("profile").apply { mkdirs() }
        profile.resolve("slot.dat").writeText("qlie-save")

        val root = GameSaveManager.unwrapOuterDirs(extracted, EngineType.QLIE)
        assertEquals(extracted.absolutePath, root.absolutePath)
    }

    @Test
    fun qlieUnwrapsUpToThreeLevelsEndingAtSaveDataAndPreservesInnerSubdirs() {
        val extractedDirect = temporaryFolder.newFolder("extracted_qlie_direct")
        val directSaveData = extractedDirect.resolve("SaveData").apply { mkdirs() }
        directSaveData.resolve("save01.dat").writeText("a")
        assertEquals(
            directSaveData.absolutePath,
            GameSaveManager.unwrapOuterDirs(extractedDirect, EngineType.QLIE).absolutePath,
        )

        val extractedNested = temporaryFolder.newFolder("extracted_qlie_nested")
        val nestedSaveData = extractedNested.resolve("MyGame/savedata").apply { mkdirs() }
        nestedSaveData.resolve("profile").apply { mkdirs() }.resolve("slot.dat").writeText("b")
        // Stops right after SaveData so profile/slot.dat stays intact.
        assertEquals(
            nestedSaveData.absolutePath,
            GameSaveManager.unwrapOuterDirs(extractedNested, EngineType.QLIE).absolutePath,
        )

        val extractedDouble = temporaryFolder.newFolder("extracted_qlie_double")
        val outerSaveData = extractedDouble.resolve("SaveData").apply { mkdirs() }
        outerSaveData.resolve("SaveData").apply { mkdirs() }.resolve("slot.dat").writeText("c")
        assertEquals(
            outerSaveData.absolutePath,
            GameSaveManager.unwrapOuterDirs(extractedDouble, EngineType.QLIE).absolutePath,
        )

        val extractedTooDeep = temporaryFolder.newFolder("extracted_qlie_deep")
        extractedTooDeep.resolve("a/b/c/SaveData").apply { mkdirs() }.resolve("slot.dat").writeText("d")
        assertEquals(
            extractedTooDeep.absolutePath,
            GameSaveManager.unwrapOuterDirs(extractedTooDeep, EngineType.QLIE).absolutePath,
        )
    }

    @Test
    fun qlieOwnExportRoundTripPreservesNestedSaveDataAndProfilePathsAndMatchesContentHash() {
        // 1. Nested SaveData/slot.dat inside active save root: own export marks entries so re-import does not strip SaveData/.
        val saveRoot = temporaryFolder.newFolder("qlie_nested_savedata_root").canonicalFile
        val nestedSaveData = saveRoot.resolve("SaveData").apply { mkdirs() }
        val nestedFile = nestedSaveData.resolve("slot.dat").apply { writeText("nested-qlie-save") }
        val nestedZip = File(temporaryFolder.root.canonicalFile, "qlie_nested_export.zip")
        ZipOutputStream(FileOutputStream(nestedZip)).use { zip ->
            assertEquals(
                1,
                GameSaveManager.writeZipContents(
                    root = saveRoot,
                    directory = saveRoot,
                    zip = zip,
                    entries = mutableSetOf(),
                    exclude = { false },
                    markTyranorSaveRoot = true,
                ),
            )
        }
        assertEquals(
            SaveContentHash.files(saveRoot, listOf(nestedFile)),
            SaveContentHash.archive(nestedZip),
        )
        val nestedStaging = temporaryFolder.newFolder("qlie_nested_staging").canonicalFile
        val nestedExtracted = nestedZip.inputStream().use { GameSaveManager.extractZipWithMetadata(it, nestedStaging) }
        assertEquals(1, nestedExtracted.fileCount)
        assertTrue(nestedExtracted.preserveRoot)
        val nestedUnwrapped = GameSaveManager.unwrapOuterDirs(
            nestedStaging,
            EngineType.QLIE,
            preserveRoot = nestedExtracted.preserveRoot,
        )
        assertEquals(nestedStaging.absolutePath, nestedUnwrapped.absolutePath)
        assertTrue(File(nestedUnwrapped, "SaveData/slot.dat").isFile)

        // 2. profile/slot.dat round-trip remains intact.
        val profileRoot = temporaryFolder.newFolder("qlie_profile_root").canonicalFile
        profileRoot.resolve("profile").apply { mkdirs() }.resolve("slot.dat").writeText("profile-qlie-save")
        val profileZip = File(temporaryFolder.root.canonicalFile, "qlie_profile_export.zip")
        ZipOutputStream(FileOutputStream(profileZip)).use { zip ->
            assertEquals(
                1,
                GameSaveManager.writeZipContents(
                    root = profileRoot,
                    directory = profileRoot,
                    zip = zip,
                    entries = mutableSetOf(),
                    exclude = { false },
                    markTyranorSaveRoot = true,
                ),
            )
        }
        val profileStaging = temporaryFolder.newFolder("qlie_profile_staging").canonicalFile
        val profileExtracted = profileZip.inputStream().use { GameSaveManager.extractZipWithMetadata(it, profileStaging) }
        assertTrue(profileExtracted.preserveRoot)
        val profileUnwrapped = GameSaveManager.unwrapOuterDirs(
            profileStaging,
            EngineType.QLIE,
            preserveRoot = profileExtracted.preserveRoot,
        )
        assertEquals(profileStaging.absolutePath, profileUnwrapped.absolutePath)
        assertTrue(File(profileUnwrapped, "profile/slot.dat").isFile)

        // 3. Unmarked third-party SaveData/SaveData/slot.dat ZIP still unwraps outer SaveData once.
        val thirdPartyZip = File(temporaryFolder.root, "qlie_third_party.zip")
        val thirdPartySrc = temporaryFolder.newFolder("qlie_third_party_src")
        thirdPartySrc.resolve("SaveData/SaveData").apply { mkdirs() }.resolve("slot.dat").writeText("third-party")
        ZipOutputStream(FileOutputStream(thirdPartyZip)).use { zip ->
            GameSaveManager.writeZipContents(
                root = thirdPartySrc,
                directory = thirdPartySrc,
                zip = zip,
                entries = mutableSetOf(),
                exclude = { false },
                markTyranorSaveRoot = false,
            )
        }
        val thirdPartyStaging = temporaryFolder.newFolder("qlie_third_party_staging")
        val thirdPartyExtracted = thirdPartyZip.inputStream().use { GameSaveManager.extractZipWithMetadata(it, thirdPartyStaging) }
        assertFalse(thirdPartyExtracted.preserveRoot)
        val thirdPartyUnwrapped = GameSaveManager.unwrapOuterDirs(
            thirdPartyStaging,
            EngineType.QLIE,
            preserveRoot = thirdPartyExtracted.preserveRoot,
        )
        assertEquals(File(thirdPartyStaging, "SaveData").absolutePath, thirdPartyUnwrapped.absolutePath)
        assertTrue(File(thirdPartyUnwrapped, "SaveData/slot.dat").isFile)
    }

    @Test
    fun saveRootExtraTlvParserHandlesMultipleBlocksAndMalformedInputs() {
        val valid = GameSaveManager.appendTyranorSaveRootExtra(null)
        assertTrue(GameSaveManager.hasTyranorSaveRootExtra(valid))

        val otherBlock = byteArrayOf(0x55, 0x54, 0x02, 0x00, 0x01, 0x02)
        val combined = GameSaveManager.appendTyranorSaveRootExtra(otherBlock)
        assertTrue(GameSaveManager.hasTyranorSaveRootExtra(combined))

        assertFalse(GameSaveManager.hasTyranorSaveRootExtra(null))
        assertFalse(GameSaveManager.hasTyranorSaveRootExtra(byteArrayOf(0x54, 0x59, 0x08)))
        assertFalse(GameSaveManager.hasTyranorSaveRootExtra(byteArrayOf(0x54, 0x59, 0x20, 0x00, 0x01, 0x02)))
        assertFalse(GameSaveManager.hasTyranorSaveRootExtra(byteArrayOf(0x55, 0x54, 0x00, 0x00)))
    }

    @Test
    fun mixedMarkedAndUnmarkedEntriesDoNotPreserveRoot() {
        val zipBytes = java.io.ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(java.util.zip.ZipEntry("SaveData/slot1.dat").apply {
                    extra = GameSaveManager.appendTyranorSaveRootExtra(null)
                })
                zos.write(byteArrayOf(1))
                zos.closeEntry()
                zos.putNextEntry(java.util.zip.ZipEntry("SaveData/slot2.dat"))
                zos.write(byteArrayOf(2))
                zos.closeEntry()
            }
            baos.toByteArray()
        }
        val dest = temporaryFolder.newFolder("mixed_extract")
        val result = GameSaveManager.extractZipWithMetadata(zipBytes.inputStream(), dest)
        assertEquals(2, result.fileCount)
        assertFalse(result.preserveRoot)
    }
}
