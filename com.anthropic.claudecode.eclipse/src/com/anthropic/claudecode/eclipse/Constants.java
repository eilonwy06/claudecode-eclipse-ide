package com.anthropic.claudecode.eclipse;

import java.util.concurrent.TimeUnit;

import org.eclipse.jface.preference.IPreferenceStore;

public final class Constants {

    public static final String PLUGIN_ID = "com.anthropic.claudecode.eclipse";
    public static final String MCP_VERSION = "2024-11-05";
    public static final String LOCK_FILE_VERSION = "0.2.0";
    public static final String IDE_NAME = "Eclipse";

    public static final int PORT_RANGE_MIN = 10000;
    public static final int PORT_RANGE_MAX = 65535;

    // Legacy key "autoStart": now controls auto-opening a Claude Terminal on Eclipse launch.
    // (The MCP server always starts unconditionally, so this no longer gates the server.)
    public static final String PREF_AUTO_START = "autoStart";
    public static final String PREF_PORT_MIN = "portMin";
    public static final String PREF_PORT_MAX = "portMax";
    public static final String PREF_CLAUDE_CMD = "claudeCommand";
    public static final String PREF_CLAUDE_ARGS = "claudeArguments";
    public static final String PREF_LOG_LEVEL = "logLevel";
    public static final String PREF_TRACK_SELECTION = "trackSelection";
    /** Save a file's unsaved changes before Claude reads, edits or writes it, in both views
     *  (tools/SaveBeforeTool, through Claude Code's PreToolUse hook). */
    public static final String PREF_SAVE_BEFORE_TOOLS = "saveBeforeTools";
    public static final String PREF_TERMINAL_POSITION = "terminalPosition";
    public static final String PREF_DEBUG_MODE = "debugMode";

    /** Start every Claude Code conversation, and every Claude Terminal session, with
     *  Remote Control already on. */
    public static final String PREF_REMOTE_CONTROL_STARTUP = "remoteControlOnStartup";

    /** Launch conversations able to enter Auto mode, so switching to it applies to the
     *  running Claude instead of restarting it. On by default. It also lets a phone or
     *  claude.ai put a Remote Control conversation into Auto, where tools run without
     *  asking here; turning it off means Auto is a launch-time choice again, so
     *  switching to or from it restarts the conversation's Claude. A Claude Terminal
     *  session is launched the same way: able to be switched into that mode, not in it. */
    public static final String PREF_LIVE_AUTO_MODE = "liveAutoMode";

    /** Whether the eclipseTerminal tool may work in Eclipse's own Terminal view: open a
     *  terminal, run commands, press keys and read what is shown, remote sessions included.
     *  Off by default, and read on every call of the tool. Counts only while
     *  {@link #PREF_LIVE_AUTO_MODE} is on, and is unticked when that is. The tool works only
     *  for a conversation in bypass permissions mode (see mcp.BypassModeTool). */
    public static final String PREF_ECLIPSE_TERMINAL = "eclipseTerminalControl";

    /** Whether the warning shown when {@link #PREF_ECLIPSE_TERMINAL} is ticked was told not
     *  to be shown again. Hides only the warning (see ui.EclipseTerminalWarning). */
    public static final String PREF_ECLIPSE_TERMINAL_WARNING_HIDDEN = "eclipseTerminalWarningHidden";

    /** The permission mode a conversation starts in, in the Claude Code view and the
     *  Claude Terminal: a value of the VS Code extension's setting of the same name, empty
     *  for unset. Read through ui.InitialPermissionMode, which also keeps bypass permissions
     *  from being started in while {@link #PREF_LIVE_AUTO_MODE} is off. */
    public static final String PREF_INITIAL_PERMISSION_MODE = "initialPermissionMode";

    /** After how many days without activity the Claude Code view's history files a
     *  conversation under "Archived sessions": 1, 2, 7 or 14, and 0 for never. The VS Code
     *  extension's setting of the same name; the rules are in the core's archive.rs. */
    public static final String PREF_ARCHIVE_INACTIVE_SESSIONS = "archiveInactiveSessions";

    /** Set once the user has been told that conversations were archived automatically, so
     *  they are told only the first time (per-workspace). */
    public static final String PREF_ARCHIVE_NOTICE_SHOWN = "archiveNoticeShown";

    /** Whether a new conversation starts with extended thinking on. In the Claude
     *  Terminal, off is passed to the CLI as a setting and on is left to the CLI, whose
     *  own default it is (see ui.TerminalLaunchArgs#applyThinking). */
    public static final String PREF_THINKING_DEFAULT = "thinkingOnByDefault";

    /** Use the Claude Terminal exclusively: the Claude Code view, and every command,
     *  menu entry and key binding that belongs to it, is taken out of the workbench, and
     *  whatever would still open it opens the Terminal instead. Off by default. */
    public static final String PREF_TERMINAL_ONLY = "terminalOnly";

    /** Give a Claude Terminal session the plug-in's tools (build, run, tests, …) by
     *  naming the plug-in's server on its command line, as the Claude Code view's own
     *  launch does. The IDE link alone shows the model two tools at most, whatever the
     *  server lists. On by default. */
    public static final String PREF_TERMINAL_MCP_TOOLS = "terminalMcpTools";

    /** The same for the Claude Code view's conversations: whether their launch names the
     *  plug-in's server. Reaches the ones started after it changes, as the Terminal's does.
     *  On by default. */
    public static final String PREF_GUI_MCP_TOOLS = "guiMcpTools";

    /** Whether the Claude Code view starts in Focus view. Off by default; the Command menu,
     *  Toggle Focus View and its key switch it while the view is open. */
    public static final String PREF_FOCUS_VIEW_DEFAULT = "focusViewDefault";

    /** Whether the Claude Code view uses the new look: {@link #LOOK_AUTO} (the default, the look
     *  the plug-in shows by default, which is the classic one), {@link #LOOK_ON} or
     *  {@link #LOOK_OFF}. Applies at once to an open view. */
    public static final String PREF_GUI_LOOK = "guiLook";
    public static final String LOOK_AUTO = "auto";
    public static final String LOOK_ON = "on";
    public static final String LOOK_OFF = "off";

    /** Dictation in the Claude Code view's composer: the mic button and its key binding.
     *  On by default; off removes both. */
    public static final String PREF_DICTATION_ENABLED = "dictationEnabled";

    /** What a permission card in the Claude Code view offers for editing: a Bash or PowerShell
     *  card's command in an editable box, and a Write or Edit's proposed side of its diff
     *  preview; what was edited is what runs. Off by default: the command is shown read-only,
     *  in the card's question, and the diff preview is read-only, as before either could be edited. */
    public static final String PREF_EDITABLE_PERMISSION_CARDS = "editablePermissionCards";

    /** Debug-only, macOS-only: offer dictation on macOS, where it is otherwise withheld
     *  because macOS silently denies the microphone to Eclipse.app. Counts only while Debug
     *  mode and {@link #PREF_DICTATION_ENABLED} are also on, and is unticked whenever either
     *  is turned off. */
    public static final String PREF_DICTATION_MACOS = "dictationMacOS";

    /** Initial state of the Scroll Lock toolbar toggle for a newly created view instance —
     *  a configured default, not a remembered last state. Shared by both the Claude Code
     *  (GUI) view (ClaudeGuiView#createToolBar, one view-wide toggle) and the Claude
     *  Terminal view (ClaudeCliView#configureActionBars, applied to each new tab's own
     *  TerminalSession — see the per-tab isScrollLock/setScrollLock there). */
    public static final String PREF_SCROLL_LOCK_DEFAULT = "scrollLockDefault";

    /** In the Claude Code (GUI) view, while Scroll Lock is armed, still jump to the bottom
     *  for the user's OWN deliberate actions (sending a message, answering an approval or
     *  question card) and when Claude raises a NEW approval or question card, rather than
     *  holding through those too. A card timing out on its own is NOT one of these — that
     *  was never forced even before Scroll Lock existed. Off matches the plugin's current
     *  upstream behavior.
     *
     *  <p>GUI view only by design — Terminal's Scroll Lock is TM Terminal's own viewport
     *  freeze, with no "user sent input" seam to hook a bypass onto. */
    public static final String PREF_SMART_SCROLL_LOCK = "smartScrollLock";

    /** How the Claude Code view starts a tool's input, output and diff cards: not shown at
     *  all ({@link #TOOL_CARDS_HIDDEN}, only the tool line, whose arrow brings them back),
     *  down to one line each ({@link #TOOL_CARDS_COLLAPSED}), a handful of lines
     *  ({@link #TOOL_CARDS_PREVIEW}, how they looked before this setting existed), or in
     *  full ({@link #TOOL_CARDS_EXPANDED}). This is the default for every tool; a kind of tool
     *  listed in {@link #TOOL_CARD_TYPES} can have its own, kept under
     *  {@link #PREF_TOOL_CARD_MODE_PREFIX} + its id (empty meaning "the default"). Applies to
     *  cards created afterwards; each card can still be changed from its own controls. GUI
     *  view only — the Terminal has no cards. */
    public static final String PREF_TOOL_CARD_MODE = "toolCardMode";
    public static final String PREF_TOOL_CARD_MODE_PREFIX = "toolCardMode.";
    /** The kinds of tool with a start mode of their own: {id, label}. The ids are what
     *  claudegui's chat.js (toolCardType) sorts tools into. */
    public static final String[][] TOOL_CARD_TYPES = {
        { "bash", "Bash commands" },
        { "edits", "File edits (Edit, Write, …)" },
        { "search", "Search results (Grep, Glob, …)" },
        { "agent", "Agents (Agent, Task)" },
        { "web", "Web (WebFetch, WebSearch)" },
        { "questions", "Questions (AskUserQuestion)" },
    };
    public static final String TOOL_CARDS_HIDDEN = "hidden";
    public static final String TOOL_CARDS_COLLAPSED = "collapsed";
    public static final String TOOL_CARDS_PREVIEW = "preview";
    public static final String TOOL_CARDS_EXPANDED = "expanded";

    /** Give the Claude Terminal a persistent vertical scrollbar instead of the theme's overlay
     *  (auto-hiding) one. An overlay scrollbar is painted ON TOP of the terminal canvas and
     *  fades out after scrolling; GTK then damages exactly the strip it occupied, and SWT
     *  drops that draw event as a spurious scrollbar redraw (Scrollable#gtk_draw, SWT bug
     *  546248), so the NO_BACKGROUND terminal canvas never repaints those columns — they
     *  flicker while the bar fades and go blank/stale afterwards. A persistent scrollbar sits
     *  BESIDE the canvas, so the strip is never damaged and the column count accounts for it.
     *
     *  <p>Only ever offered where the platform actually uses overlay scrollbars — see
     *  ClaudePreferencePage#overlayScrollbarsInUse; setting it has no effect elsewhere. */
    public static final String PREF_CLI_PERSISTENT_SCROLLBAR = "cliPersistentScrollbar";

    /** Set once the user dismisses the Ctrl+Click hint bar in the Claude Terminal view (per-workspace). */
    public static final String PREF_CLI_CTRLCLICK_HINT_DISMISSED = "cliCtrlClickHintDismissed";

    /** Set once the one-time "this sends /rename to the prompt" tooltip has been shown for
     *  double-click tab renaming in the Claude Terminal view (per-workspace). */
    public static final String PREF_CLI_RENAME_HINT_SHOWN = "cliRenameHintShown";

    public static final String PREF_HTTP_PROXY = "httpProxy";
    public static final String PREF_HTTPS_PROXY = "httpsProxy";
    public static final String PREF_NO_PROXY = "noProxy";

    // ── Decision-card timeouts ───────────────────────────────────────────────
    // How long each kind of blocking "waiting on the user" card (permission
    // approval, AskUserQuestion, diff review) waits before giving up and
    // resolving on its own. Each is one of TIMEOUT_MODE_DEFAULT/_NEVER/_CUSTOM
    // plus a *_SECONDS value; TIMEOUT_MODE_DEFAULT reproduces the plugin's
    // longstanding hardcoded 30-minute wait for that card.
    public static final String PREF_APPROVAL_TIMEOUT_MODE = "approvalTimeoutMode";
    public static final String PREF_APPROVAL_TIMEOUT_SECONDS = "approvalTimeoutSeconds";
    public static final String PREF_QUESTION_TIMEOUT_MODE = "questionTimeoutMode";
    public static final String PREF_QUESTION_TIMEOUT_SECONDS = "questionTimeoutSeconds";
    public static final String PREF_DIFF_REVIEW_TIMEOUT_MODE = "diffReviewTimeoutMode";
    public static final String PREF_DIFF_REVIEW_TIMEOUT_SECONDS = "diffReviewTimeoutSeconds";

    /** Use the plugin's longstanding default wait (currently 30 minutes) for this card. */
    public static final String TIMEOUT_MODE_DEFAULT = "default";
    /** Wait indefinitely (in practice: a very long ceiling — see resolveTimeoutSeconds). */
    public static final String TIMEOUT_MODE_NEVER = "never";
    /** Wait exactly the paired *_SECONDS preference. */
    public static final String TIMEOUT_MODE_CUSTOM = "custom";

    /** The wait every decision-card timeout has always used, preserved as the default. */
    public static final int DEFAULT_DECISION_TIMEOUT_SECONDS = 30 * 60;

    // ── Claude Terminal status bar (statusLine) ─────────────────────────────
    /** Master switch: inject the statusLine and show the per-tab status bar. */
    public static final String PREF_STATUSLINE_ENABLED = "statuslineEnabled";
    /** Per-element visibility toggles (apply live in the bar render path). */
    public static final String PREF_STATUSLINE_SHOW_MODEL = "statuslineShowModel";
    public static final String PREF_STATUSLINE_SHOW_EFFORT = "statuslineShowEffort";
    public static final String PREF_STATUSLINE_SHOW_THINKING = "statuslineShowThinking";
    public static final String PREF_STATUSLINE_SHOW_CONTEXT = "statuslineShowContext";
    public static final String PREF_STATUSLINE_SHOW_COST = "statuslineShowCost";
    public static final String PREF_STATUSLINE_SHOW_SESSION_5H = "statuslineShowSession5h";
    /** Show "(resets in ...)" next to the Session meter — the reset epoch lands in the
     *  same process-wide {@code ClaudeStatusStore} regardless of which view's data
     *  channel supplied it, so this applies in both views. */
    public static final String PREF_STATUSLINE_SHOW_SESSION_5H_RESET = "statuslineShowSession5hReset";
    public static final String PREF_STATUSLINE_SHOW_WEEKLY = "statuslineShowWeekly";
    /** Show "(resets in ...)" next to the Weekly meter (see PREF_STATUSLINE_SHOW_SESSION_5H_RESET). */
    public static final String PREF_STATUSLINE_SHOW_WEEKLY_RESET = "statuslineShowWeeklyReset";
    /** Claude's idle re-run timer for the statusLine command, in seconds. */
    public static final String PREF_STATUSLINE_REFRESH_SECONDS = "statuslineRefreshSeconds";

    /** Show the time above each of your own messages and above each of Claude's replies,
     *  in the Claude Code view — live and loaded history both, in local time (the record
     *  itself is UTC; see {@code load_session_history} in {@code session.rs}), with the
     *  full date and time as a tooltip. Off by default:
     *  the same information is already one hover away in the History panel's own
     *  per-session time, so this trades a bit of vertical space for always-visible detail. */
    public static final String PREF_HISTORY_SHOW_TIMESTAMPS = "historyShowTimestamps";
    /** When the New Look shows those times: {@link #TIME_DISPLAY_HOVER} (the default, as the VS
     *  Code extension's new look does: on the message pointed at, and on the newest reply) or
     *  {@link #TIME_DISPLAY_ALWAYS}. The classic look always shows them. */
    public static final String PREF_TIME_DISPLAY = "messageTimeDisplay";
    public static final String TIME_DISPLAY_HOVER = "hover";
    public static final String TIME_DISPLAY_ALWAYS = "always";

    /** Hide the root ("supertab") directory row entirely, in the Claude Code view —
     *  no picker, no per-session show/hide toggle (supertabsVisible), nothing. For a
     *  user who only ever works in one folder, the row (plus the toggle's own collapsed
     *  #cwd-row stand-in) is pure vertical space spent on a feature they never use. Off
     *  by default: multi-root conversations are the new upstream behavior, and this is
     *  an opt-out, not the other way around. */
    public static final String PREF_HIDE_ROOT_DIRECTORIES_ROW = "hideRootDirectoriesRow";

    /** Hide what was said above the last compaction of a conversation, in the Claude Code
     *  view: once compacted, Claude has only the summary of it. On by default, the way
     *  the VS Code extension shows a compacted conversation that is opened again. Off,
     *  those messages are kept under one "Messages before compaction" line that expands
     *  to show them as they were. Either way nothing is removed from the conversation,
     *  and it applies the moment a compaction finishes as well as on reopening. */
    public static final String PREF_HIDE_BEFORE_COMPACTION = "hideMessagesBeforeCompaction";

    /** Continue After Reload: a conversation restored when Eclipse starts again finishes the
     *  step Eclipse's closing cut off — the CLI re-runs that turn when it was interrupted, and
     *  nothing happens when it had finished or the user had stopped it. On by default. */
    public static final String PREF_CONTINUE_AFTER_RELOAD = "continueAfterReload";
    /** Per conversation, how many times its turn has been re-run since the user last sent in
     *  it (the key ends in the session id). Two, and it is not re-run again: a turn that takes
     *  Eclipse down each time must not do so forever. */
    public static final String PREF_CONTINUE_RERUNS_PREFIX = "continueAfterReload.reruns.";
    public static final int CONTINUE_MAX_RERUNS = 2;

    // ── Spinner verbs ───────────────────────────────────────────────────────
    // Which optional slices of the working-indicator gerund list are in rotation.
    // Each names a membership set over the single master list in working.js
    // (VERB_SETS there); a word rotates when it belongs to no set, or to at least
    // one enabled set. The Claude Code view applies them on page load and on view
    // activation; the Terminal mirrors the same choice into the CLI's own spinner
    // through the spinnerVerbs key of the injected --settings file (SpinnerVerbs),
    // which binds at launch, so a change there reaches the next tab.
    public static final String PREF_SPINNER_DEPRECATED = "spinnerVerbsDeprecated";
    public static final String PREF_SPINNER_PACK_ONE = "spinnerVerbsPackOne";
    public static final String PREF_SPINNER_PACK_TWO = "spinnerVerbsPackTwo";
    public static final String PREF_SPINNER_PACK_THREE = "spinnerVerbsPackThree";
    public static final String PREF_SPINNER_DANK = "spinnerVerbsDank";
    public static final String PREF_SPINNER_VIBECODER = "spinnerVerbsVibecoder";
    /**
     * Whether the user's own spinnerVerbs from ~/.claude/settings.json join the Claude Code
     * view's rotation. Defaults on, matching what the Terminal does with them anyway.
     * <p>
     * The Claude Code view is the only place this can act. The Terminal's spinner belongs to
     * the CLI, which unions the verbs array across every settings scope rather than letting
     * the highest one win, so the user's own words are in that rotation whether we name them
     * or not — verified in the CLI's merge customizer; see SpinnerVerbs#settingsJson.
     */
    public static final String PREF_SPINNER_CUSTOM = "spinnerVerbsCustom";

    public static final String DEFAULT_CLAUDE_CMD = "claude";

    public static final String IMG_CLEAR_REFRESH = "clear_co";
    public static final String IMG_NEW_CLI_SESSION = "new_cli_session";
    public static final String IMG_SCROLL_LOCK = "scroll_lock";
    public static final String IMG_SESSION_HISTORY = "session_history";

    /**
     * A ceiling used for {@link #TIMEOUT_MODE_NEVER}: none of the three decision-card
     * waits are guaranteed to be released early if their tab/view/editor closes while
     * the card is pending (the CompletableFuture just sits there), so a truly unbounded
     * {@code future.get()} could wedge that worker thread — and the CLI call it's
     * servicing — forever. 30 days is "never" for any human waiting on a prompt, while
     * still guaranteeing the thread eventually unblocks.
     */
    private static final long NEVER_TIMEOUT_SECONDS = TimeUnit.DAYS.toSeconds(30);

    /**
     * Resolves one of the three decision-card timeout preference pairs (mode + custom
     * seconds) to the number of seconds to actually wait.
     */
    public static long resolveTimeoutSeconds(IPreferenceStore store, String modeKey, String secondsKey) {
        String mode = store.getString(modeKey);
        if (TIMEOUT_MODE_NEVER.equals(mode)) {
            return NEVER_TIMEOUT_SECONDS;
        }
        if (TIMEOUT_MODE_CUSTOM.equals(mode)) {
            return store.getInt(secondsKey);
        }
        return DEFAULT_DECISION_TIMEOUT_SECONDS;   // TIMEOUT_MODE_DEFAULT, or unrecognized/unset
    }

    // ── Claude Code (GUI) working roots ─────────────────────────────────────
    /**
     * Folders the user has agreed to let Claude Code run in, from the GUI's trust
     * window. Stored as a newline-separated list of absolute paths.
     *
     * <p>The plugin's own record. The grant is ALSO mirrored into the CLI's
     * {@code ~/.claude.json} so the Claude Terminal doesn't ask again, but that mirror
     * is best effort — this preference is what the GUI actually honours, and it works
     * whether or not the CLI has ever run. See {@code TrustStore}.
     */
    public static final String PREF_TRUSTED_ROOTS = "trustedRoots";

    private Constants() {}
}
