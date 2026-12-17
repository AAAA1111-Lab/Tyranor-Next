package com.tyranor.next.core.game.launch

import org.junit.Assert.assertEquals
import org.junit.Test

class KrSdl3OutputTest {
    @Test fun defaultsAndLegacyValuesUseWgpu() {
        for (value in listOf("", "wgpu", "WGPU", "opengl", "gl", "vulkan", "gpu", "other")) {
            assertEquals(KrSdl3Output("wgpu"), KrSdl3Output.resolve(value))
        }
    }

    @Test fun softwareAndAliasesStaySoftware() {
        for (value in listOf("software", " SW ", "Software")) {
            assertEquals(KrSdl3Output("software"), KrSdl3Output.resolve(value))
        }
    }
}
