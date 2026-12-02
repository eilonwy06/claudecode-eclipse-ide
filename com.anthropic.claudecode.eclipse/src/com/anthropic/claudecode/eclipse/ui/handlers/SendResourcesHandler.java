package com.anthropic.claudecode.eclipse.ui.handlers;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.Adapters;
import org.eclipse.core.runtime.IPath;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.ui.handlers.HandlerUtil;

import com.anthropic.claudecode.eclipse.Activator;

/**
 * "Send to Claude Code" in the Project and Package Explorers: the selected files and folders as
 * {@code @}-mentions, put into the Claude Code view's composer, not sent. Adapted, not cast: the
 * Package Explorer hands over Java-model nodes, as for Open Claude Here.
 */
public class SendResourcesHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        try {
            if (!(HandlerUtil.getCurrentSelection(event) instanceof IStructuredSelection selected)) return null;
            String folder = SendToClaude.folderFor(event, SendToClaude.Target.CODE);
            List<String> mentions = new ArrayList<>();
            for (Object element : selected.toList()) {
                IResource resource = Adapters.adapt(element, IResource.class);
                IPath location = resource != null ? resource.getLocation() : null;
                if (location != null) mentions.add(SendToClaudeText.mentionPath(location.toOSString(), folder));
            }
            if (!mentions.isEmpty()) {
                SendToClaude.deliver(event, SendToClaudeText.mentions(mentions) + " ", SendToClaude.Target.CODE);
            }
        } catch (RuntimeException e) {
            Activator.logError("Failed to send to Claude Code", e);
        }
        return null;
    }
}
