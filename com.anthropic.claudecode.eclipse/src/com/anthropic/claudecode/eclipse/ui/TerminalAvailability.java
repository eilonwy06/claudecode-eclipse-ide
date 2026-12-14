package com.anthropic.claudecode.eclipse.ui;

import com.anthropic.claudecode.eclipse.tools.ToolSupport;

/**
 * Whether the Claude Terminal can run: it is built on the Platform terminal bundles, which
 * this plug-in requires as optional because Eclipse before 2025-09 does not ship them. Without
 * them the Claude Code view still works, and everything that would open the Claude Terminal is
 * hidden ({@link DebugModeSourceProvider#TERMINAL_VARIABLE}) or checks this first.
 *
 * <p>Asks without touching {@link ClaudeCliView}, whose code links the terminal classes.
 */
public final class TerminalAvailability {

    private static final boolean AVAILABLE = ToolSupport.installed("org.eclipse.terminal.control")
            && ToolSupport.installed("org.eclipse.terminal.connector.process")
            && ToolSupport.installed("org.eclipse.terminal.connector.local");

    private TerminalAvailability() {
    }

    public static boolean isAvailable() {
        return AVAILABLE;
    }
}
