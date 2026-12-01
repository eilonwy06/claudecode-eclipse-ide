package com.anthropic.claudecode.eclipse.tools;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PartInitException;

import com.anthropic.claudecode.eclipse.editor.UiHelper;
import com.anthropic.claudecode.eclipse.mcp.McpTool;
import com.anthropic.claudecode.eclipse.mcp.McpToolResult;
import com.anthropic.claudecode.eclipse.ui.ClaudeCodeView;
import com.google.gson.JsonObject;

/**
 * Closes the editor tabs of one file, unless it has unsaved changes. A diff is not a file's
 * editor, so it is never closed here: closeAllDiffTabs does that.
 */
public class CloseEditorTool implements McpTool {

    @Override
    public String toolName() {
        return "closeEditor";
    }

    @Override
    public String description() {
        return "Close the editor tab of one file in Eclipse (every tab, when the file is open in more than "
                + "one). The file itself is not touched. A file with unsaved changes is left open: those "
                + "changes are the user's, so ask before saving them with saveDocument. Diff tabs are "
                + "closed with closeAllDiffTabs.";
    }

    @Override
    public JsonObject inputSchema() {
        JsonObject props = new JsonObject();
        props.add("file_path", ToolSupport.prop("string",
                "Absolute path of the file, or its path as getOpenEditors shows it"));
        return ToolSupport.schema(props, "file_path");
    }

    @Override
    public McpToolResult execute(JsonObject params) {
        String path = EditorUtils.requireString(params, "file_path", "filePath");
        McpToolResult result = UiHelper.syncCall(() -> {
            try {
                return close(UiHelper.getActivePage(), path);
            } catch (RuntimeException e) {
                return McpToolResult.error("Failed to close the editor: " + e.getMessage());
            }
        });
        ClaudeCodeView.debug("[closeEditor] " + path + (result.isError() ? ": not closed" : ": closed"));
        return result;
    }

    /** Checks and closes in one go: on the UI thread, nothing can be typed in between. */
    static McpToolResult close(IWorkbenchPage page, String path) {
        List<IEditorReference> tabs = page == null ? List.of() : tabsOf(page, path);
        if (tabs.isEmpty()) {
            return McpToolResult.error(path + " is not open in an editor.");
        }
        if (tabs.stream().anyMatch(IEditorReference::isDirty)) {
            return McpToolResult.error(path + " has unsaved changes, so it was left open. Ask the user whether "
                    + "to save them (saveDocument) before closing it.");
        }
        // By reference: a tab not shown since Eclipse started has no editor to close yet.
        // And true, so that should there be changes after all, Eclipse asks about them
        // where false would discard them.
        if (!page.closeEditors(tabs.toArray(new IEditorReference[0]), true)) {
            return McpToolResult.error(path + " was not closed: Eclipse or the user kept it open.");
        }
        JsonObject result = new JsonObject();
        result.addProperty("filePath", path);
        result.addProperty("closed", tabs.size());
        return McpToolResult.success(result);
    }

    private static List<IEditorReference> tabsOf(IWorkbenchPage page, String path) {
        List<IEditorReference> tabs = new ArrayList<>();
        for (IEditorReference tab : page.getEditorReferences()) {
            try {
                if (EditorUtils.isFile(tab.getEditorInput(), path)) tabs.add(tab);
            } catch (PartInitException | RuntimeException e) {
                // A tab that cannot say what it shows is not known to be this file's.
            }
        }
        return tabs;
    }
}
