package com.anthropic.claudecode.eclipse.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IURIEditorInput;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PartInitException;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import com.anthropic.claudecode.eclipse.mcp.McpToolResult;

/**
 * Tests for the closeEditor tool: which tabs a path names, and that one with unsaved changes
 * is never closed. The page, its tabs and their inputs are {@link Proxy} fakes, so the tests
 * run without a workbench.
 */
class CloseEditorToolTest {

    private static final Path NOTES = Path.of("some folder", "notes.md").toAbsolutePath();
    private static final Path OTHER = Path.of("some folder", "other.md").toAbsolutePath();

    /** The tabs of a page, recording the ones it is asked to close. */
    private static final class Page {
        final List<IEditorReference> tabs = new ArrayList<>();
        final List<IEditorReference> closed = new ArrayList<>();
        boolean askedToSave;
        boolean closes = true;

        IEditorReference tab(IEditorInput input, boolean dirty) {
            // getEditor answers null: a tab not shown since Eclipse started has no editor yet.
            IEditorReference tab = fake(IEditorReference.class, Map.of(
                    "getEditorInput", args -> input,
                    "isDirty", args -> dirty));
            tabs.add(tab);
            return tab;
        }

        IWorkbenchPage page() {
            return fake(IWorkbenchPage.class, Map.of(
                    "getEditorReferences", args -> tabs.toArray(new IEditorReference[0]),
                    "closeEditors", args -> {
                        closed.addAll(List.of((IEditorReference[]) args[0]));
                        askedToSave = (Boolean) args[1];
                        return closes;
                    }));
        }

        McpToolResult close(String path) {
            return CloseEditorTool.close(page(), path);
        }
    }

    private static <T> T fake(Class<T> type, Map<String, Function<Object[], Object>> answers) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type },
                (self, method, args) -> {
                    switch (method.getName()) {
                        case "equals": return self == args[0];
                        case "hashCode": return System.identityHashCode(self);
                        case "toString": return "fake " + type.getSimpleName();
                        default:
                            Function<Object[], Object> answer = answers.get(method.getName());
                            return answer == null ? null : answer.apply(args);
                    }
                }));
    }

    private static IEditorInput uriInput(URI uri) {
        return fake(IURIEditorInput.class, Map.of("getURI", args -> uri));
    }

    private static IEditorInput file(Path path) {
        return uriInput(path.toUri());
    }

    private static String text(McpToolResult result) {
        return result.toJson().toString();
    }

    private static void assertRefused(McpToolResult result, String reason) {
        assertTrue(result.isError(), text(result));
        assertTrue(text(result).contains(reason), text(result));
    }

    @Test
    void onlyTheNamedFilesTabIsClosed() {
        Page page = new Page();
        page.tab(file(OTHER), false);
        IEditorReference notes = page.tab(file(NOTES), false);

        McpToolResult result = page.close(NOTES.toString());

        assertFalse(result.isError(), text(result));
        assertEquals(List.of(notes), page.closed);
    }

    @Test
    void everyTabOfTheFileIsClosed() {
        Page page = new Page();
        IEditorReference first = page.tab(file(NOTES), false);
        IEditorReference second = page.tab(file(NOTES), false);

        page.close(NOTES.toString());

        assertEquals(List.of(first, second), page.closed);
    }

    @Test
    void aFileWithUnsavedChangesIsLeftOpen() {
        Page page = new Page();
        page.tab(file(NOTES), true);

        assertRefused(page.close(NOTES.toString()), "unsaved changes");
        assertEquals(List.of(), page.closed);
    }

    @Test
    void oneTabWithUnsavedChangesKeepsAllOfTheFilesTabsOpen() {
        Page page = new Page();
        page.tab(file(NOTES), false);
        page.tab(file(NOTES), true);

        assertRefused(page.close(NOTES.toString()), "unsaved changes");
        assertEquals(List.of(), page.closed);
    }

    @Test
    void anotherFilesUnsavedChangesDoNotMatter() {
        Page page = new Page();
        page.tab(file(OTHER), true);
        IEditorReference notes = page.tab(file(NOTES), false);

        page.close(NOTES.toString());

        assertEquals(List.of(notes), page.closed);
    }

    @Test
    void changesMadeUnnoticedAreAskedAboutNotDiscarded() {
        Page page = new Page();
        page.tab(file(NOTES), false);

        page.close(NOTES.toString());

        assertTrue(page.askedToSave);
    }

    @Test
    void aCloseThatIsCancelledIsNotReportedAsDone() {
        Page page = new Page();
        page.tab(file(NOTES), false);
        page.closes = false;

        assertRefused(page.close(NOTES.toString()), "was not closed");
    }

    @Test
    void aFileThatIsNotOpenIsSaidToBeSo() {
        Page page = new Page();
        page.tab(file(OTHER), false);

        assertRefused(page.close(NOTES.toString()), "not open");
        assertEquals(List.of(), page.closed);
    }

    @Test
    void noPageHasNoFileOpen() {
        assertRefused(CloseEditorTool.close(null, NOTES.toString()), "not open");
    }

    @Test
    void aTabThatIsNotAFileOrCannotSayIsPassedOver() {
        Page page = new Page();
        page.tab(fake(IEditorInput.class, Map.of()), false);
        page.tabs.add(brokenTab());
        IEditorReference notes = page.tab(file(NOTES), false);

        page.close(NOTES.toString());

        assertEquals(List.of(notes), page.closed);
    }

    private static IEditorReference brokenTab() {
        return (IEditorReference) Proxy.newProxyInstance(IEditorReference.class.getClassLoader(),
                new Class<?>[] { IEditorReference.class }, (self, method, args) -> {
                    if (method.getName().equals("getEditorInput")) throw new PartInitException("cannot be restored");
                    return method.getName().equals("isDirty") ? Boolean.FALSE : null;
                });
    }

    // ---- which file an editor is on (shared with checkDocumentDirty and saveDocument) ----

    @Test
    void aFileOutsideTheWorkspaceIsFoundByItsDiskPath() {
        assertTrue(EditorUtils.isFile(file(NOTES), NOTES.toString()));
        assertFalse(EditorUtils.isFile(file(NOTES), OTHER.toString()));
    }

    @Test
    void aPathIsFoundAsGetOpenEditorsReportsIt() {
        IEditorInput input = file(NOTES);
        assertTrue(EditorUtils.isFile(input, EditorUtils.getFilePath(input)));
    }

    @Test
    void dotsInAPathAreResolved() {
        String dotted = NOTES.getParent() + File.separator + "x" + File.separator + ".." + File.separator + "notes.md";
        assertTrue(EditorUtils.isFile(file(NOTES), dotted));
    }

    @Test
    void onWindowsCaseAndSlashesDoNotMatter() {
        Assumptions.assumeTrue(File.separatorChar == '\\');
        IEditorInput input = uriInput(URI.create("file:/C:/Some%20Folder/Notes.md"));
        for (String path : List.of("C:\\Some Folder\\Notes.md", "c:/some folder/notes.md", "/C:/Some Folder/Notes.md")) {
            assertTrue(EditorUtils.isFile(input, path), path);
        }
    }

    @Test
    void onWindowsAFileOnAServerIsNotTheOneOfThatPathOnThisDisk() {
        Assumptions.assumeTrue(File.separatorChar == '\\');
        IEditorInput input = uriInput(URI.create("file://server/share/notes.md"));
        assertTrue(EditorUtils.isFile(input, "\\\\server\\share\\notes.md"));
        assertFalse(EditorUtils.isFile(input, Path.of("/share/notes.md").toAbsolutePath().toString()));
    }

    @Test
    void aFileOfAnotherFileSystemIsOnlyFoundAsItIsReported() {
        IEditorInput input = uriInput(URI.create("sftp://host/home/me/notes.md"));
        assertTrue(EditorUtils.isFile(input, EditorUtils.getFilePath(input)));
        assertFalse(EditorUtils.isFile(input, "/home/me/../me/notes.md"));
    }

    @Test
    void whatIsNoPathIsNoFile() {
        assertFalse(EditorUtils.isFile(file(NOTES), "semanticfs:/E10/demo.abap"));
        assertFalse(EditorUtils.isFile(file(NOTES), "bad\0path"));
        assertFalse(EditorUtils.isFile(fake(IEditorInput.class, Map.of()), NOTES.toString()));
        assertFalse(EditorUtils.isFile(null, NOTES.toString()));
    }
}
