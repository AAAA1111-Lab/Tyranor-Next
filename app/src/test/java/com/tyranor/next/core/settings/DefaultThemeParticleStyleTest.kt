package com.tyranor.next.core.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/** 默认主题粒子样式持久化取值契约：已保存的样式必须按 storedValue 原样还原，未知值安全回退默认。 */
class DefaultThemeParticleStyleTest {

    @Test
    fun storedValues_areStable() {
        assertEquals("rising_bubbles", DefaultThemeParticleStyle.RISING_BUBBLES.storedValue)
        assertEquals("button_waterfall", DefaultThemeParticleStyle.BUTTON_WATERFALL.storedValue)
        assertEquals("snow", DefaultThemeParticleStyle.SNOW.storedValue)
    }

    @Test
    fun storedValues_areUnique() {
        val values = DefaultThemeParticleStyle.entries.map { it.storedValue }
        assertEquals(values.size, values.toSet().size)
    }

    @Test
    fun knownValues_areRestored() {
        DefaultThemeParticleStyle.entries.forEach { style ->
            assertEquals(style, DefaultThemeParticleStyle.fromStored(style.storedValue))
        }
    }

    @Test
    fun unknownOrMissingValue_fallsBackToRisingBubbles() {
        assertEquals(DefaultThemeParticleStyle.RISING_BUBBLES, DefaultThemeParticleStyle.fromStored(null))
        assertEquals(DefaultThemeParticleStyle.RISING_BUBBLES, DefaultThemeParticleStyle.fromStored(""))
        assertEquals(DefaultThemeParticleStyle.RISING_BUBBLES, DefaultThemeParticleStyle.fromStored("meteor"))
    }
}
