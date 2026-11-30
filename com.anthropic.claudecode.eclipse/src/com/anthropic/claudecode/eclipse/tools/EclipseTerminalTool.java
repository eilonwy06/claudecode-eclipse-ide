package com.anthropic.claudecode.eclipse.tools;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.eclipse.jface.preference.IPreferenceStore;

import com.anthropic.claudecode.eclipse.Activator;
import com.anthropic.claudecode.eclipse.Constants;
import com.anthropic.claudecode.eclipse.mcp.BypassModeTool;
import com.anthropic.claudecode.eclipse.mcp.McpTool;
import com.anthropic.claudecode.eclipse.mcp.McpToolResult;
import com.anthropic.claudecode.eclipse.ui.ClaudeCodeView;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * Works in Eclipse's own Terminal view: lists its tabs, opens one, types a command or presses
 * keys in one, and reads what one shows. The Claude Terminal is another view, and has
 * {@link ClaudeTerminalModule}.
 *
 * <p>A shell reached this way is outside Claude Code's own rules for its Bash tool, and a tab
 * may be a session on another machine. So the whole tool, reading included, is off until the
 * user allows it in the preferences ({@link Constants#PREF_ECLIPSE_TERMINAL}), which is asked
 * on every call: the list of tools a conversation got when it started does not change, and
 * this way the box counts at once. The box goes with the one that allows bypass permissions
 * mode, and the tool works only for a conversation in that mode ({@link BypassModeTool}).
 * And what is typed always names its tab; there is no "tab in front" to fall back to.
 */
public class EclipseTerminalTool implements BypassModeTool {

    /**
     * The title of the warning shown when the user ticks "Allow Eclipse Terminal control".
     * Also how {@link NativeDialogs} tells another Eclipse's, which is that user's to answer.
     */
    public static final String WARNING_TITLE = "Allow Eclipse Terminal control";

    private static final List<String> ACTIONS = List.of("list", "open", "run", "sendKeys", "read");

    private static final String DEFAULT_SHELL = "default";
    private static final String GIT_BASH = "gitBash";

    /** What Enter is in a piece given to {@link Terminals#type}: always its last character. */
    static final String ENTER = "\r";

    /** The keys this tool has beside the Claude Terminal's. */
    private static final Map<String, String> CONTROL_KEYS = controlKeys();

    private static Map<String, String> controlKeys() {
        Map<String, String> keys = new LinkedHashMap<>();
        keys.put("ctrlC", "\003");
        keys.put("ctrlD", "\004");
        return keys;
    }

    private static final int SCREEN_LINES = 60;
    private static final int MOST_SCREEN_LINES = 1000;
    private static final int MOST_KEYS = 50;

    /**
     * One tab of the Terminal view.
     *
     * @param id         names the tab to the tool, for as long as the tab is open
     * @param title      what the tab shows
     * @param connection the kind of connection, as Eclipse names it
     * @param target     what it is connected to: a shell's program, or user@host
     * @param active     whether it is the tab in front in its view
     * @param connected  whether what is typed there reaches anything
     */
    record Tab(String id, String title, String connection, String target, boolean active, boolean connected) {}

    /** Eclipse's Terminal view. Every call is safe from any thread but the UI thread. */
    interface Terminals {

        /** The tabs of every open Terminal view. */
        List<Tab> tabs();

        /** Opens a local terminal in the workspace folder, and answers with its tab's id. */
        String open(boolean gitBash) throws ToolSupport.Refusal;

        /** Types the pieces one after the other; a piece that ends in {@link #ENTER} has it
         *  pressed. False when there is no such tab or it is not connected. */
        boolean type(String tabId, List<String> pieces);

        /** The last {@code lines} lines the tab holds. Null when they cannot be read. */
        String screen(String tabId, int lines);
    }

    private final Terminals terminals;
    private final BooleanSupplier allowed;
    private final Consumer<String> log;
    /** Whether the calls this one gets were made by a conversation in bypass permissions mode. */
    private final boolean inBypassMode;

    public EclipseTerminalTool() {
        this(new EclipseTerminals(), EclipseTerminalTool::allowedByUser, ClaudeCodeView::debug);
    }

    EclipseTerminalTool(Terminals terminals, BooleanSupplier allowed, Consumer<String> log) {
        this(terminals, allowed, log, false);
    }

    private EclipseTerminalTool(Terminals terminals, BooleanSupplier allowed, Consumer<String> log,
            boolean inBypassMode) {
        this.terminals = terminals;
        this.allowed = allowed;
        this.log = log;
        this.inBypassMode = inBypassMode;
    }

    @Override
    public McpTool inBypassMode() {
        return new EclipseTerminalTool(terminals, allowed, log, true);
    }

    /** Whether the preferences allow it: its own box, and the one for the mode it works in. */
    public static boolean allowedByUser() {
        IPreferenceStore prefs = Activator.getDefault().getPreferenceStore();
        return prefs.getBoolean(Constants.PREF_LIVE_AUTO_MODE) && prefs.getBoolean(Constants.PREF_ECLIPSE_TERMINAL);
    }

    /** Whether this Eclipse has the Terminal view. */
    public static boolean available() {
        return EclipseTerminals.installed();
    }

    @Override
    public String toolName() {
        return "eclipseTerminal";
    }

    @Override
    public String description() {
        return "Work in Eclipse's own Terminal view, when the user asks for something to be done there: "
                + "its local shells, Git Bash, and SSH or other remote sessions. (Claude's own terminal "
                + "is claudeCodeEclipse's claudeTerminal.) It works only in a conversation started from "
                + "Eclipse that is in bypass permissions mode, and only while \"Allow Eclipse Terminal "
                + "control\" is ticked in Preferences > Claude Code, which only the user does. "
                + "action='list' (default) shows the open tabs, each with its id, title, kind of "
                + "connection, what it is connected to, and whether it is connected. action='open' "
                + "opens a new local terminal in the workspace folder, with the shell in 'shell'. "
                + "action='run' types 'command' into the tab with 'tabId' and presses Enter. It returns "
                + "at once, without the output: read the tab a moment later. action='read' returns the "
                + "last 'lines' lines the tab holds, with what has scrolled off above included. "
                + "action='sendKeys' presses 'keys' in the tab one after the other, with no Enter of its "
                + "own: " + String.join(", ", keyNames()) + ", or one printable character such as 'y'. "
                + "It is how a command is stopped (ctrlC) or a question it asks is answered. ctrlD at an "
                + "empty prompt ends the shell or the session. "
                + "Read a tab before typing into it. What is typed goes to whatever runs there and is "
                + "added to anything the user has already typed at its prompt, which Enter then submits "
                + "too. A tab may be on a live server: 'target' says which for a remote tab, but a local "
                + "tab where ssh was started is on that server as well, and only its screen shows it. "
                + "Never type a password or another secret.";
    }

    @Override
    public JsonObject inputSchema() {
        JsonObject props = new JsonObject();
        props.add("action", ToolSupport.choice("list (default), open, run, sendKeys, or read", ACTIONS));
        props.add("tabId", ToolSupport.prop("string", "For 'run', 'sendKeys' and 'read', which require "
                + "it: the tab, as action='list' shows it, e.g. 'terminal2'."));
        props.add("command", ToolSupport.prop("string", "For 'run': the command, on one line."));
        props.add("keys", ToolSupport.strings("For 'sendKeys': the keys to press, in order, each a "
                + "key's name or one printable character. At most " + MOST_KEYS + "."));
        props.add("lines", ToolSupport.prop("integer", "For 'read': how many of the last lines to "
                + "return, 1 to " + MOST_SCREEN_LINES + "; " + SCREEN_LINES + " when left out."));
        props.add("shell", ToolSupport.choice("For 'open': default (the shell Eclipse opens local "
                + "terminals with; used when left out) or gitBash (Git Bash, on Windows).",
                List.of(DEFAULT_SHELL, GIT_BASH)));
        return ToolSupport.schema(props);
    }

    @Override
    public McpToolResult execute(JsonObject params) {
        String action = ToolSupport.str(params, "action");
        if (action == null) action = "list";
        // Not what is typed: it can hold anything.
        String call = "[eclipseTerminal] action=" + action + " tabId=" + ToolSupport.str(params, "tabId");
        if (!allowed.getAsBoolean()) {
            log.accept(call + ": not allowed in the preferences");
            return McpToolResult.error("Eclipse Terminal control is off. Only the user can allow it, in "
                    + "Preferences > Claude Code: \"Allow bypass permissions mode\" and, under it, \"Allow "
                    + "Eclipse Terminal control\" both have to be ticked. The second one counts at once, "
                    + "also in this conversation.");
        }
        if (!inBypassMode) {
            log.accept(call + ": not confirmed as made in bypass permissions mode");
            return McpToolResult.error("Nothing confirmed that this conversation is in bypass permissions "
                    + "mode, the only mode this tool works in. If the conversation is in it already, it was not started in a way that lets Eclipse "
                    + "check: it has to be started from Eclipse while \"Allow bypass permissions mode\" is "
                    + "ticked (opening it again is enough), by a recent Claude Code, with hooks not turned off.");
        }
        try {
            McpToolResult result = switch (action) {
                case "list" -> McpToolResult.success(withTabs(new JsonObject()));
                case "open" -> open(params);
                case "run" -> run(params);
                case "sendKeys" -> sendKeys(params);
                case "read" -> read(params);
                default -> throw new ToolSupport.Refusal("Unknown action: " + action + ". Use one of: "
                        + String.join(", ", ACTIONS) + ".");
            };
            log.accept(call + ": done");
            return result;
        } catch (ToolSupport.Refusal refusal) {
            log.accept(call + ": refused");
            return McpToolResult.error(refusal.getMessage());
        }
    }

    private McpToolResult open(JsonObject params) throws ToolSupport.Refusal {
        String shell = ToolSupport.str(params, "shell");
        if (shell != null && !DEFAULT_SHELL.equals(shell) && !GIT_BASH.equals(shell)) {
            throw new ToolSupport.Refusal("Unknown shell '" + shell + "'. Use " + DEFAULT_SHELL + " or "
                    + GIT_BASH + ".");
        }
        String id = terminals.open(GIT_BASH.equals(shell));
        List<Tab> tabs = terminals.tabs();
        JsonObject out = new JsonObject();
        Tab opened = find(tabs, id);
        if (opened != null) out.add("tab", json(opened));
        out.add("tabs", json(tabs));
        return McpToolResult.success(out);
    }

    private McpToolResult run(JsonObject params) throws ToolSupport.Refusal {
        String command = command(params);
        Tab tab = connected(tab(params));
        // The command and its Enter go together, so that nothing lands between them.
        if (!terminals.type(tab.id(), List.of(command + ENTER))) {
            throw new ToolSupport.Refusal("The command could not be typed into that tab.");
        }
        JsonObject out = new JsonObject();
        out.addProperty("typed", command);
        out.add("tab", json(tab));
        return McpToolResult.success(out);
    }

    private McpToolResult sendKeys(JsonObject params) throws ToolSupport.Refusal {
        List<String> names = ToolSupport.list(params, "keys");
        if (names.isEmpty()) {
            throw new ToolSupport.Refusal("'keys' is required: the keys to press, in order. " + keyHelp());
        }
        if (names.size() > MOST_KEYS) {
            throw new ToolSupport.Refusal("At most " + MOST_KEYS + " keys go in one call.");
        }
        List<String> pieces = new ArrayList<>();
        for (String name : names) {
            String key = CONTROL_KEYS.containsKey(name) ? CONTROL_KEYS.get(name) : ClaudeTerminalModule.keyOf(name);
            if (key == null) throw new ToolSupport.Refusal("Unknown key '" + name + "'. " + keyHelp());
            pieces.add(key);
        }
        Tab tab = connected(tab(params));
        if (!terminals.type(tab.id(), pieces)) {
            throw new ToolSupport.Refusal("The keys could not be pressed in that tab.");
        }
        JsonArray pressed = new JsonArray();
        for (String name : names) pressed.add(name);
        JsonObject out = new JsonObject();
        out.add("pressed", pressed);
        out.add("tab", json(tab));
        return McpToolResult.success(out);
    }

    /** What the tab shows. A tab that has closed is read too: what it last said is there. */
    private McpToolResult read(JsonObject params) throws ToolSupport.Refusal {
        Tab tab = tab(params);
        String screen = terminals.screen(tab.id(),
                ToolSupport.integer(params, "lines", SCREEN_LINES, 1, MOST_SCREEN_LINES));
        if (screen == null) {
            throw new ToolSupport.Refusal("That tab's text could not be read in this Eclipse.");
        }
        JsonObject out = new JsonObject();
        out.addProperty("screen", screen);
        out.add("tab", json(tab));
        return McpToolResult.success(out);
    }

    /**
     * The command, which has to be one line of plain text: a line break would run the part
     * before it, and the other control characters are keys to the terminal. Only whitespace
     * is taken off its ends ({@link ToolSupport#str} drops control characters there too,
     * which have to be refused instead).
     */
    private static String command(JsonObject params) throws ToolSupport.Refusal {
        String command = params.has("command") && params.get("command").isJsonPrimitive()
                ? params.get("command").getAsString().strip() : "";
        if (command.isEmpty()) throw new ToolSupport.Refusal("'command' is required: the command to run.");
        if (command.chars().anyMatch(Character::isISOControl)) {
            throw new ToolSupport.Refusal("'command' must be one line of plain text: a line break would run "
                    + "the part before it, and the other control characters are keys to the terminal. "
                    + "Put commands together with && or ;, or run them one at a time.");
        }
        return command;
    }

    private Tab tab(JsonObject params) throws ToolSupport.Refusal {
        List<Tab> tabs = terminals.tabs();
        String open = tabs.isEmpty() ? "No Terminal tab is open; action='open' opens one."
                : "The open tabs are: " + String.join(", ", tabs.stream().map(Tab::id).toList()) + ".";
        String id = ToolSupport.str(params, "tabId");
        if (id == null) {
            throw new ToolSupport.Refusal("'tabId' is required: a tab may be on another machine, so it is "
                    + "always named. " + open);
        }
        Tab tab = find(tabs, id);
        if (tab == null) throw new ToolSupport.Refusal("No Terminal tab '" + id + "'. " + open);
        return tab;
    }

    /** {@code tab}, when it is connected: Enter in a closed terminal can connect it again. */
    private static Tab connected(Tab tab) throws ToolSupport.Refusal {
        if (!tab.connected()) {
            throw new ToolSupport.Refusal("The tab '" + tab.id() + "' is not connected: it is still "
                    + "connecting, or has closed. Nothing was typed.");
        }
        return tab;
    }

    private static List<String> keyNames() {
        List<String> names = new ArrayList<>(CONTROL_KEYS.keySet());
        names.addAll(ClaudeTerminalModule.keyNames());
        return names;
    }

    private static String keyHelp() {
        return "A key is one of: " + String.join(", ", keyNames()) + ", or one printable character.";
    }

    private static Tab find(List<Tab> tabs, String id) {
        for (Tab tab : tabs) if (tab.id().equals(id)) return tab;
        return null;
    }

    private JsonObject withTabs(JsonObject out) {
        out.add("tabs", json(terminals.tabs()));
        return out;
    }

    private static JsonArray json(List<Tab> tabs) {
        JsonArray out = new JsonArray();
        for (Tab tab : tabs) out.add(json(tab));
        return out;
    }

    private static JsonObject json(Tab tab) {
        JsonObject o = new JsonObject();
        o.addProperty("id", tab.id());
        o.addProperty("title", tab.title());
        o.addProperty("connection", tab.connection());
        o.addProperty("target", tab.target());
        o.addProperty("active", tab.active());
        o.addProperty("connected", tab.connected());
        return o;
    }
}
