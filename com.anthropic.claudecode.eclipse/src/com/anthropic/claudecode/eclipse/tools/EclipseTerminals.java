package com.anthropic.claudecode.eclipse.tools;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.Platform;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.terminal.connector.ITerminalConnector;
import org.eclipse.terminal.connector.TerminalState;
import org.eclipse.terminal.control.ITerminalViewControl;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.IViewReference;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.WorkbenchEncoding;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;

import com.anthropic.claudecode.eclipse.Activator;
import com.anthropic.claudecode.eclipse.editor.UiHelper;
import com.anthropic.claudecode.eclipse.ui.ClaudeCodeView;
import com.anthropic.claudecode.eclipse.ui.TerminalScreen;

/**
 * Eclipse's Terminal view, for {@link EclipseTerminalTool}.
 *
 * <p>Its tabs are found through what it offers publicly: the view adapts to its tab folder,
 * and each tab's data is its terminal control, whose API comes with the terminal control
 * this plug-in already requires. A terminal is opened with the view's own service, reached
 * by name, so this plug-in does not depend on the view's plug-ins.
 */
final class EclipseTerminals implements EclipseTerminalTool.Terminals {

    private static final String VIEW_BUNDLE = "org.eclipse.terminal.view.ui";
    private static final String SERVICE_BUNDLE = "org.eclipse.terminal.view.core";
    private static final String SERVICE = "org.eclipse.terminal.view.core.ITerminalService";
    private static final String VIEW_ID = "org.eclipse.terminal.view.ui.TerminalsView";
    private static final String LOCAL_TERMINAL = "org.eclipse.terminal.connector.local.launcher.local";

    /** Where a tab keeps its id and what is waiting to be typed into it. */
    private static final String ID_KEY = "com.anthropic.claudecode.eclipse.terminalId";
    private static final String TYPING_KEY = "com.anthropic.claudecode.eclipse.terminalTyping";

    /** Between two keys, so that Escape and the key after it are not taken for one. */
    private static final int KEY_PAUSE_MS = 150;

    private static final int OPEN_TIMEOUT_SECONDS = 30;

    /** The last id given to a tab; ids are never used again. UI thread only. */
    private static int lastId;

    static boolean installed() {
        return ToolSupport.installed(VIEW_BUNDLE) && ToolSupport.installed(SERVICE_BUNDLE);
    }

    @Override
    public List<EclipseTerminalTool.Tab> tabs() {
        List<EclipseTerminalTool.Tab> tabs = UiHelper.syncCall(() -> {
            List<EclipseTerminalTool.Tab> found = new ArrayList<>();
            for (CTabItem item : items()) found.add(describe(item));
            return found;
        });
        return tabs == null ? List.of() : tabs;
    }

    @Override
    public boolean type(String tabId, List<String> pieces) {
        return Boolean.TRUE.equals(UiHelper.syncCall(() -> {
            CTabItem item = item(tabId);
            if (item == null || !connected(item)) return false;
            @SuppressWarnings("unchecked")
            Deque<String> waiting = (Deque<String>) item.getData(TYPING_KEY);
            if (waiting != null) {
                waiting.addAll(pieces);
                return true;
            }
            waiting = new ArrayDeque<>(pieces);
            item.setData(TYPING_KEY, waiting);
            typeNext(item, waiting);
            return true;
        }));
    }

    @Override
    public String screen(String tabId, int lines) {
        return UiHelper.syncCall(() -> {
            CTabItem item = item(tabId);
            return item == null ? null : TerminalScreen.read(control(item), lines);
        });
    }

    @Override
    public String open(boolean gitBash) throws ToolSupport.Refusal {
        Map<String, Object> properties = new HashMap<>();
        properties.put("delegateId", LOCAL_TERMINAL);
        properties.put("terminal.forceNew", Boolean.TRUE);
        properties.put("process.working_dir", ResourcesPlugin.getWorkspace().getRoot().getLocation().toOSString());
        // As Eclipse's own command for a local terminal has it.
        boolean utf8 = Platform.OS_WIN32.equals(Platform.getOS()) || Platform.OS_MACOSX.equals(Platform.getOS());
        properties.put("encoding", utf8 ? "UTF-8" : WorkbenchEncoding.getWorkbenchDefaultEncoding());
        if (gitBash) {
            File shell = gitBash();
            if (shell == null) {
                throw new ToolSupport.Refusal(Platform.OS_WIN32.equals(Platform.getOS())
                        ? "Git Bash was not found: there is no Git for Windows on the PATH or in Program Files."
                        : "Git Bash is for Windows; leave 'shell' out for this system's shell.");
            }
            // The same as Eclipse's own "Git Bash" entry.
            properties.put("title", "Git Bash");
            properties.put("process.path", shell.getAbsolutePath());
            properties.put("process.args", "--login -i");
            properties.put("translateBackslashesOnPaste", Boolean.TRUE);
        }

        List<CTabItem> before = UiHelper.syncCall(EclipseTerminals::items);
        try {
            Object opening = openConsole(properties);
            if (opening instanceof CompletableFuture<?> future) future.get(OPEN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (ToolSupport.Refusal refusal) {
            throw refusal;
        } catch (TimeoutException e) {
            throw new ToolSupport.Refusal("Eclipse has not opened the terminal yet. See action='list' in a moment.");
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            Throwable cause = e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e;
            ClaudeCodeView.debug("[eclipseTerminal] opening failed: " + cause);
            throw new ToolSupport.Refusal("Eclipse could not open the terminal: " + cause.getMessage());
        }
        String id = UiHelper.syncCall(() -> {
            for (CTabItem item : items()) {
                if (before == null || !before.contains(item)) return idOf(item);
            }
            return null;
        });
        if (id == null) throw new ToolSupport.Refusal("Eclipse reported no new terminal tab. See action='list'.");
        return id;
    }

    /** Asks the Terminal view's service to open a terminal, on the UI thread as its own
     *  commands do. */
    private static Object openConsole(Map<String, Object> properties) throws Exception {
        Bundle view = Platform.getBundle(VIEW_BUNDLE);
        if (view == null) throw new ToolSupport.Refusal("This Eclipse has no Terminal view.");
        // The service is registered once its plug-in runs, which nothing may have needed yet.
        view.start(Bundle.START_TRANSIENT);
        Class<?> type = ToolSupport.classOf(SERVICE_BUNDLE, SERVICE);
        BundleContext context = Activator.getDefault().getBundle().getBundleContext();
        ServiceReference<?> reference = context.getServiceReference(SERVICE);
        Object service = reference == null ? null : context.getService(reference);
        if (service == null) throw new ToolSupport.Refusal("Eclipse's Terminal view is not available.");
        try {
            Exception[] failed = new Exception[1];
            Object opening = UiHelper.syncCall(() -> {
                try {
                    return ToolSupport.call(type, service, "openConsole", properties);
                } catch (Exception e) {
                    failed[0] = e;
                    return null;
                }
            });
            if (failed[0] != null) throw failed[0];
            return opening;
        } finally {
            context.ungetService(reference);
        }
    }

    /** Git Bash's shell, looked for where Eclipse's Terminal view looks for it. */
    private static File gitBash() {
        if (!Platform.OS_WIN32.equals(Platform.getOS())) return null;
        String path = System.getenv("PATH");
        if (path != null) {
            for (String entry : path.split(File.pathSeparator)) {
                File folder = new File(entry.replace("\"", "").trim());
                if (folder.getParentFile() == null || !new File(folder, "git.exe").isFile()) continue;
                File shell = new File(folder.getParentFile(), "bin/sh.exe");
                if (shell.isFile()) return shell;
            }
        }
        for (String usual : List.of("C:/Program Files/Git/bin/sh.exe", "C:/Program Files (x86)/Git/bin/sh.exe")) {
            File shell = new File(usual);
            if (shell.isFile()) return shell;
        }
        return null;
    }

    // ---- UI thread only, from here on ----

    private static void typeNext(CTabItem item, Deque<String> waiting) {
        if (item.isDisposed()) return;
        String piece = waiting.poll();
        if (piece == null || !connected(item)) {
            if (piece != null) ClaudeCodeView.debug("[eclipseTerminal] the tab closed before everything was typed");
            item.setData(TYPING_KEY, null);
            return;
        }
        ITerminalViewControl control = control(item);
        boolean enter = piece.endsWith(EclipseTerminalTool.ENTER);
        String text = enter ? piece.substring(0, piece.length() - EclipseTerminalTool.ENTER.length()) : piece;
        if (!text.isEmpty()) control.pasteString(text);
        // Asked again: typing can be what finds the connection gone, and Enter in a closed
        // terminal can connect it again.
        if (enter && connected(item)) control.sendKey('\r');
        item.getDisplay().timerExec(KEY_PAUSE_MS, () -> typeNext(item, waiting));
    }

    /** The tabs of every Terminal view open in any window. */
    private static List<CTabItem> items() {
        List<CTabItem> items = new ArrayList<>();
        for (IWorkbenchWindow window : PlatformUI.getWorkbench().getWorkbenchWindows()) {
            for (IWorkbenchPage page : window.getPages()) {
                for (IViewReference reference : page.getViewReferences()) {
                    if (!VIEW_ID.equals(reference.getId())) continue;
                    // Null for a view that has not been shown yet, which has no terminals either.
                    IViewPart view = reference.getView(false);
                    CTabFolder folder = view == null ? null : view.getAdapter(CTabFolder.class);
                    if (folder == null || folder.isDisposed()) continue;
                    for (CTabItem item : folder.getItems()) {
                        if (control(item) != null && !items.contains(item)) items.add(item);
                    }
                }
            }
        }
        return items;
    }

    private static CTabItem item(String tabId) {
        for (CTabItem item : items()) {
            if (idOf(item).equals(tabId)) return item;
        }
        return null;
    }

    private static String idOf(CTabItem item) {
        if (item.getData(ID_KEY) instanceof String id) return id;
        String id = "terminal" + ++lastId;
        item.setData(ID_KEY, id);
        return id;
    }

    /** The tab's terminal, or null when it has none any more. */
    private static ITerminalViewControl control(CTabItem item) {
        return !item.isDisposed() && item.getData() instanceof ITerminalViewControl control
                && !control.isDisposed() ? control : null;
    }

    private static boolean connected(CTabItem item) {
        ITerminalViewControl control = control(item);
        return control != null && control.getState() == TerminalState.CONNECTED;
    }

    private static EclipseTerminalTool.Tab describe(CTabItem item) {
        ITerminalViewControl control = control(item);
        ITerminalConnector connector = control.getTerminalConnector();
        String connection = connector == null ? null : connector.getName();
        String target = control.getSettingsSummary();
        return new EclipseTerminalTool.Tab(idOf(item), item.getText(), connection == null ? "" : connection,
                target == null ? "" : target, item.getParent().getSelection() == item, connected(item));
    }
}
