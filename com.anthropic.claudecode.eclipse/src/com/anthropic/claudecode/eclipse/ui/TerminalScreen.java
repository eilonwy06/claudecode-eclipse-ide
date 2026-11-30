package com.anthropic.claudecode.eclipse.ui;

import org.eclipse.terminal.control.ITerminalViewControl;
import org.eclipse.terminal.internal.emulator.VT100TerminalControl;
import org.eclipse.terminal.model.ITerminalTextDataReadOnly;

/** Reads what a terminal shows, in the Claude Terminal and in Eclipse's own Terminal view. */
public final class TerminalScreen {

    private TerminalScreen() {}

    /**
     * The last {@code lines} lines the terminal holds, scrollback included, as text; the
     * blank lines below the last one with anything on it are left off. Null when it
     * cannot be read: the control keeps what it shows to itself (no API reaches it), so
     * it is taken from the control's own field, which another version may not have.
     * UI thread only.
     */
    public static String read(ITerminalViewControl control, int lines) {
        if (control == null || control.isDisposed()) return null;
        try {
            java.lang.reflect.Field model = VT100TerminalControl.class.getDeclaredField("fTerminalModel");
            model.setAccessible(true);
            if (!(model.get(control) instanceof ITerminalTextDataReadOnly text)) return null;
            int last = text.getHeight() - 1;
            while (last >= 0 && lineOf(text, last).isEmpty()) last--;
            StringBuilder out = new StringBuilder();
            for (int i = Math.max(0, last - lines + 1); i <= last; i++) {
                out.append(lineOf(text, i)).append('\n');
            }
            return out.toString();
        } catch (ReflectiveOperationException | RuntimeException e) {
            ClaudeCodeView.debug("[terminal] the terminal's text could not be read: " + e);
            return null;
        }
    }

    private static String lineOf(ITerminalTextDataReadOnly text, int line) {
        char[] chars = text.getChars(line);
        if (chars == null) return "";
        // A cell nothing was written to holds a NUL.
        return new String(chars).replace('\0', ' ').stripTrailing();
    }
}
