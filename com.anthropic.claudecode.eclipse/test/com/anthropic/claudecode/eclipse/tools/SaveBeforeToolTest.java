package com.anthropic.claudecode.eclipse.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IURIEditorInput;
import org.eclipse.ui.IWorkbenchPage;
import org.junit.jupiter.api.Test;

import com.anthropic.claudecode.eclipse.tools.SaveBeforeTool.Check;

/**
 * Tests for saving a file before Claude Code reads, edits or writes it: which editors are saved,
 * which are left alone, and that a save that could not start in time never runs later. Pages,
 * tabs and editors are {@link Proxy} fakes, so the tests run without a workbench.
 */
class SaveBeforeToolTest {

    private static final Path WORK = Path.of("work").toAbsolutePath().normalize();
    private static final Path NOTES = WORK.resolve("notes.md");
    private static final Path OTHER = WORK.resolve("other.md");
    /** A file outside the workspace, which is opened through its URI. */
    private static final Path OUTSIDE = Path.of("elsewhere", "a.txt").toAbsolutePath().normalize();

    /** One document, shared by every editor showing it: saving one saves them all. */
    private static final class Doc {
        boolean dirty;
        int saves;

        Doc(boolean dirty) {
            this.dirty = dirty;
        }
    }

    /** A page's tabs, each an editor on one document. */
    private static final class Page {
        final List<IEditorReference> tabs = new ArrayList<>();
        final List<IEditorPart> editors = new ArrayList<>();
        int restored;

        IEditorPart tab(Path path, Doc doc) {
            IEditorInput input = fake(IURIEditorInput.class, Map.of("getURI", args -> path.toUri()));
            IEditorPart editor = fake(IEditorPart.class, Map.of(
                    "isDirty", args -> doc.dirty,
                    "getEditorInput", args -> input,
                    "doSave", args -> {
                        doc.saves++;
                        doc.dirty = false;
                        return null;
                    }));
            editors.add(editor);
            tabs.add(fake(IEditorReference.class, Map.of(
                    "isDirty", args -> doc.dirty,
                    "getEditorInput", args -> input,
                    "getEditor", args -> editor)));
            return editor;
        }

        /** A tab not shown since Eclipse started: it has no editor yet. */
        void unopenedTab(Path path, Doc doc) {
            IEditorInput input = fake(IURIEditorInput.class, Map.of("getURI", args -> path.toUri()));
            tabs.add(fake(IEditorReference.class, Map.of(
                    "isDirty", args -> doc.dirty,
                    "getEditorInput", args -> input,
                    "getEditor", args -> {
                        if (Boolean.TRUE.equals(args[0])) restored++;
                        return null;
                    })));
        }

        IWorkbenchPage page() {
            return fake(IWorkbenchPage.class,
                    Map.of("getEditorReferences", args -> tabs.toArray(new IEditorReference[0])));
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
                            if (answer != null) return answer.apply(args);
                            return method.getReturnType() == boolean.class ? false : null;
                    }
                }));
    }

    private static String save(Path path, Page... pages) {
        List<IWorkbenchPage> all = new ArrayList<>();
        for (Page page : pages) all.add(page.page());
        return SaveBeforeTool.saveIn(all, path.toString(), editor -> Check.SAVE);
    }

    @Test
    void aFileWithUnsavedChangesIsSaved() {
        Page page = new Page();
        Doc notes = new Doc(true);
        page.tab(NOTES, notes);

        assertEquals("saved", save(NOTES, page));
        assertEquals(1, notes.saves);
    }

    @Test
    void aFileWithNothingUnsavedIsLeftAsItIs() {
        Page page = new Page();
        Doc notes = new Doc(false);
        page.tab(NOTES, notes);

        assertEquals("nothing to save", save(NOTES, page));
        assertEquals(0, notes.saves);
    }

    @Test
    void onlyTheNamedFileIsSaved() {
        Page page = new Page();
        Doc other = new Doc(true);
        page.tab(OTHER, other);

        assertEquals("nothing to save", save(NOTES, page));
        assertEquals(0, other.saves);
    }

    @Test
    void aDocumentShownInSeveralEditorsAndWindowsIsSavedOnce() {
        Page first = new Page();
        Page second = new Page();
        Doc notes = new Doc(true);
        first.tab(NOTES, notes);
        first.tab(NOTES, notes);
        second.tab(NOTES, notes);

        assertEquals("saved", save(NOTES, first, second));
        assertEquals(1, notes.saves);
    }

    @Test
    void aFileOutsideTheWorkspaceIsSavedToo() {
        Page page = new Page();
        Doc outside = new Doc(true);
        page.tab(OUTSIDE, outside);

        assertEquals("saved", save(OUTSIDE, page));
        assertEquals(1, outside.saves);
    }

    @Test
    void aTabNotOpenedSinceEclipseStartedIsNeitherOpenedNorSaved() {
        Page page = new Page();
        Doc notes = new Doc(true);
        page.unopenedTab(NOTES, notes);

        assertEquals("nothing to save", save(NOTES, page));
        assertEquals(0, page.restored);
        assertEquals(0, notes.saves);
    }

    @Test
    void aReadOnlyOrChangedOnDiskFileIsNotSavedAndSaysWhy() {
        for (Check refused : new Check[] { Check.READ_ONLY, Check.CHANGED_ON_DISK, Check.COMPARE }) {
            Page page = new Page();
            Doc notes = new Doc(true);
            page.tab(NOTES, notes);

            String outcome = SaveBeforeTool.saveIn(List.of(page.page()), NOTES.toString(), editor -> refused);

            assertEquals(0, notes.saves, refused.name());
            assertTrue(outcome.startsWith("not saved"), refused + ": " + outcome);
            assertTrue(outcome.contains(refused.name().toLowerCase().replace('_', ' ')), outcome);
        }
    }

    @Test
    void aRelativePathIsUnderTheFolderClaudeRunsIn() {
        assertEquals(NOTES.toString(), SaveBeforeTool.resolve(NOTES.toString(), ""));
        assertEquals(NOTES.toString(), SaveBeforeTool.resolve("notes.md", WORK.toString()));
        assertEquals(NOTES.toString(), SaveBeforeTool.resolve("sub/../notes.md", WORK.toString()));
        assertNull(SaveBeforeTool.resolve("notes.md", ""), "no folder to resolve it against");
        assertNull(SaveBeforeTool.resolve("", WORK.toString()));
        assertNull(SaveBeforeTool.resolve(null, WORK.toString()));
    }

    @Test
    void aSaveTheUiThreadRunsInTimeIsWaitedFor() {
        assertEquals("saved", SaveBeforeTool.onUiThread(Runnable::run, () -> "saved", 1000, 1000));
    }

    @Test
    void aSaveThatCouldNotStartInTimeNeverRunsLater() {
        List<Runnable> queued = new ArrayList<>();
        AtomicInteger saves = new AtomicInteger();

        String outcome = SaveBeforeTool.onUiThread(queued::add, () -> {
            saves.incrementAndGet();
            return "saved";
        }, 50, 1000);

        assertEquals("not started in time", outcome);
        queued.forEach(Runnable::run);   // the UI thread gets to it after all
        assertEquals(0, saves.get(), "called off: it would land after Claude's own write");
    }

    @Test
    void aSaveThatHasStartedIsWaitedForPastTheStartLimit() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        String outcome = SaveBeforeTool.onUiThread(job -> new Thread(job).start(), () -> {
            started.countDown();
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "saved";
        }, 100, 5000);

        assertTrue(started.await(1, TimeUnit.SECONDS));
        assertEquals("saved", outcome);
    }

    @Test
    void aSaveThatThrowsSaysItFailed() {
        String outcome = SaveBeforeTool.onUiThread(Runnable::run, () -> {
            throw new IllegalStateException("x");
        }, 1000, 1000);
        assertTrue(outcome.startsWith("failed"), outcome);
    }
}
