package org.atlasalign.plugin.analysis.cci;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CciWorkspaceOpenDecisionTest {
    @Test void cancelAndUnsuccessfulSaveKeepOpenGuardClosed() {
        var saves = new AtomicInteger();
        assertFalse(CciWorkspacePanel.shouldProceedWithDirtyOpen(
                CciWorkspacePanel.DirtyOpenChoice.CANCEL, () -> {
                    saves.incrementAndGet();
                    return true;
                }));
        assertEquals(0, saves.get(), "Cancel must not attempt to save or open");

        assertFalse(CciWorkspacePanel.shouldProceedWithDirtyOpen(
                CciWorkspacePanel.DirtyOpenChoice.SAVE_CURRENT, () -> {
                    saves.incrementAndGet();
                    return false;
                }), "a canceled or failed save must prevent opening the replacement");
        assertEquals(1, saves.get());
    }

    @Test void successfulSaveAndExplicitDiscardAllowOpen() {
        var saves = new AtomicInteger();
        assertTrue(CciWorkspacePanel.shouldProceedWithDirtyOpen(
                CciWorkspacePanel.DirtyOpenChoice.SAVE_CURRENT, () -> {
                    saves.incrementAndGet();
                    return true;
                }));
        assertTrue(CciWorkspacePanel.shouldProceedWithDirtyOpen(
                CciWorkspacePanel.DirtyOpenChoice.OPEN_WITHOUT_SAVING, () -> {
                    saves.incrementAndGet();
                    return false;
                }));
        assertEquals(1, saves.get(),
                "explicit discard proceeds without attempting to save");
    }
}
