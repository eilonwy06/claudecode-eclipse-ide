package com.anthropic.claudecode.eclipse.ui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.eclipse.jface.preference.PreferenceStore;
import org.junit.jupiter.api.Test;

/** Tests for when ticking "Allow Eclipse Terminal control" shows its warning. */
class EclipseTerminalWarningTest {

    private final PreferenceStore store = new PreferenceStore();
    private final EclipseTerminalWarning warning = new EclipseTerminalWarning(store);

    /** The warning as the page opened next would have it. */
    private EclipseTerminalWarning reopened() {
        return new EclipseTerminalWarning(store);
    }

    @Test
    void itIsShownEveryTimeUntilToldNotTo() {
        assertTrue(warning.isShown());
        warning.allowed(false);
        assertTrue(warning.isShown());
        assertTrue(reopened().isShown());
    }

    @Test
    void dontShowThisAgainCountsAtOnceWithoutApply() {
        warning.allowed(true);
        assertFalse(warning.isShown());
        assertFalse(reopened().isShown());
    }

    @Test
    void restoringTheDefaultsAndApplyingBringsItBack() {
        warning.allowed(true);
        warning.defaultsRestored();
        warning.applied();
        assertTrue(warning.isShown());
        assertTrue(reopened().isShown());
    }

    @Test
    void restoredDefaultsShowItOnThePageButAreKeptOnlyWhenApplied() {
        warning.allowed(true);
        warning.defaultsRestored();
        assertTrue(warning.isShown());
        assertFalse(reopened().isShown());
    }

    @Test
    void dontShowThisAgainAfterRestoringTheDefaultsIsWhatCounts() {
        warning.defaultsRestored();
        warning.allowed(true);
        warning.applied();
        assertFalse(warning.isShown());
        assertFalse(reopened().isShown());
    }

    @Test
    void applyingWithoutRestoringTheDefaultsChangesNothing() {
        warning.allowed(true);
        warning.applied();
        assertFalse(reopened().isShown());
    }
}
