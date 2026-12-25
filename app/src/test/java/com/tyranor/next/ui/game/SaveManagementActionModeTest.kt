package com.tyranor.next.ui.game

import org.junit.Assert.assertEquals
import org.junit.Test

class SaveManagementActionModeTest {
    @Test
    fun neverEmitsDuplicateSaveManagementAndExternalExitRows() {
        assertEquals(
            SaveManagementActionMode.NONE,
            resolveSaveManagementActionMode(showSaveManagement = false, hasPendingExternalExit = false),
        )
        assertEquals(
            SaveManagementActionMode.SAVE_MANAGEMENT,
            resolveSaveManagementActionMode(showSaveManagement = true, hasPendingExternalExit = false),
        )
        assertEquals(
            SaveManagementActionMode.SAVE_MANAGEMENT_PENDING_EXIT,
            resolveSaveManagementActionMode(showSaveManagement = true, hasPendingExternalExit = true),
        )
        assertEquals(
            SaveManagementActionMode.CONFIRM_EXTERNAL_EXIT_ONLY,
            resolveSaveManagementActionMode(showSaveManagement = false, hasPendingExternalExit = true),
        )
    }
}
