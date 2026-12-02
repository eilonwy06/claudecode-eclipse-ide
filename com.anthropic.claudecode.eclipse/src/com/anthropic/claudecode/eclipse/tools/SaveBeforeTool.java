package com.anthropic.claudecode.eclipse.tools;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.eclipse.compare.CompareEditorInput;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourceAttributes;
import org.eclipse.core.runtime.Adapters;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.texteditor.IDocumentProvider;
import org.eclipse.ui.texteditor.IDocumentProviderExtension;
import org.eclipse.ui.texteditor.IDocumentProviderExtension3;
import org.eclipse.ui.texteditor.ITextEditor;

import com.anthropic.claudecode.eclipse.Activator;
import com.anthropic.claudecode.eclipse.Constants;
import com.anthropic.claudecode.eclipse.editor.EditorParts;
import com.anthropic.claudecode.eclipse.mcp.McpToolResult;
import com.anthropic.claudecode.eclipse.ui.ClaudeCodeView;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Saves a file's unsaved changes just before Claude Code reads, edits or writes it, when
 * "Automatically save files before Claude reads or writes them." is ticked. The workspace
 * server asks for it from Claude Code's PreToolUse hook (see {@code save_hook.rs}) through
 * {@link com.anthropic.claudecode.eclipse.NativeToolBridge}, under {@link #REQUEST}.
 *
 * <p>Nothing here can stop a call: whatever happens, Claude Code goes on to its own permission
 * checks. A file whose editor cannot be saved safely (read only, or changed on disk since it
 * was opened) is left as it is.
 */
public final class SaveBeforeTool {

    /** The name the server asks for a save by; see {@code save_hook::SAVE_REQUEST}. */
    public static final String REQUEST = "$saveBeforeTool";

    /** How long the UI thread has to start the save. Past it, the save is called off: run any
     *  later, it could land after Claude's own write and undo it. */
    static final long START_WITHIN_MS = 3_000;

    /** How long a save the UI thread has started is waited for. Under the hook's 30 seconds. */
    static final long FINISH_WITHIN_MS = 25_000;

    /** Why an editor's file is or is not saved. */
    enum Check { SAVE, READ_ONLY, CHANGED_ON_DISK, COMPARE }

    private SaveBeforeTool() {}

    /** Answers the server's request, as a tool result's JSON. */
    public static String run(String argsJson) {
        String outcome;
        try {
            outcome = save(argsJson);
        } catch (RuntimeException e) {
            outcome = "failed: " + e.getClass().getSimpleName();
        }
        // The outcome only: never the file's name or contents.
        ClaudeCodeView.debug("[save-hook] " + outcome);
        return McpToolResult.success(outcome).toJson().toString();
    }

    private static String save(String argsJson) {
        if (!Activator.getDefault().getPreferenceStore().getBoolean(Constants.PREF_SAVE_BEFORE_TOOLS)) {
            return "off";
        }
        JsonObject args = argsJson == null || argsJson.isBlank()
                ? new JsonObject() : JsonParser.parseString(argsJson).getAsJsonObject();
        String path = resolve(string(args, "file_path"), string(args, "cwd"));
        if (path == null) return "no file";
        if (!PlatformUI.isWorkbenchRunning()) return "no workbench";
        Display display = PlatformUI.getWorkbench().getDisplay();
        if (display == null || display.isDisposed()) return "no workbench";
        return onUiThread(display::asyncExec, () -> saveIn(openPages(), path, SaveBeforeTool::check),
                START_WITHIN_MS, FINISH_WITHIN_MS);
    }

    private static String string(JsonObject args, String key) {
        return args.has(key) && args.get(key).isJsonPrimitive() ? args.get(key).getAsString() : null;
    }

    /** The file a hook report names: {@code file} as it is when absolute, else under {@code cwd}.
     *  Null when that cannot be told. */
    static String resolve(String file, String cwd) {
        if (file == null || file.isBlank()) return null;
        try {
            Path path = Path.of(file);
            if (!path.isAbsolute()) {
                if (cwd == null || cwd.isBlank()) return null;
                path = Path.of(cwd).resolve(path);
            }
            return path.toAbsolutePath().normalize().toString();
        } catch (InvalidPathException e) {
            return null;
        }
    }

    /** Runs {@code save} on the UI thread through {@code ui}. When it has not started within
     *  {@code startMs} it never will: it is called off, so a save cannot land after Claude's own
     *  write. Once started, it is waited for up to {@code finishMs}. */
    static String onUiThread(Executor ui, Supplier<String> save, long startMs, long finishMs) {
        final int waiting = 0, started = 1, calledOff = 2;
        AtomicInteger state = new AtomicInteger(waiting);
        CompletableFuture<String> done = new CompletableFuture<>();
        ui.execute(() -> {
            if (!state.compareAndSet(waiting, started)) return;
            try {
                done.complete(save.get());
            } catch (Throwable t) {
                done.complete("failed: " + t.getClass().getSimpleName());
            }
        });
        try {
            return done.get(startMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException late) {
            if (state.compareAndSet(waiting, calledOff)) return "not started in time";
        } catch (InterruptedException e) {
            state.compareAndSet(waiting, calledOff);
            Thread.currentThread().interrupt();
            return "interrupted";
        } catch (ExecutionException e) {
            return "failed";
        }
        try {
            return done.get(finishMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException slow) {
            return "still saving";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "interrupted";
        } catch (ExecutionException e) {
            return "failed";
        }
    }

    /** Saves the file at {@code path} in every editor of {@code pages} that has unsaved changes
     *  and passes {@code check}. Editors not opened since Eclipse started are left alone. */
    static String saveIn(List<IWorkbenchPage> pages, String path, Function<IEditorPart, Check> check) {
        int saved = 0;
        Set<Check> refused = EnumSet.noneOf(Check.class);
        for (IWorkbenchPage page : pages) {
            for (IEditorReference ref : page.getEditorReferences()) {
                // A tab with nothing unsaved is passed over without opening its editor.
                if (!ref.isDirty()) continue;
                IEditorInput input;
                try {
                    input = ref.getEditorInput();
                } catch (PartInitException e) {
                    continue;
                }
                if (input == null || !EditorUtils.isFile(input, path)) continue;
                IEditorPart editor = ref.getEditor(false);
                // Saved already through another editor on the same document.
                if (editor == null || !editor.isDirty()) continue;
                Check verdict = check.apply(editor);
                if (verdict == Check.SAVE) {
                    editor.doSave(new NullProgressMonitor());
                    saved++;
                } else {
                    refused.add(verdict);
                }
            }
        }
        if (saved > 0) return "saved";
        if (!refused.isEmpty()) {
            return "not saved: " + refused.stream()
                    .map(c -> c.name().toLowerCase(Locale.ROOT).replace('_', ' '))
                    .collect(Collectors.joining(", "));
        }
        return "nothing to save";
    }

    /** Whether {@code editor}'s file can be saved without losing anything. */
    private static Check check(IEditorPart editor) {
        IEditorInput input = editor.getEditorInput();
        if (input instanceof CompareEditorInput) return Check.COMPARE;
        ITextEditor text = EditorParts.textEditorOf(editor);
        if (text != null) {
            IDocumentProvider provider = text.getDocumentProvider();
            Object element = text.getEditorInput();
            if (provider instanceof IDocumentProviderExtension ext && ext.isReadOnly(element)) {
                return Check.READ_ONLY;
            }
            if (provider instanceof IDocumentProviderExtension3 ext3 && !ext3.isSynchronized(element)) {
                return Check.CHANGED_ON_DISK;
            }
        }
        IFile file = input == null ? null : Adapters.adapt(input, IFile.class);
        if (file != null) {
            ResourceAttributes attributes = file.getResourceAttributes();
            if (attributes != null && attributes.isReadOnly()) return Check.READ_ONLY;
            if (file.exists() && !file.isSynchronized(IResource.DEPTH_ZERO)) return Check.CHANGED_ON_DISK;
        }
        return Check.SAVE;
    }

    private static List<IWorkbenchPage> openPages() {
        List<IWorkbenchPage> pages = new ArrayList<>();
        for (IWorkbenchWindow window : PlatformUI.getWorkbench().getWorkbenchWindows()) {
            for (IWorkbenchPage page : window.getPages()) pages.add(page);
        }
        return pages;
    }
}
