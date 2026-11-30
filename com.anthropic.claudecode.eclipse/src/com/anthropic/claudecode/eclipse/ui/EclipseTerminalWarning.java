package com.anthropic.claudecode.eclipse.ui;

import org.eclipse.jface.preference.IPreferenceStore;

import com.anthropic.claudecode.eclipse.Constants;

/**
 * Whether ticking "Allow Eclipse Terminal control" still shows its warning: until "Don't
 * show this again" is ticked and the warning allowed, and again once the page's defaults
 * have been restored. One per open preference page.
 */
final class EclipseTerminalWarning {

    private final IPreferenceStore store;
    /** The defaults have been restored on the page, and not applied yet. */
    private boolean restored;

    EclipseTerminalWarning(IPreferenceStore store) {
        this.store = store;
    }

    boolean isShown() {
        return restored || !store.getBoolean(Constants.PREF_ECLIPSE_TERMINAL_WARNING_HIDDEN);
    }

    /** The user allowed it. What they chose counts at once, whether the page is applied or not. */
    void allowed(boolean dontShowAgain) {
        if (dontShowAgain) {
            store.setValue(Constants.PREF_ECLIPSE_TERMINAL_WARNING_HIDDEN, true);
            restored = false;
        }
    }

    /** Restore Defaults: the warning is back on this page, and for good once it is applied. */
    void defaultsRestored() {
        restored = true;
    }

    /** The page has been applied. */
    void applied() {
        if (restored) {
            store.setToDefault(Constants.PREF_ECLIPSE_TERMINAL_WARNING_HIDDEN);
            restored = false;
        }
    }
}
