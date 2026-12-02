package com.anthropic.claudecode.eclipse.ui.handlers;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.runtime.IConfigurationElement;
import org.eclipse.core.runtime.IExecutableExtension;
import org.eclipse.jface.text.ITextSelection;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.handlers.HandlerUtil;
import org.eclipse.ui.texteditor.ITextEditor;

import com.anthropic.claudecode.eclipse.Activator;
import com.anthropic.claudecode.eclipse.editor.EditorParts;

/**
 * "Send Selection to Claude Code" and "Add File to Claude Code": the active editor's selection
 * ({@code @path#L3-9}) or its file ({@code @path}) put into the Claude Code view's composer, not
 * sent. plugin.xml names which after the class: {@code :selection} or {@code :file}. The
 * Claude Terminal's own commands are {@link SendSelectionHandler} and {@link AddFileHandler}.
 */
public class SendEditorToCodeHandler extends AbstractHandler implements IExecutableExtension {

    private boolean selection;

    @Override
    public void setInitializationData(IConfigurationElement config, String propertyName, Object data) {
        selection = "selection".equals(data);
    }

    @Override
    public Object execute(ExecutionEvent event) {
        try {
            IEditorPart editor = HandlerUtil.getActiveEditor(event);
            if (editor == null) return null;
            String filePath = AddFileHandler.filePathOf(editor.getEditorInput());
            if (filePath == null) return null;
            String mention = SendToClaudeText.mentionPath(filePath, SendToClaude.folderFor(event, SendToClaude.Target.CODE));
            String text;
            if (selection) {
                ITextEditor textEditor = EditorParts.textEditorOf(editor);
                if (textEditor == null) return null;
                ISelection selected = textEditor.getSelectionProvider().getSelection();
                if (!(selected instanceof ITextSelection lines) || lines.isEmpty()) return null;
                // ITextSelection lines are 0-based; Claude's #L references are 1-based.
                text = SendToClaudeText.selection(mention, lines.getStartLine() + 1, lines.getEndLine() + 1);
            } else {
                text = "@" + mention;
            }
            SendToClaude.deliver(event, text + " ", SendToClaude.Target.CODE);
        } catch (RuntimeException e) {
            Activator.logError("Failed to send to Claude Code", e);
        }
        return null;
    }
}
