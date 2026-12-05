package com.anthropic.claudecode.eclipse.ui;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.compare.rangedifferencer.RangeDifference;
import org.eclipse.core.filesystem.EFS;
import org.eclipse.core.filesystem.IFileStore;
import org.eclipse.core.resources.IResourceChangeEvent;
import org.eclipse.core.resources.IResourceChangeListener;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.Platform;
import org.eclipse.jface.action.Action;
import org.eclipse.jface.action.IToolBarManager;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.jface.resource.LocalResourceManager;
import org.eclipse.jface.layout.TableColumnLayout;
import org.eclipse.jface.viewers.ColumnPixelData;
import org.eclipse.jface.viewers.ColumnWeightData;
import org.eclipse.jface.util.IPropertyChangeListener;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.custom.StyleRange;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.ISharedImages;
import org.eclipse.ui.IViewReference;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.part.ViewPart;

import com.anthropic.claudecode.eclipse.chat.SessionChanges;
import com.anthropic.claudecode.eclipse.resolvers.EntityResolverHelpers;

/**
 * A conversation's changes, as the extension's "Changes: …" editor shows them: every file the
 * conversation changed in its folder, each with its diff against the copy the CLI kept from
 * before Claude first changed it (see {@link SessionChanges}), one under another, and the files
 * listed beside them with their status letter. A click on a file in the list goes to its diff;
 * a click on a file's header line folds or unfolds it, and the Open File mark shown at its right
 * end while the pointer is over it opens the file at its first change; a double click on the list
 * or on a line opens the file there. The toolbar goes to the previous or next change and folds or
 * unfolds every file, as the extension's does. The view follows the files: when the workspace
 * changes, it compares again.
 *
 * <p>Plain SWT: one read-only {@link StyledText} holds every diff (one widget, so scrolling and
 * finding work over the lot), and a {@link Table} holds the list.
 */
public class ClaudeChangesView extends ViewPart {

    public static final String ID = "com.anthropic.claudecode.eclipse.ui.ClaudeChangesView";

    /** Lines of unchanged text kept around each change. */
    private static final int CONTEXT = 3;
    /** How much text the view holds at most; files beyond it are reported as not compared. */
    private static final int BUDGET_CHARS = 6 * 1024 * 1024;
    /** The longest a title may be in the view's name, as the extension cuts it. */
    private static final int TITLE_MAX = 24;

    private enum Kind { HEAD, HUNK, CONTEXT, DEL, ADD, NOTE }

    /** One line of the text. */
    private record Row(Kind kind, String text, FileBlock file, int newLine) {}

    /** One file's part of the text. */
    private static final class FileBlock {
        final SessionChanges.Change change;
        final List<Row> rows = new ArrayList<>();
        int headLine;
        /** The line its first row is on, or -1 while it is folded. */
        int firstRowLine = -1;
        FileBlock(SessionChanges.Change change) { this.change = change; }

        /** Where each change starts: the first of a run of removed and added lines. */
        List<Integer> changeStarts() {
            List<Integer> out = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                boolean changed = rows.get(i).kind == Kind.ADD || rows.get(i).kind == Kind.DEL;
                boolean after = i > 0 && (rows.get(i - 1).kind == Kind.ADD || rows.get(i - 1).kind == Kind.DEL);
                if (changed && !after) out.add(i);
            }
            return out;
        }

        /** The line of the file its first change is at, to open it there. */
        int firstChangedLine() {
            for (Row r : rows) if (r.kind == Kind.ADD || r.kind == Kind.DEL) return r.newLine;
            return 1;
        }
    }

    /** The extension's own names for its multi-diff editor's actions. */
    private static final String PREVIOUS_CHANGE = "Go to Previous Change";
    private static final String NEXT_CHANGE = "Go to Next Change";
    private static final String COLLAPSE_ALL = "Collapse All Diffs";
    private static final String EXPAND_ALL = "Expand All Diffs";
    private static final String OPEN_FILE = "Open File";
    /** The Open File mark at the right end of a hovered file header: its width and right margin. */
    private static final int OPEN_MARGIN = 6;
    /** The hover box's rounded corners, as the Claude Code view's toolbar buttons have them. */
    private static final int HOVER_ARC = 10;
    private static final int HOVER_NONE = 0, HOVER_ROW = 1, HOVER_ARROW = 2, HOVER_MARK = 3;

    private SashForm sash;
    private StyledText text;
    private Table list;
    private String sessionId = "", folder = "", title = "";
    private List<FileBlock> blocks = List.of();
    private String note = "";
    /** Each line of the text's row, by line index. */
    private final List<Row> lineRows = new ArrayList<>();
    private final Set<String> folded = new HashSet<>();
    private final List<Color> colors = new ArrayList<>();
    private Color addBg, delBg, headBg, hoverBg, dimFg, addFg, delFg;
    /** The text background the tints were made from. */
    private RGB colorsFor;
    private IResourceChangeListener workspaceListener;
    private IPropertyChangeListener themeListener;
    private LocalResourceManager images;
    private Action previousAction, nextAction, foldAllAction;
    /** The file header line the pointer is over (its Open File mark is drawn), or -1. */
    private int hoverHead = -1;
    /** Which part of it: HOVER_ROW, HOVER_ARROW (the fold arrow) or HOVER_MARK (Open File). */
    private int hoverPart = HOVER_NONE;
    private boolean handCursor;
    private boolean recountPending;
    private int generation;

    /** Shows the view on a conversation, as the "+12 −3" button asks. UI thread. */
    public static void open(String sessionId, String folder, String title) {
        try {
            IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
            ClaudeChangesView view = (ClaudeChangesView) page.showView(ID);
            view.show(sessionId, folder, title == null ? "" : title);
        } catch (Exception e) {
            com.anthropic.claudecode.eclipse.Activator.logError("Could not open the session's changes", e);
        }
    }

    /**
     * Closes the view in every window as the workbench shuts down, so it does not come back
     * empty on the next start: Eclipse saves every open view in its layout, even one that is
     * not restorable, and only the "+12 −3" button can tell it which conversation to show.
     * Works on the view references, so a restored tab that was never shown closes too. UI thread.
     */
    public static void closeAll(IWorkbench workbench) {
        for (IWorkbenchWindow window : workbench.getWorkbenchWindows()) {
            for (IWorkbenchPage page : window.getPages()) {
                for (IViewReference ref : page.getViewReferences()) {
                    if (!ID.equals(ref.getId())) continue;
                    try {
                        page.hideView(ref);
                    } catch (RuntimeException e) {
                        com.anthropic.claudecode.eclipse.Activator.logError("Could not close the session's changes", e);
                    }
                }
            }
        }
    }

    @Override
    public void createPartControl(Composite parent) {
        parent.setLayout(new FillLayout());
        sash = new SashForm(parent, SWT.HORIZONTAL);
        text = new StyledText(sash, SWT.READ_ONLY | SWT.H_SCROLL | SWT.V_SCROLL);
        text.setFont(JFaceResources.getTextFont());
        text.setTabs(4);
        text.setLeftMargin(4);
        // The columns are sized by their holder's layout, never from the table's own Resize:
        // a width set there shows or hides a scroll bar, which resizes the table again, for
        // ever (it froze the workbench on Windows).
        Composite listHolder = new Composite(sash, SWT.NONE);
        TableColumnLayout columns = new TableColumnLayout();
        listHolder.setLayout(columns);
        list = new Table(listHolder, SWT.SINGLE | SWT.FULL_SELECTION | SWT.V_SCROLL);
        list.setHeaderVisible(false);
        list.setLinesVisible(false);
        columns.setColumnData(new TableColumn(list, SWT.LEFT), new ColumnWeightData(55, 60));
        columns.setColumnData(new TableColumn(list, SWT.LEFT), new ColumnWeightData(45, 30));
        columns.setColumnData(new TableColumn(list, SWT.RIGHT), new ColumnPixelData(28, false));
        sash.setWeights(new int[] { 72, 28 });

        list.addListener(SWT.Selection, e -> {
            if (e.item instanceof TableItem item && item.getData() instanceof FileBlock b) goTo(b);
        });
        list.addListener(SWT.DefaultSelection, e -> {
            if (e.item instanceof TableItem item && item.getData() instanceof FileBlock b) openFile(b.change.path, 0);
        });
        // A file's header line: a click anywhere on it folds or unfolds the file, except on the
        // Open File mark at its right end, which opens the file at its first change.
        text.addListener(SWT.MouseUp, e -> {
            if (e.button != 1 || e.count != 1) return;
            int line = lineAtY(e.y);
            Row r = line < 0 ? null : lineRows.get(line);
            if (r == null || r.kind != Kind.HEAD) return;
            if (onOpenMark(e.x) && !"deleted".equals(r.file.change.state)) openFile(r.file.change.path, r.file.firstChangedLine());
            else toggle(r.file);
        });
        text.addListener(SWT.MouseMove, e -> hover(e.x, e.y));
        text.addListener(SWT.MouseExit, e -> hover(-1, -1));
        text.addListener(SWT.MouseWheel, e -> hover(-1, -1));
        text.getVerticalBar().addListener(SWT.Selection, e -> hover(-1, -1));
        text.addListener(SWT.Paint, this::paintOpenMark);
        text.addCaretListener(e -> updateActions());
        text.addListener(SWT.MouseDoubleClick, e -> {
            Row r = rowAt(e.x, e.y);
            if (r == null || r.file == null || r.kind == Kind.HEAD) return;
            if (!"deleted".equals(r.file.change.state)) openFile(r.file.change.path, r.newLine);
        });

        makeColors();
        themeListener = event -> Display.getDefault().asyncExec(() -> {
            if (text == null || text.isDisposed()) return;
            makeColors();
            render();
        });
        JFaceResources.getColorRegistry().addListener(themeListener);
        workspaceListener = this::workspaceChanged;
        ResourcesPlugin.getWorkspace().addResourceChangeListener(workspaceListener, IResourceChangeEvent.POST_CHANGE);
        makeActions();
    }

    /** The view's toolbar, as the extension's editor title has it: ↑ ↓ and collapse/expand all. */
    private void makeActions() {
        previousAction = new Action(PREVIOUS_CHANGE) {
            @Override public void run() { goToChange(-1); }
        };
        previousAction.setToolTipText(PREVIOUS_CHANGE);
        previousAction.setImageDescriptor(icon("org.eclipse.jdt.junit", "elcl16/select_prev.png", "org.eclipse.compare", "elcl16/prev_nav.png"));
        previousAction.setDisabledImageDescriptor(icon("org.eclipse.jdt.junit", "dlcl16/select_prev.png", "org.eclipse.compare", "dlcl16/prev_nav.png"));
        nextAction = new Action(NEXT_CHANGE) {
            @Override public void run() { goToChange(1); }
        };
        nextAction.setToolTipText(NEXT_CHANGE);
        nextAction.setImageDescriptor(icon("org.eclipse.jdt.junit", "elcl16/select_next.png", "org.eclipse.compare", "elcl16/next_nav.png"));
        nextAction.setDisabledImageDescriptor(icon("org.eclipse.jdt.junit", "dlcl16/select_next.png", "org.eclipse.compare", "dlcl16/next_nav.png"));
        foldAllAction = new Action(COLLAPSE_ALL) {
            @Override public void run() { foldAll(); }
        };
        IToolBarManager bar = getViewSite().getActionBars().getToolBarManager();
        bar.add(previousAction);
        bar.add(nextAction);
        bar.add(foldAllAction);
        getViewSite().getActionBars().updateActionBars();
        updateActions();
    }

    /** An icon of an installed bundle (Eclipse's own, so it follows the icon theme), by URL. */
    private static ImageDescriptor icon(String bundle, String path, String fallbackBundle, String fallbackPath) {
        String b = Platform.getBundle(bundle) != null ? bundle : fallbackBundle;
        String p = b.equals(bundle) ? path : fallbackPath;
        try {
            return ImageDescriptor.createFromURL(URI.create("platform:/plugin/" + b + "/icons/full/" + p).toURL());
        } catch (Exception e) {
            return ImageDescriptor.getMissingImageDescriptor();
        }
    }

    /** Enables ↑ and ↓ while there is a change before or after the caret, and names the fold button. */
    private void updateActions() {
        if (previousAction == null || text == null || text.isDisposed()) return;
        int[] at = caretPosition();
        boolean before = false, after = false;
        for (int bi = 0; bi < blocks.size(); bi++) {
            for (int ri : blocks.get(bi).changeStarts()) {
                int cmp = compare(bi, ri, at[0], at[1]);
                if (cmp < 0) before = true;
                if (cmp > 0) after = true;
            }
        }
        previousAction.setEnabled(before);
        nextAction.setEnabled(after);
        boolean anyOpen = blocks.stream().anyMatch(b -> !folded.contains(b.change.shown));
        boolean collapse = anyOpen || blocks.isEmpty();
        foldAllAction.setText(collapse ? COLLAPSE_ALL : EXPAND_ALL);
        foldAllAction.setToolTipText(collapse ? COLLAPSE_ALL : EXPAND_ALL);
        foldAllAction.setImageDescriptor(icon("org.eclipse.ui", collapse ? "elcl16/collapseall.png" : "elcl16/expandall.png",
                "org.eclipse.ui", collapse ? "elcl16/collapseall.png" : "elcl16/expandall.png"));
        foldAllAction.setEnabled(!blocks.isEmpty());
    }

    /** Where the caret is: {file, row in the file}; a file's header is row -1, the note file -1. */
    private int[] caretPosition() {
        int line = text.getCharCount() == 0 ? 0 : text.getLineAtOffset(text.getCaretOffset());
        if (line >= lineRows.size()) return new int[] { -1, -1 };
        Row r = lineRows.get(line);
        if (r.file == null) return new int[] { -1, -1 };
        int bi = blocks.indexOf(r.file);
        int ri = r.kind == Kind.HEAD ? -1 : line - r.file.firstRowLine;
        return new int[] { bi, ri };
    }

    private static int compare(int b1, int r1, int b2, int r2) {
        return b1 != b2 ? Integer.compare(b1, b2) : Integer.compare(r1, r2);
    }

    /** ↑ / ↓: the change before or after the caret, in this file or the next, unfolding its file. */
    private void goToChange(int direction) {
        int[] at = caretPosition();
        int tb = -1, tr = -1;
        for (int bi = 0; bi < blocks.size(); bi++) {
            for (int ri : blocks.get(bi).changeStarts()) {
                int cmp = compare(bi, ri, at[0], at[1]);
                if (direction > 0 && cmp > 0 && tb < 0) { tb = bi; tr = ri; }
                if (direction < 0 && cmp < 0) { tb = bi; tr = ri; }
            }
        }
        if (tb < 0) return;
        FileBlock b = blocks.get(tb);
        if (folded.remove(b.change.shown)) render();
        int line = b.firstRowLine + tr;
        if (line < 0 || line >= text.getLineCount()) return;
        text.setTopIndex(Math.max(b.headLine, line - CONTEXT));
        text.setCaretOffset(text.getOffsetAtLine(line));
        list.setSelection(tb);
        list.showSelection();
        updateActions();
    }

    /** Collapse All Diffs / Expand All Diffs, keeping the file at the top of the view in place. */
    private void foldAll() {
        int top = text.getTopIndex();
        FileBlock anchor = top < lineRows.size() ? lineRows.get(top).file : null;
        boolean anyOpen = blocks.stream().anyMatch(b -> !folded.contains(b.change.shown));
        if (anyOpen) blocks.forEach(b -> folded.add(b.change.shown));
        else folded.clear();
        render();
        if (anchor != null && anchor.headLine < text.getLineCount()) {
            text.setTopIndex(anchor.headLine);
            text.setCaretOffset(text.getOffsetAtLine(anchor.headLine));
        }
        updateActions();
    }

    // ---------------------------------------------------------------- the Open File mark

    /** The text line at a height in the widget, or -1 below the last line. */
    private int lineAtY(int y) {
        if (y < 0 || text.getLineCount() == 0) return -1;
        int line = text.getLineIndex(y);
        if (line < 0 || line >= lineRows.size()) return -1;
        return y < text.getLinePixel(line) + text.getLineHeight() ? line : -1;
    }

    /** The side of a hover box: square, and kept inside its line so it never touches the next. */
    private int hoverBoxSize() {
        return Math.max(4, Math.min(text.getLineHeight() - 2, 22));
    }

    /** The top of the hover boxes on a line, centred in it. */
    private int hoverBoxTop(int line) {
        return text.getLinePixel(line) + (text.getLineHeight() - hoverBoxSize()) / 2;
    }

    /** The Open File mark's box on a header line, at the line's right end. */
    private Rectangle openMarkBox(int line) {
        int box = hoverBoxSize();
        return new Rectangle(text.getClientArea().width - OPEN_MARGIN - box, hoverBoxTop(line), box, box);
    }

    private boolean onOpenMark(int x) {
        int box = hoverBoxSize(), right = text.getClientArea().width - OPEN_MARGIN;
        return x >= right - box && x <= right;
    }

    /** The fold arrow's box on a header line: around its ▾ / ▸, at least as wide as it is tall. */
    private Rectangle arrowBox(int line) {
        Rectangle glyph = text.getTextBounds(text.getOffsetAtLine(line), text.getOffsetAtLine(line));
        int box = hoverBoxSize(), w = Math.max(box, glyph.width + 6);
        return new Rectangle(Math.max(0, glyph.x + glyph.width / 2 - w / 2), hoverBoxTop(line), w, box);
    }

    /** Which part of a header line the pointer is on. */
    private int hoverPartAt(int line, int x) {
        if (line < 0) return HOVER_NONE;
        if (onOpenMark(x) && !"deleted".equals(lineRows.get(line).file.change.state)) return HOVER_MARK;
        Rectangle a = arrowBox(line);
        return x >= a.x && x < a.x + a.width ? HOVER_ARROW : HOVER_ROW;
    }

    /** Over a file header: the hand pointer, the Open File mark, and the hover box on the arrow or
     *  the mark under the pointer, as the extension's header row has them. */
    private void hover(int x, int y) {
        int line = y < 0 ? -1 : lineAtY(y);
        int head = line >= 0 && lineRows.get(line).kind == Kind.HEAD ? line : -1;
        int part = hoverPartAt(head, x);
        if (head != hoverHead || part != hoverPart) {
            int was = hoverHead;
            hoverHead = head;
            hoverPart = part;
            redrawLine(was);
            if (head != was) redrawLine(head);
        }
        boolean hand = head >= 0;
        if (hand != handCursor) {
            handCursor = hand;
            text.setCursor(hand ? text.getDisplay().getSystemCursor(SWT.CURSOR_HAND) : null);
        }
        String tip = part == HOVER_MARK ? OPEN_FILE : null;
        if (!java.util.Objects.equals(tip, text.getToolTipText())) text.setToolTipText(tip);
    }

    private void redrawLine(int line) {
        if (line < 0 || line >= text.getLineCount()) return;
        Rectangle area = text.getClientArea();
        text.redraw(0, text.getLinePixel(line), area.width, text.getLineHeight(), false);
    }

    /** Draws the hovered header's boxes and its Open File mark (a page with an arrow into it). */
    private void paintOpenMark(Event e) {
        if (hoverHead < 0 || hoverHead >= text.getLineCount()) return;
        Row r = lineRows.get(hoverHead);
        if (r.file == null) return;
        GC gc = e.gc;
        gc.setAntialias(SWT.ON);
        if (hoverPart == HOVER_ARROW) {
            // The box goes under the arrow, so the arrow is drawn again on top of it.
            Rectangle a = arrowBox(hoverHead);
            gc.setBackground(hoverBg);
            gc.fillRoundRectangle(a.x, a.y, a.width, a.height, HOVER_ARC, HOVER_ARC);
            int offset = text.getOffsetAtLine(hoverHead);
            Rectangle glyph = text.getTextBounds(offset, offset);
            gc.setFont(JFaceResources.getFontRegistry().getBold(JFaceResources.TEXT_FONT));
            gc.setForeground(text.getForeground());
            gc.drawString(text.getText(offset, offset), glyph.x, glyph.y, true);
        }
        if ("deleted".equals(r.file.change.state)) return;
        Rectangle m = openMarkBox(hoverHead);
        if (hoverPart == HOVER_MARK) {
            gc.setBackground(hoverBg);
            gc.fillRoundRectangle(m.x, m.y, m.width, m.height, HOVER_ARC, HOVER_ARC);
        }
        int x = m.x + (m.width - 11) / 2, y = m.y + (m.height - 13) / 2;
        gc.setForeground(text.getForeground());
        gc.setLineWidth(1);
        // The page, with its top-right corner turned down.
        gc.drawPolyline(new int[] { x + 7, y, x, y, x, y + 12, x + 10, y + 12, x + 10, y + 3, x + 7, y, x + 7, y + 3, x + 10, y + 3 });
        // An arrow pointing into it.
        gc.drawLine(x + 2, y + 7, x + 7, y + 7);
        gc.drawLine(x + 5, y + 5, x + 7, y + 7);
        gc.drawLine(x + 5, y + 9, x + 7, y + 7);
    }

    @Override
    public void setFocus() {
        if (text != null && !text.isDisposed()) text.setFocus();
    }

    @Override
    public void dispose() {
        if (workspaceListener != null) ResourcesPlugin.getWorkspace().removeResourceChangeListener(workspaceListener);
        if (themeListener != null) JFaceResources.getColorRegistry().removeListener(themeListener);
        disposeColors();
        super.dispose();
    }

    /** Compares the conversation's files and shows them. */
    void show(String sessionId, String folder, String title) {
        boolean other = !sessionId.equals(this.sessionId) || !folder.equals(this.folder);
        this.sessionId = sessionId;
        this.folder = folder;
        this.title = title;
        if (other) folded.clear();
        refresh(other);
    }

    private void refresh(boolean scrollToTop) {
        final int gen = ++generation;
        final String sid = sessionId, dir = folder;
        Display display = Display.getCurrent();
        Thread th = new Thread(() -> {
            List<FileBlock> made = new ArrayList<>();
            String why;
            try {
                why = build(SessionChanges.compare(dir, sid), dir, sid, made);
            } catch (Throwable t) {
                why = "";
            }
            final String reported = why;
            display.asyncExec(() -> {
                if (gen != generation || text == null || text.isDisposed()) return;
                blocks = made;
                note = reported;
                int top = text.getTopIndex();
                render();
                if (!scrollToTop) text.setTopIndex(Math.min(top, Math.max(0, text.getLineCount() - 1)));
            });
        }, "Claude session changes view");
        th.setDaemon(true);
        th.start();
    }

    /** Builds every file's lines; returns the extension's line about files it could not compare. */
    private static String build(List<SessionChanges.Change> all, String dir, String sid, List<FileBlock> out) {
        List<SessionChanges.Change> notCompared = new ArrayList<>();
        for (SessionChanges.Change c : all) if ("skipped".equals(c.state)) notCompared.add(c);
        int budget = BUDGET_CHARS;
        for (SessionChanges.Change c : SessionChanges.differing(all)) {
            String[] sides = SessionChanges.texts(dir, sid, c);
            int size = sides == null ? 0 : sides[0].length() + sides[1].length();
            if (sides == null || size > budget) { notCompared.add(c); continue; }
            budget -= size;
            FileBlock b = new FileBlock(c);
            hunks(b, SessionChanges.lines(sides[0]), SessionChanges.lines(sides[1]));
            out.add(b);
        }
        if (notCompared.isEmpty()) return "";
        SessionChanges.Change first = notCompared.get(0);
        int more = notCompared.size() - 1;
        String name = first.path.getFileName() == null ? first.shown : first.path.getFileName().toString();
        String rest = more > 0 ? " and " + more + " more " + (more == 1 ? "file" : "files") : "";
        String reason = more == 0 && first.skippedAs != null ? because(first.skippedAs) : "";
        return "Couldn’t compare " + name + rest + reason + ".";
    }

    /** The extension's reasons, word for word. */
    private static String because(String as) {
        return switch (as) {
            case "large" -> " because it’s too large";
            case "not text" -> " because it isn’t text";
            case "link" -> " because it’s a link";
            case "outside" -> " because it’s outside the open folders";
            case "no copy" -> " because its earlier version wasn’t kept";
            default -> "";
        };
    }

    /** The changed parts of a file, each with a few unchanged lines around it. */
    private static void hunks(FileBlock b, String[] before, String[] now) {
        RangeDifference[] diffs = SessionChanges.differences(before, now);
        int i = 0;
        while (i < diffs.length) {
            int j = i;
            // Changes closer together than twice the context share a hunk.
            while (j + 1 < diffs.length && diffs[j + 1].leftStart() - diffs[j].leftEnd() <= 2 * CONTEXT) j++;
            int lStart = Math.max(0, diffs[i].leftStart() - CONTEXT);
            int rStart = diffs[i].rightStart() - (diffs[i].leftStart() - lStart);
            int lEnd = Math.min(before.length, diffs[j].leftEnd() + CONTEXT);
            int rEnd = Math.min(now.length, diffs[j].rightEnd() + (lEnd - diffs[j].leftEnd()));
            b.rows.add(new Row(Kind.HUNK, "@@ -" + (lStart + 1) + "," + (lEnd - lStart)
                    + " +" + (rStart + 1) + "," + (rEnd - rStart) + " @@", b, rStart + 1));
            int l = lStart, r = rStart;
            for (int k = i; k <= j; k++) {
                RangeDifference d = diffs[k];
                while (l < d.leftStart()) { b.rows.add(row(Kind.CONTEXT, l + 1, r + 1, before[l], b)); l++; r++; }
                for (int x = d.leftStart(); x < d.leftEnd(); x++) b.rows.add(row(Kind.DEL, x + 1, 0, before[x], b));
                for (int x = d.rightStart(); x < d.rightEnd(); x++) b.rows.add(row(Kind.ADD, 0, x + 1, now[x], b));
                l = d.leftEnd();
                r = d.rightEnd();
            }
            while (l < lEnd && r < now.length) { b.rows.add(row(Kind.CONTEXT, l + 1, r + 1, before[l], b)); l++; r++; }
            i = j + 1;
        }
    }

    private static Row row(Kind kind, int oldNo, int newNo, String line, FileBlock b) {
        String sign = kind == Kind.DEL ? "-" : kind == Kind.ADD ? "+" : " ";
        String gutter = String.format("%5s %5s %s ", oldNo > 0 ? oldNo : "", newNo > 0 ? newNo : "", sign);
        return new Row(kind, gutter + line, b, newNo > 0 ? newNo : Math.max(1, oldNo));
    }

    // ---------------------------------------------------------------- drawing

    private void render() {
        if (text == null || text.isDisposed()) return;
        int files = blocks.size();
        setPartName(partName(files));
        lineRows.clear();
        StringBuilder sb = new StringBuilder();
        List<StyleRange> styles = new ArrayList<>();
        List<int[]> backgrounds = new ArrayList<>();   // {line, kind}
        if (!note.isEmpty()) {
            appendLine(sb, note, new Row(Kind.NOTE, note, null, 0), styles, backgrounds);
        }
        for (FileBlock b : blocks) {
            SessionChanges.Change c = b.change;
            boolean shut = folded.contains(c.shown);
            String head = (shut ? "▸ " : "▾ ") + c.shown + "  " + c.status()
                    + "  +" + c.added + " −" + c.removed;
            b.headLine = lineRows.size();
            appendLine(sb, head, new Row(Kind.HEAD, head, b, 0), styles, backgrounds);
            b.firstRowLine = shut ? -1 : lineRows.size();
            if (shut) continue;
            for (Row r : b.rows) appendLine(sb, r.text, r, styles, backgrounds);
        }
        hoverHead = -1;
        hoverPart = HOVER_NONE;
        // The theme can style the text after the view is made, so the tints follow the
        // background it has now, not the one it had then.
        if (!text.getBackground().getRGB().equals(colorsFor)) makeColors();
        text.setRedraw(false);
        try {
            text.setText(sb.toString());
            text.setStyleRanges(styles.toArray(new StyleRange[0]));
            for (int[] bg : backgrounds) {
                Color c = bg[1] == Kind.ADD.ordinal() ? addBg : bg[1] == Kind.DEL.ordinal() ? delBg : headBg;
                if (bg[0] < text.getLineCount()) text.setLineBackground(bg[0], 1, c);
            }
        } finally {
            text.setRedraw(true);
        }
        fillList();
        updateActions();
    }

    private void appendLine(StringBuilder sb, String line, Row row, List<StyleRange> styles, List<int[]> backgrounds) {
        int start = sb.length();
        int index = lineRows.size();
        if (index > 0) { sb.append('\n'); start++; }
        sb.append(line);
        lineRows.add(row);
        switch (row.kind) {
            case HEAD -> {
                StyleRange s = new StyleRange(start, line.length(), null, null, SWT.BOLD);
                styles.add(s);
                backgrounds.add(new int[] { index, Kind.HEAD.ordinal() });
            }
            case HUNK, NOTE -> styles.add(new StyleRange(start, line.length(), dimFg, null));
            case ADD, DEL -> {
                backgrounds.add(new int[] { index, row.kind.ordinal() });
                styles.add(new StyleRange(start, Math.min(14, line.length()), row.kind == Kind.ADD ? addFg : delFg, null));
            }
            case CONTEXT -> styles.add(new StyleRange(start, Math.min(14, line.length()), dimFg, null));
        }
    }

    private void fillList() {
        list.setRedraw(false);
        try {
            list.removeAll();
            for (FileBlock b : blocks) {
                SessionChanges.Change c = b.change;
                TableItem item = new TableItem(list, SWT.NONE);
                Path name = c.path.getFileName();
                Path parent = Path.of(c.shown).getParent();
                item.setText(0, name == null ? c.shown : name.toString());
                item.setText(1, parent == null ? "" : parent.toString());
                item.setText(2, c.status());
                item.setForeground(1, dimFg);
                item.setForeground(2, "D".equals(c.status()) ? delFg : "A".equals(c.status()) ? addFg : dimFg);
                item.setImage(0, iconFor(item.getText(0)));
                item.setData(b);
            }
        } finally {
            list.setRedraw(true);
        }
    }

    /** The icon the workbench gives files of that name, made once per kind and freed with the view. */
    private Image iconFor(String fileName) {
        try {
            if (images == null) images = new LocalResourceManager(JFaceResources.getResources(), list);
            ImageDescriptor d = PlatformUI.getWorkbench().getEditorRegistry().getImageDescriptor(fileName);
            return d == null ? PlatformUI.getWorkbench().getSharedImages().getImage(ISharedImages.IMG_OBJ_FILE)
                    : images.create(d);
        } catch (Exception e) {
            return PlatformUI.getWorkbench().getSharedImages().getImage(ISharedImages.IMG_OBJ_FILE);
        }
    }

    /** "Changes: <title> (N files)", or "Session changes (N files)" for an untitled one. */
    private String partName(int files) {
        int[] cps = title.codePoints().toArray();
        String t = cps.length == 0 ? "Session changes"
                : "Changes: " + new String(cps, 0, Math.min(cps.length, TITLE_MAX)) + (cps.length > TITLE_MAX ? "…" : "");
        return t + " (" + files + " " + (files == 1 ? "file" : "files") + ")";
    }

    // ---------------------------------------------------------------- doing

    private Row rowAt(int x, int y) {
        try {
            int offset = text.getOffsetAtPoint(new org.eclipse.swt.graphics.Point(x, y));
            if (offset < 0) return null;
            int line = text.getLineAtOffset(offset);
            return line < lineRows.size() ? lineRows.get(line) : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private void goTo(FileBlock b) {
        if (b.headLine < text.getLineCount()) {
            text.setTopIndex(b.headLine);
            text.setCaretOffset(text.getOffsetAtLine(b.headLine));
        }
    }

    private void toggle(FileBlock b) {
        String key = b.change.shown;
        if (!folded.remove(key)) folded.add(key);
        render();
        goTo(blocks.stream().filter(x -> x.change.shown.equals(key)).findFirst().orElse(b));
    }

    private void openFile(Path path, int line) {
        try {
            IWorkbenchPage page = getSite().getPage();
            IFileStore store = EFS.getLocalFileSystem().getStore(path.toUri());
            if (!store.fetchInfo().exists()) return;
            IEditorPart editor = IDE.openEditorOnFileStore(page, store);
            EntityResolverHelpers.revealLine(editor, line);
        } catch (Exception e) {
            com.anthropic.claudecode.eclipse.Activator.logError("Could not open " + path, e);
        }
    }

    /** Files changed in the workspace: compare again a second later, once for the burst. */
    private void workspaceChanged(IResourceChangeEvent event) {
        if (sessionId.isEmpty()) return;
        Display d = Display.getDefault();
        if (d.isDisposed()) return;
        d.asyncExec(() -> {
            if (recountPending || text == null || text.isDisposed()) return;
            recountPending = true;
            d.timerExec(1000, () -> {
                recountPending = false;
                if (text != null && !text.isDisposed()) refresh(false);
            });
        });
    }

    // ---------------------------------------------------------------- colours

    /** Tints for added and removed lines, from the text's own background, so both themes read. */
    private void makeColors() {
        disposeColors();
        RGB bg = text.getBackground().getRGB();
        colorsFor = bg;
        boolean dark = (0.299 * bg.red + 0.587 * bg.green + 0.114 * bg.blue) < 128;
        addBg = color(mix(bg, dark ? new RGB(46, 160, 67) : new RGB(46, 160, 67), dark ? 0.22 : 0.16));
        delBg = color(mix(bg, dark ? new RGB(248, 81, 73) : new RGB(248, 81, 73), dark ? 0.22 : 0.14));
        headBg = color(mix(bg, dark ? new RGB(255, 255, 255) : new RGB(0, 0, 0), dark ? 0.07 : 0.05));
        // A step past the header's own tint, as --bg-hover is a step past --bg in the chat view.
        hoverBg = color(mix(bg, dark ? new RGB(255, 255, 255) : new RGB(0, 0, 0), dark ? 0.16 : 0.12));
        RGB fg = text.getForeground().getRGB();
        dimFg = color(mix(fg, bg, 0.45));
        addFg = color(dark ? new RGB(87, 171, 90) : new RGB(26, 127, 55));
        delFg = color(dark ? new RGB(229, 83, 75) : new RGB(207, 34, 46));
    }

    private Color color(RGB rgb) {
        Color c = new Color(rgb);
        colors.add(c);
        return c;
    }

    private void disposeColors() {
        for (Color c : colors) c.dispose();
        colors.clear();
    }

    private static RGB mix(RGB a, RGB b, double t) {
        return new RGB((int) Math.round(a.red + (b.red - a.red) * t),
                (int) Math.round(a.green + (b.green - a.green) * t),
                (int) Math.round(a.blue + (b.blue - a.blue) * t));
    }
}
