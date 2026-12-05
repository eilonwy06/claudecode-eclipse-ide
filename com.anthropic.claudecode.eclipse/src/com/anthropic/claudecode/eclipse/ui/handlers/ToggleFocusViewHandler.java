package com.anthropic.claudecode.eclipse.ui.handlers;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;

import com.anthropic.claudecode.eclipse.ui.ClaudeGuiView;

/**
 * Switches Focus view on or off in the Claude Code view, as the Command menu's Focus view item
 * does.
 *
 * <p>Bound to Ctrl+Alt+F by default (rebindable under Preferences &gt; Keys), scoped to the
 * {@code contexts.guiViewFocus} context like Find in Conversation, so the key does nothing
 * outside the view.
 */
public class ToggleFocusViewHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Object trigger = event.getTrigger();
        ClaudeGuiView.toggleFocusView(trigger instanceof org.eclipse.swt.widgets.Event e ? e.time : -1);
        return null;
    }
}
