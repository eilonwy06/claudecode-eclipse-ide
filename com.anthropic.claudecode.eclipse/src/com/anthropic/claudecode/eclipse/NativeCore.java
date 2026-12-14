package com.anthropic.claudecode.eclipse;

/**
 * JNI bridge to the Rust native core library (claude_eclipse_core).
 *
 * The library handles:
 *   - HTTP + SSE server (tokio + axum)
 *   - MCP / JSON-RPC 2.0 protocol
 *   - Lock-file management
 *   - Chat process manager
 *
 * Every heavy computation lives in Rust.  Java is responsible only for:
 *   - Eclipse API calls (editors, workspace, resources, SWT)
 *   - Loading the native library and wiring up callbacks
 */
public final class NativeCore {

    private NativeCore() {}

    static {
        loadNativeLibrary();
    }

    /**
     * Loads the native library.  Tries OSGi's Bundle-NativeCode resolution
     * first, then falls back to extracting the library out of the bundle's
     * classpath resources into a temp file.
     *
     * This comment used to say the fallback was the reliable path on Linux and
     * macOS because resolution "may fail when the class is initialized on a
     * non-OSGi worker thread".  That was the wrong diagnosis of a real symptom.
     * Every Bundle-NativeCode clause ended in a \ borrowed from Java source
     * style; manifests continue on a newline plus one space and treat no
     * character as an escape, so unfolding left the \ inside the value.  The
     * osname attribute therefore parsed under the name "\ osname" and came back
     * null on all nine clauses, matching fell to processor alone, the first
     * x86-64 clause won on every OS, and a Linux or macOS JVM was handed the
     * Windows .dll -- which failed here, silently, leaving the fallback to do
     * the real work.  The header was corrected 2026-09-05.
     *
     * The fallback stays, and is still load-bearing: it is what serves any
     * caller outside a running framework, such as a test harness loading this
     * class straight off the classpath.
     */
    private static void loadNativeLibrary() {
        try {
            System.loadLibrary("claude_eclipse_core");
            return;
        } catch (UnsatisfiedLinkError ignored) {}

        String resourcePath = nativeResourcePath();
        if (resourcePath == null) {
            throw new UnsatisfiedLinkError(
                "Unsupported platform for native library: "
                + System.getProperty("os.name") + "/" + System.getProperty("os.arch"));
        }
        try (java.io.InputStream in = NativeCore.class.getResourceAsStream(resourcePath)) {
            if (in == null) {
                throw new UnsatisfiedLinkError(
                    "Native library not found in bundle resources: " + resourcePath);
            }
            String suffix = resourcePath.substring(resourcePath.lastIndexOf('.'));
            java.nio.file.Path tmp =
                java.nio.file.Files.createTempFile("claude_eclipse_core", suffix);
            tmp.toFile().deleteOnExit();
            java.nio.file.Files.copy(in, tmp,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            System.load(tmp.toAbsolutePath().toString());
        } catch (java.io.IOException e) {
            throw new UnsatisfiedLinkError(
                "Failed to extract native library from bundle: " + e.getMessage());
        }
    }

    private static String nativeResourcePath() {
        String os   = System.getProperty("os.name",  "").toLowerCase(java.util.Locale.ROOT);
        String arch = System.getProperty("os.arch",  "").toLowerCase(java.util.Locale.ROOT);
        String dir  = nativeArchDir(arch);
        if (dir == null) return null;
        if (os.contains("linux")) return "/native/linux/" + dir + "/libclaude_eclipse_core.so";

        // Linux is the only riscv64 build, because Eclipse itself publishes a
        // riscv64 IDE for Linux and for nothing else.  Without this guard a
        // riscv64 JVM on any other OS resolves to a path that cannot exist --
        // native/windows/riscv64/ and friends -- and fails in System.load()
        // rather than reporting the platform as unsupported.
        if ("riscv64".equals(dir)) return null;

        if (os.contains("win"))     return "/native/windows/" + dir + "/claude_eclipse_core.dll";
        if (os.contains("mac"))     return "/native/macos/"   + dir + "/libclaude_eclipse_core.dylib";
        if (os.contains("freebsd")) return "/native/freebsd/" + dir + "/libclaude_eclipse_core.so";
        return null;
    }

    /**
     * Maps {@code os.arch} onto a bundled native directory, or null when no
     * build exists for that architecture.
     *
     * Returning null matters.  Defaulting an unrecognized architecture to
     * x86_64 hands a ppc64le or s390x JVM an x86-64 binary that extracts
     * successfully and then fails inside {@code System.load()}, instead of
     * reporting the platform as unsupported.
     *
     * This maps the architecture alone; which OS/arch pairs actually ship is
     * decided by the caller, which is where riscv64 is confined to Linux.
     */
    private static String nativeArchDir(String arch) {
        switch (arch) {
            case "aarch64": case "arm64":  return "aarch64";
            case "amd64":   case "x86_64": return "x86_64";
            case "riscv64":                return "riscv64";
            default:                       return null;
        }
    }

    // ── Server lifecycle ──────────────────────────────────────────────────────

    /** Allocates a new Server. Returns an opaque native handle. */
    public static native long serverCreate(int portMin, int portMax);

    /** Allocates a new Server with preferred port and auth token for restart. */
    public static native long serverCreateWithConfig(int portMin, int portMax,
                                                      int preferredPort, String authToken);

    /** Starts the server. Returns the bound port, or 0 on failure. */
    public static native int serverStart(long handle);

    /**
     * Stops the server and frees its native memory.
     * The handle MUST NOT be used after this call.
     */
    public static native void serverStop(long handle);

    /** Returns the port the server is listening on (0 if not started). */
    public static native int serverGetPort(long handle);

    /** Returns the auth token for this server instance. */
    public static native String serverGetAuthToken(long handle);

    /** Broadcasts a JSON string to every connected SSE client. */
    public static native void serverBroadcast(long handle, String json);

    /** Returns the number of currently connected SSE clients. */
    public static native int serverGetClientCount(long handle);

    /**
     * Notifies the native server of a selection change. Lines are 1-based editor labels and
     * columns are 0-based offsets within their line (the CLI treats an end column of 0 as
     * "selection stops before this line"). Rust debounces 50 ms then broadcasts a
     * selection_changed notification to all SSE clients.
     */
    public static native void serverNotifySelection(long handle, String filePath, String text,
                                                    int startLine, int endLine,
                                                    int startColumn, int endColumn, boolean isEmpty);

    /**
     * Registers the Java object that handles MCP tool calls.
     * Rust will call {@link ToolCallback#executeEclipseTool} on every tools/call request.
     */
    public static native void registerToolCallback(long serverHandle, ToolCallback callback);

    /** Callback invoked from a Rust worker thread for every MCP tool call. */
    public interface ToolCallback {
        /**
         * Execute an Eclipse MCP tool and return the JSON result.
         *
         * @param toolName  e.g. "openFile"
         * @param argsJson  JSON object string of the tool arguments
         * @return          JSON string matching McpToolResult.toJson()
         */
        String executeEclipseTool(String toolName, String argsJson);

        /**
         * The same, for a call confirmed as made by a conversation in bypass permissions
         * mode. A method of its own because nothing a client sends can choose it, and a
         * library from before it never calls it.
         */
        String executeEclipseToolInBypassMode(String toolName, String argsJson);
    }

    /**
     * Registers the Java object that handles Claude statusLine updates.
     * Rust calls {@link StatusCallback#onStatusUpdate} for every POST to /statusline.
     * This is a dedicated channel, independent of the MCP {@link ToolCallback} above.
     */
    public static native void registerStatusCallback(long serverHandle, StatusCallback callback);

    /** Callback invoked from a Rust worker/OS thread for every statusLine update. */
    public interface StatusCallback {
        /**
         * Deliver a Claude statusLine JSON document to the tab identified by {@code tabToken}.
         * Called from a Rust worker/OS thread (NOT the UI thread).
         *
         * @param tabToken   the per-tab routing token minted at launch
         * @param statusJson the raw statusLine JSON Claude piped to the forwarder
         */
        void onStatusUpdate(String tabToken, String statusJson);
    }

    // ── Lock file ─────────────────────────────────────────────────────────────

    /**
     * Writes ~/.claude/ide/{port}.lock.
     *
     * @param projectPathsJson  JSON array string of workspace/project paths
     */
    public static native void lockFileWrite(int port, String authToken,
                                            String workspaceRoot, String projectPathsJson);

    /** Removes the lock file created by the most recent {@link #lockFileWrite} call. */
    public static native void lockFileRemove();

    // ── Chat process manager ──────────────────────────────────────────────────

    /** Creates a new ChatManager. Returns an opaque native handle. */
    public static native long chatCreate();

    /**
     * Registers streaming event callbacks on this chat manager.
     * Must be called before the first {@link #chatSendMessage}.
     */
    public static native void chatRegisterCallbacks(long handle, ChatCallbacks callbacks);

    /**
     * Sends a user message.  Returns immediately; events arrive via {@link ChatCallbacks}.
     *
     * @param claudeCmd      path / name of the claude executable
     * @param workspaceRoot  working directory for the process
     * @param mcpPort        port of the local MCP server
     * @param mcpAuthToken   auth token for the local MCP server
     */
    public static native void chatSendMessage(long handle, String message,
                                              String claudeCmd, String workspaceRoot,
                                              int mcpPort, String mcpAuthToken,
                                              String resumeId, String permMode, String effort,
                                              String model, String thinking,
                                              boolean ultracode,
                                              String imagesJson);

    /**
     * Cancels the current turn. Legacy mode kills the claude process; persistent
     * mode sends an interrupt over the control channel and the process survives.
     */
    public static native void chatCancel(long handle);

    /** Cancels the current turn and clears session state (disables -c flag). */
    public static native void chatResetSession(long handle);

    /**
     * Drops the live conversation process but KEEPS the conversation, so the next
     * send re-spawns with {@code --resume} and rebuilds context from the
     * transcript on disk. Call after editing that transcript (see
     * {@link #sessionDeleteMessage}): a live process holds its own copy of the
     * conversation, so a deleted message would otherwise stay in context.
     */
    public static native void chatRestartProcess(long handle);

    /** Frees the native memory for this chat manager. */
    public static native void chatDestroy(long handle);

    /**
     * Runs the CLI's own {@code /usage} command and returns the account-global
     * subscription limits as statusLine-schema JSON
     * ({@code {"rate_limits":{"five_hour":{"used_percentage":44},…}}}), or an
     * empty string when they can't be determined. Feed the result straight to
     * {@code ClaudeStatusStore.acceptStatusLine}.
     *
     * <p><b>Blocking</b> — spawns a whole {@code claude} process, measured at
     * <b>~7s</b>, so never call it on the UI thread. It costs the user's quota
     * nothing: the CLI answers {@code /usage} locally with no API call
     * ({@code <synthetic>} model, $0, zero tokens). It runs in an isolated temp
     * directory whose transcripts are purged afterwards, and the session is
     * stamped {@code sdk-cli}, so it reaches neither the plugin's session list
     * nor the CLI's {@code /resume} picker.
     *
     * <p>{@code workspaceRoot} is accepted for signature symmetry with the other
     * native calls but is deliberately unused — {@code /usage} is account-global,
     * and running in the workspace is exactly what would pollute its sessions.
     *
     * <p>This is the Claude GUI's own source for the Session/Weekly segments —
     * the CLI statusLine (the other producer, via {@code ClaudeStatusStore})
     * only ever fires for Terminal tabs.
     */
    public static native String fetchUsage(String claudeCmd, String workspaceRoot);

    /**
     * Renames the live conversation on this manager's persistent process via the
     * CLI's {@code rename_session} control request (writes a shared
     * {@code custom-title} event, same as VSCode). Returns false when the manager
     * has no live process on {@code sessionId} — fall back to
     * {@link #sessionRename(String, String, String, String)}.
     */
    public static native boolean chatRenameSession(long handle, String sessionId, String title);

    /**
     * Stops one specific background agent (an Agent/Task tool call with
     * run_in_background) via its own internal task id — a DIFFERENT id from the
     * tool_use id that identifies its top-level tool line ({@link ChatCallbacks#onToolStart}'s
     * own "id"). The wire shape of this control request was confirmed empirically,
     * not documented in any public Claude Agent SDK reference at the time this was
     * written. Returns false when there's no live process to send it to.
     */
    public static native boolean chatStopTask(long handle, String taskId);

    /**
     * Switches the permission mode of this manager's live process via the CLI's
     * {@code set_permission_mode} control request, so a mid-conversation change
     * applies without respawning. Returns false when there's no live process — the
     * next spawn passes the mode as {@code --permission-mode} anyway.
     */
    public static native boolean chatSetPermissionMode(long handle, String mode);

    /**
     * Writes one uploaded document out of a transcript to a file and returns its path,
     * or {@code ""} when it isn't there — what a reloaded conversation's attachment chip
     * opens. {@code index} counts the document blocks of message {@code messageUuid}, as
     * {@link #sessionLoad} numbered them. Blocking, and the file can be large: call it
     * off the UI thread.
     *
     * <p>The contents deliberately do not travel with the loaded conversation: a
     * transcript keeps every uploaded file in full, and carrying them into the webview
     * would freeze the view on a conversation holding a big one.
     */
    public static native String sessionDocumentFile(String workspaceRoot, String sessionId,
                                                    String messageUuid, int index);

    /**
     * The composer's {@code @} list for {@code query} under {@code root}: a JSON array of
     * {@code {path,name,type}} rows, {@code type} being {@code file}, {@code directory} or
     * {@code browser}. An empty query lists everything. The files come first and the
     * browser tabs (only when {@code withBrowser}) after them, except while the typed word
     * could still become {@code browser:}, when the tabs lead. The tabs come from the last
     * lookup, so this never waits on Chrome, except for a word starting {@code browser:},
     * which asks it (the first time, that starts the CLI's Chrome MCP server). Blocking
     * (a folder walk): call off the UI thread.
     */
    public static native String listMentions(String root, String claudeCmd, String query, boolean withBrowser);

    /**
     * Which of the {@code @} list's files a dropped file is, as its path under {@code root}, or an
     * empty string when it is none of them. A page sees a dropped file's name, size and time of last
     * write but not where it lives, so a listed file of that name must also have that size and have
     * been written within two seconds of that time. Blocking (it may walk the folder): call off the
     * UI thread.
     */
    public static native String projectFileFor(String root, String name, long size, long modifiedMs);

    /**
     * Takes the browser back out of this manager's conversation, telling the model it is
     * gone; {@link ChatCallbacks#onBrowserState} reports it disconnected. Returns whether it
     * was on.
     */
    public static native boolean chatDisableChrome(long handle);

    /**
     * Whether the CLI is signed in with a claude.ai account, which Claude in Chrome needs.
     * Cached for a minute in the core; on macOS an uncached read queries the keychain.
     */
    public static native boolean hasClaudeAiLogin();

    /**
     * The browser text blocks (a JSON array; {@code []} when there are none) for a message
     * about to be sent on this manager, switching the browser on for its live process when
     * it isn't yet. Blocking — may open a Chrome tab. Call once the process is ensured.
     */
    public static native String chatBrowserBlocks(long handle, String claudeCmd, String message);


    /**
     * Starts this tab's CLI process if it has none, sending nothing.
     *
     * <p>Our process starts lazily, on the first message. The CLI, however,
     * answers a control request before any turn has happened — so Remote
     * Control never needed a conversation, only a process. This supplies one
     * and nothing else: no message, no turn.
     *
     * <p>Reuse follows the same rule as {@link #chatSendMessage}: same launch
     * settings and same conversation, so the two paths agree on what the tab's
     * process is instead of respawning each other's.
     *
     * <p><b>Blocking</b> — spawns a child process. Off the UI thread.
     *
     * @return false when no process could be started.
     */
    public static native boolean chatEnsureProcess(long handle, String claudeCmd, String workspaceRoot,
            int mcpPort, String mcpAuthToken, String resumeId, String permMode,
            String effort, String model, String thinking,
            boolean ultracode);

    /**
     * Continue After Reload: starts the tab's process on {@code resumeId} asking the CLI to
     * re-run a turn that Eclipse's closing cut off, when that is safe — a recent transcript,
     * no other live process on the conversation, no live process in this tab yet. The CLI
     * decides whether there was anything to re-run.
     *
     * <p><b>Blocking</b> — may spawn a child process. Off the UI thread.
     *
     * @return what was decided: {@code continued}, {@code live}, {@code failed},
     *         {@code no-session}, {@code no-transcript}, {@code too-old} or {@code held-elsewhere}.
     */
    /**
     * Continue After Reload, asked without starting anything: whether the conversation
     * {@code resumeId} of {@code workspaceRoot} is recent, held by no other process and cut
     * off mid-turn — one {@link #chatContinueInterrupted} will start. Reads only the end of
     * its transcript.
     */
    public static native boolean chatContinueCandidate(String workspaceRoot, String resumeId);

    public static native String chatContinueInterrupted(long handle, String claudeCmd, String workspaceRoot,
            int mcpPort, String mcpAuthToken, String resumeId, String permMode,
            String effort, String model, String thinking,
            boolean ultracode);
    /**
     * Turns Remote Control on or off for this tab's live process.
     *
     * <p>Remote Control is what makes a conversation the <i>same</i> conversation
     * everywhere: the CLI opens an outbound bridge, and anything typed here, on
     * claude.ai, or on the phone lands in all of them. It is not teleport, which
     * takes a one-way copy and then diverges.
     *
     * <p>Fire-and-forget — the CLI answers asynchronously, and that answer
     * arrives as {@link ChatCallbacks#onRemoteControl} carrying the session url.
     *
     * @return false only when the tab has no live process to ask.
     */
    public static native boolean chatRemoteControl(long handle, boolean enabled);

    /**
     * Sends one of the MCP servers window's control requests ({@code mcp_status},
     * {@code mcp_toggle}, {@code mcp_reconnect}, {@code mcp_authenticate},
     * {@code mcp_clear_auth}) to this tab's live process, under the page's
     * {@code token}. Any other subtype is refused.
     *
     * <p>Fire-and-forget — the reply arrives as {@link ChatCallbacks#onMcp}
     * carrying the same token.
     *
     * @return false when the tab has no live process, or the request was refused.
     */
    public static native boolean chatMcpRequest(long handle, String token, String requestJson);

    /**
     * Adds or removes an MCP server with the CLI's own {@code claude mcp add|remove},
     * run in {@code cwd} — the conversation's folder, which a Local server is keyed on
     * and a Project server's {@code .mcp.json} is written to.
     *
     * <p><b>Blocking</b> — runs the CLI, up to 30s. Off the UI thread.
     *
     * @return {@code {"token","ok":true}} or {@code {"token","ok":false,"error"}}; in
     *         Debug mode also {@code "log"}, redacted lines for the server view.
     */
    public static native String mcpEditConfig(String claudeCmd, String cwd, String token, String opJson);

    /**
     * One request of the plugins window, run as the CLI's own {@code claude plugin …} in
     * {@code cwd} (the conversation's folder): the installed and the available plugins, the
     * marketplaces, installing, updating, enabling, disabling and uninstalling a plugin,
     * adding, removing and refreshing a marketplace, and a plugin's options.
     *
     * <p><b>Blocking</b> — runs the CLI, up to two minutes. Off the UI thread.
     *
     * @return {@code {"token","ok":true,"response"}} or {@code {"token","ok":false,"error"}}
     */
    public static native String pluginsRun(String claudeCmd, String cwd, String token, String opJson);

    /**
     * Asks this tab's live process for what one of the CLI's dialogs shows
     * ({@code get_memory_dialog}, {@code get_skills_dialog}, {@code get_status},
     * {@code get_chrome_dialog}, {@code get_chrome_browsers}, {@code get_hooks_listing},
     * {@code list_permission_rules}, {@code get_sandbox_dialog}, {@code get_plan},
     * {@code export_conversation}), under the page's {@code token}. Any other subtype
     * is refused.
     *
     * <p>Fire-and-forget — the reply arrives as {@link ChatCallbacks#onCliReply}
     * carrying the same token.
     *
     * @return false when the tab has no live process, or the request was refused.
     */
    public static native boolean chatCliRequest(long handle, String token, String requestJson);

    /**
     * What the folder {@code cwd} offers, asked of a short-lived CLI that is sent
     * {@code initialize} and nothing else (no message, so no turn, and its hooks are
     * off): its slash commands, each with a description, an argument hint and
     * aliases, its models and its output styles.
     *
     * <p><b>Blocking</b> — starts the CLI and waits for its answer, up to 20s. Off the
     * UI thread.
     *
     * @return {@code {"ok":true,"commands":[…],"models":[…],…}} or
     *         {@code {"ok":false,"error"}}.
     */
    public static native String cliFetchCommands(String claudeCmd, String cwd);

    /**
     * Saves one change a dialog made, by running the CLI's own edit subcommand
     * ({@code edit-memory-settings}, {@code edit-skill-overrides}, {@code edit-chrome-settings},
     * {@code edit-permission-rules}, {@code edit-hook}, {@code edit-sandbox-settings}) in
     * {@code cwd} with the change as JSON on its stdin. Any other subcommand is refused.
     *
     * <p><b>Blocking</b> — runs the CLI, up to 30s. Off the UI thread.
     *
     * @return {@code {"ok":true,"output"}} or {@code {"ok":false,"error"}}.
     */
    public static native String cliEdit(String claudeCmd, String cwd, String subcommand, String inputJson);

    /**
     * Create Worktree: makes {@code .claude/worktrees/<name>} on branch
     * {@code worktree-<name>} for the git repository {@code startDir} is in — the Claude Code
     * CLI's own layout. A worktree already there is returned as it is.
     *
     * <p><b>Blocking</b> — runs git, and its fetch can take up to a minute. Off the UI thread.
     *
     * @return {@code {"ok":true,"path"}} or {@code {"ok":false,"error"}}.
     */
    public static native String worktreeCreate(String startDir, String name);

    /** Why {@code name} cannot name a worktree, or {@code ""} when it can. */
    public static native String worktreeNameError(String name);

    /**
     * One step of the Claude Design sign-in, which is the CLI's {@code design-login --json}
     * run in {@code cwd}: {@code start} (answers once the CLI has named the pages to sign in
     * on), {@code wait} (answers when the sign-in has ended), {@code code} (hands over an
     * authorization code pasted from the page, in {@code arg}) and {@code cancel}. One
     * sign-in at a time.
     *
     * <p><b>Blocking</b> — {@code start} for a few seconds, {@code wait} for up to six
     * minutes. Off the UI thread.
     *
     * @return {@code {"ok":true,…}} or {@code {"ok":false,"message"}}.
     */
    public static native String cliDesignLogin(String claudeCmd, String cwd, String op, String arg);

    /**
     * Saves one of the command menu's settings in the user's own settings file
     * ({@code ~/.claude/settings.json}, or under {@code CLAUDE_CONFIG_DIR}), changing that
     * setting's text and nothing else in the file. Only {@code switchModelsOnFlag}, a
     * boolean, is saved here; anything else is refused.
     *
     * @param valueJson the value as JSON ({@code true} or {@code false})
     * @return {@code {"ok":true}} or {@code {"ok":false,"error"}}.
     */
    public static native String userSettingSet(String key, String valueJson);

    /**
     * Whether switching this tab back to the default model would restart its
     * process. Every other launch setting is applied to the running process; this
     * one can be too, but only when the CLI has no model setting of its own — its
     * reset returns to the model it would pick with no setting, which is a different
     * model from the one a fresh process would launch on when a setting exists.
     *
     * <p>The view asks before restarting, since the restart archives the
     * conversation's Remote Control session on the user's other devices.
     */
    public static native boolean chatDefaultModelRestarts(long handle);

    /**
     * Applies a tab's launch settings to its live process at once, rather than
     * leaving them for the next message: what the view shows and what the process is
     * running stay the same thing, and under Remote Control the CLI tells the phone
     * and claude.ai about the change as it happens.
     *
     * @return false when the tab has no live process, or when the change needs a new
     *         one (the next message makes it, as before).
     */
    public static native boolean chatApplySettings(long handle, String permMode, String effort,
                                                   String model, String thinking,
                                                   boolean ultracode);

    /**
     * Renders a Remote Control session url as a scannable QR code, as SVG.
     *
     * <p>SVG so it stays crisp at any size — a resampled QR is one that will not
     * scan. Deliberately black-on-white with the spec's quiet zone regardless of
     * theme, because decoders rely on that contrast and margin.
     *
     * <p>Generated on demand: it is a few KB of markup, wanted only when the
     * code is actually revealed. Returns {@code ""} if the url cannot be encoded.
     */
    public static native String remoteControlQr(String url);

    /**
     * Switches this manager to persistent mode: one long-lived
     * {@code claude --input-format stream-json} process per conversation, with
     * CLI-enforced permission prompts delivered via
     * {@link ChatCallbacks#onPermissionRequest} / {@link ChatCallbacks#onQuestionRequest}.
     * Default (never called) is the legacy spawn-per-message behavior.
     */
    public static native void chatSetPersistent(long handle, boolean persistent);

    /** Streaming event callbacks fired from Rust worker threads. */
    public interface ChatCallbacks {
        void onStreamStart();
        void onText(String text);
        void onToolStart(String toolName);
        void onStreamEnd();
        void onError(String message);
        void onSystem(String message);
        void onThinking(String text);
        void onSessionId(String sessionId);
        /** Live output-token count during a turn (from the partial-message stream). */
        default void onTokens(String count) {}
        /** Something about the thinking blocks of the turn: {@code "start"} when a new one begins (so the
         *  one before it is over, with its own "Thought for Ns" row), {@code "narration"} when the one
         *  that has just ended is the model's commentary between steps, which the view shows as a line
         *  of text and not as a collapsed "Thinking" row. */
        default void onThinkingBlock(String kind) {}
        /** Rate-limit / usage info (JSON) for the usage warning banner. */
        default void onRateLimit(String json) {}
        /**
         * Persistent mode only: claude is blocked waiting for a permission
         * decision. Called on a dedicated Rust thread — may block until the user
         * decides. {@code metaJson} is what the CLI says besides the input: its
         * suggested "remember this decision" updates, why it asks, how it wants it asked.
         * Returns the decision as JSON, see {@code permission_response} in chat.rs:
         * {@code {"d":"allow"|"allowRemember"|"allowAuto"|"allowManual"|"deny",
         * "input":{…}?, "dest":"…"?, "msg":"…"?, "interrupt":bool?}}.
         *
         * <p>{@code requestId} is the CLI's own id for this request. Keep it: it
         * is the only handle on a card that has to be taken back down again, and
         * {@link #onCardCancel} names the card that way.
         */
        default String onPermissionRequest(String requestId, String toolName,
                                           String inputJson, String metaJson) { return "deny"; }
        /**
         * Persistent mode only: claude asked a multiple-choice question
         * (built-in AskUserQuestion). Receives the questions array JSON; returns
         * the answers as {@code [{header,question,answer}]} or {@code "[]"} if
         * dismissed. May block until the user answers. {@code requestId} is the
         * CLI's id for the request — see {@link #onPermissionRequest}.
         */
        default String onQuestionRequest(String requestId, String questionsJson) { return "[]"; }
        /**
         * The CLI withdrew a request one of the two calls above is still blocked
         * on: its {@code requestId} is no longer wanted, and no answer will be
         * sent for it. Take the card off the screen.
         *
         * <p>Under Remote Control this is how the same decision made on the phone
         * or on claude.ai reaches this view — the CLI puts the prompt in front of
         * every surface and withdraws it from the rest the moment one of them
         * answers. It also fires when a turn ends with a prompt still open
         * (interrupt, or a hard failure), which is the other way a card can
         * outlive the thing it was asking about. Non-blocking.
         */
        default void onCardCancel(String requestId) {}
        /**
         * Session status snapshot for the GUI status bar (fired after each turn):
         * JSON with model, context %, context window, token breakdown and cost.
         * Non-blocking. Account-global rate limits are shared separately.
         */
        default void onStatus(String statusJson) {}
        /**
         * A launch setting now in effect on the live process, as JSON with any of
         * {@code permMode}, {@code model}, {@code effort}. Fired only when one
         * actually changed — including when it was changed on another device over
         * Remote Control, which is what this exists for. The process is already in
         * this state, so the view follows it rather than pushing anything back.
         * Non-blocking.
         */
        default void onSettingsChanged(String json) {}
        /**
         * Compaction lifecycle (persistent mode; /compact or auto-compact). JSON
         * phases in order: {@code {"phase":"compacting"}}, then either
         * {@code {"phase":"failed","error":…}} or
         * {@code {"phase":"boundary","trigger":"manual|auto","preTokens":N,"postTokens":N}}
         * followed by {@code {"phase":"summary","text":…}}. Non-blocking.
         */
        default void onCompact(String json) {}
        /**
         * A line the CLI said to the user in its own voice (a hook that blocked a turn, the
         * safeguards stopping a reply, ...): {@code {"kind":"informational|refusal","text":…}}.
         * Non-blocking.
         */
        default void onCliNotice(String json) {}
        /**
         * A tool finished: {@code {"id":…,"isError":bool,"text":…}}. {@code id} is
         * the {@code tool_use_id} that {@link #onToolStart} carried, so the GUI can
         * resolve THAT tool's dot; {@code text} is the one-line reason a failure
         * gave (empty for successes, and for failures the user themselves caused —
         * a declined tool keeps its red dot and says nothing). Non-blocking.
         */
        default void onToolEnd(String json) {}
        /**
         * A running subagent's (Task/Agent tool) own current step — its OWN tool
         * calls are never surfaced as top-level {@link #onToolStart}/{@link #onToolEnd}
         * (that would interleave a bogus tool line into the main transcript), so this
         * is the only signal of what it's doing while it runs. {@code json} is
         * {@code {"parentId":…,"name":…,"input":…}} when it starts a step, or
         * {@code {"parentId":…,"name":null}} once that step finishes. {@code parentId}
         * is the Agent tool_use id {@link #onToolStart} carried for the agent itself.
         * Non-blocking.
         */
        default void onAgentActivity(String json) {}
        /**
         * A one-line note for the conversation that did not come from the CLI, for
         * example the FreeBSD setup guide having been sent to Claude after a tool hit
         * the fdescfs error. Display only. Non-blocking.
         */
        default void onNotice(String text) {}
        /**
         * Remote Control state changed. Two shapes reach this:
         *
         * <ul>
         *   <li>the reply to a toggle —
         *       {@code {"enabled":bool,"url":…,"bridgeSessionId":…,"error":…}}.
         *       {@code url} is the conversation's address on claude.ai and is
         *       <b>only</b> available here: it is minted by the bridge, not
         *       derivable from anything the plugin holds.</li>
         *   <li>the bridge's own signal — {@code {"bridgeState":"ready|connected"}},
         *       which reflects the live link rather than our having asked for one.</li>
         * </ul>
         *
         * Non-blocking.
         */
        default void onRemoteControl(String json) {}
        /**
         * A message typed on another device reached this conversation over the
         * Remote Control bridge. Carries the message text.
         *
         * <p>Only ever fires for messages from elsewhere: a message sent from
         * here is not echoed back by the CLI, so the GUI can render this
         * directly without doubling a bubble it already drew. Non-blocking.
         */
        default void onRemoteMessage(String text) {}
        /**
         * Claude in Chrome changed state for this conversation:
         * {@code {"status":"connecting"|"connected"|"disconnected"}}, or
         * {@code {"status":"error","error":…}} when the CLI could not add the server.
         * Non-blocking.
         */
        default void onBrowserState(String json) {}
        /**
         * The reply to an MCP servers window request:
         * {@code {"token","ok":true,"response":…}} or {@code {"token","ok":false,"error":…}}.
         * Non-blocking.
         */
        default void onMcp(String json) {}
        /**
         * The reply to a {@link NativeCore#chatCliRequest} request:
         * {@code {"token","ok":true,"response":…}} or {@code {"token","ok":false,"error":…}}.
         * Non-blocking.
         */
        default void onCliReply(String json) {}
        /**
         * Whether fast mode is on for this conversation, as its process reports it when
         * it starts and after every turn: {@code {"state":"on"|"off",…,"disabledReason":…}}.
         * Non-blocking.
         */
        default void onFastMode(String json) {}
    }

    // ── Embedded console (replaces PTY + xterm.js for the CLI view) ─────────

    /**
     * Creates a child process with its own console window (initially hidden).
     * Call {@link #consoleEmbed} to find and reparent the console into an
     * SWT Composite.
     *
     * @return opaque native handle, or 0 on failure
     */
    public static native long consoleCreate(String cmd, String argsJson,
                                            String extraEnvJson, String cwd);

    /**
     * Tries to find the console window and embed it in {@code parentHwnd}.
     * Returns {@code true} if the console is now embedded, {@code false} if
     * the console window hasn't appeared yet (caller should retry).
     */
    public static native boolean consoleEmbed(long handle, long parentHwnd,
                                              int width, int height);

    /** Resizes the embedded console window to fill its parent. */
    public static native void consoleResize(long handle, int width, int height);

    /** Gives Win32 keyboard focus to the embedded console window. */
    public static native void consoleFocus(long handle);

    /** Returns true if the console HWND currently has Win32 keyboard focus. */
    public static native boolean consoleIsFocused(long handle);

    /**
     * Posts a Win32 message to the console HWND.
     * Used to forward keyboard events (WM_CHAR, WM_KEYDOWN, WM_KEYUP)
     * when the console doesn't have real keyboard focus.
     */
    public static native void consolePostMessage(long handle, int msg, long wParam, long lParam);

    /**
     * Sets the console font. Only effective on Windows.
     *
     * @param handle    console session handle
     * @param fontName  font face name (e.g. "Consolas", "Cascadia Mono")
     * @param fontSize  font height in pixels
     */
    public static native void consoleSetFont(long handle, String fontName, int fontSize);

    /**
     * Sets the console colors (background and foreground). Only effective on Windows.
     *
     * @param handle  console session handle
     * @param bgR     background red (0-255)
     * @param bgG     background green (0-255)
     * @param bgB     background blue (0-255)
     * @param fgR     foreground red (0-255)
     * @param fgG     foreground green (0-255)
     * @param fgB     foreground blue (0-255)
     */
    public static native void consoleSetColors(long handle, int bgR, int bgG, int bgB,
                                               int fgR, int fgG, int fgB);

    /**
     * Terminates the process and frees native memory.
     * The handle MUST NOT be used after this call.
     */
    public static native void consoleDestroy(long handle);

    // ── Browser input activation (Chat view only) ────────────────────────────

    /**
     * Activates WebView2's keyboard pipeline by finding the deepest child
     * window of the given HWND and calling SetFocus + PostMessage(WM_KEYDOWN).
     * No-op on non-Windows platforms.
     */
    public static native void browserActivateInput(long hwnd);

    /** Generates a fresh random handshake token for one relay session. */
    public static native String bridgeGenerateToken();

    /**
     * Starts the in-process relay: binds the first two free ports in
     * {@code [portMin, portMax]} and returns {@code "portA portB"}, or {@code ""}
     * when no pair is free. Every peer must present {@code token} on its first line.
     */
    public static native String bridgeStartRelay(int portMin, int portMax, String token);
    public static native void bridgeStopRelay();
    public static native boolean bridgeRelayIsRunning();

    public static native boolean bridgeConnect(int port, String token);
    public static native void bridgeDisconnect();
    public static native boolean bridgeIsConnected();

    // ── Proxy configuration ──────────────────────────────────────────────────

    /**
     * Sets proxy overrides from Eclipse preferences.
     * Pass null or empty string to clear an override (fall back to env/shell).
     */
    public static native void setProxyOverrides(String httpProxy, String httpsProxy, String noProxy);

    // ── Session history (local) ──────────────────────────────────────────────

    /**
     * Lists past local Claude conversations for the given workspace, newest first,
     * as a JSON array of {@code {sessionId, display, timestamp}}. Reads
     * {@code ~/.claude/projects/<hash>/*.jsonl}; returns {@code "[]"} if none.
     */
    public static native String sessionList(String workspaceRoot);

    /**
     * Loads one past conversation as an ordered JSON array of render items —
     * {@code {t:user|thinking|tool|answered|text, ...}}, assistant items carrying
     * the model that turn ran on — so the GUI can reconstruct the session exactly
     * as it looked live.
     */
    public static native String sessionLoad(String workspaceRoot, String sessionId);

    /**
     * Greps the given sessions' message text (not titles) for {@code query}, first
     * match per session wins. Returns a JSON array of {@code {sessionId, snippet}}
     * for sessions that matched. Meant to run only over sessions whose title didn't
     * already match — the caller filters those out first.
     *
     * @param ownMessagesOnly restrict the scan to the user's own messages, skipping
     *     assistant turns — a narrower scope than the full conversation.
     * @param generation this search's ordinal in the caller's own sequence (bump on
     *     every new query). Lets an in-progress scan notice a newer one has since
     *     started and stop early instead of finishing a scan the UI will discard.
     */
    public static native String sessionSearchContent(String workspaceRoot, String sessionIdsJson, String query, boolean ownMessagesOnly, long generation);

    /**
     * Deletes one local session jsonl (id guarded against escaping the projects
     * directory). Returns true when the file was actually removed.
     */
    public static native boolean sessionDelete(String workspaceRoot, String sessionId);

    /**
     * Ordered transcript uuids of a session's user messages, as a JSON array of
     * strings, matching the bubbles {@link #sessionLoad} renders — the ids the
     * GUI's per-message actions (rewind / fork / delete) target.
     */
    public static native String sessionMessageIds(String workspaceRoot, String sessionId);

    /**
     * Permanently removes one user message from a session transcript: the chained
     * line, plus the unchained {@code queue-operation} / {@code last-prompt}
     * copies that also hold the raw prompt. Re-links the removed line's children
     * onto its own parent (the CLI walks that chain on {@code --resume}) and
     * leaves {@code file-history-snapshot} lines alone (rewind forward-merges
     * them). Writes nothing unless the text is provably gone.
     *
     * @return {@code {"ok":true,"stripped":N}} or {@code {"error":"…"}}
     */
    public static native String sessionDeleteMessage(String workspaceRoot, String sessionId,
                                                     String messageId);

    /**
     * Renames an inactive session the CLI-native way: resumes it headless and sends
     * the {@code rename_session} control request, which appends a {@code custom-title}
     * event to the session's own jsonl — so the title is shared with {@code /resume}
     * and every other Claude Code client. No model turn, no cost. Blocks up to ~15s;
     * call from a background thread.
     *
     * @return true when the CLI confirmed the rename
     */
    public static native boolean sessionRename(String claudeCmd, String workspaceRoot,
            String sessionId, String title);

    // ── Session archive (the Claude Code view's own record) ──────────────────

    /**
     * The history list with the archive applied: {@code sessionsJson} (what
     * {@link #sessionList} gave for {@code workspaceRoot}) with an {@code archived} flag on
     * every row, after archiving the rows that have been inactive for {@code days} — one of
     * 1, 2, 7 or 14; anything else archives nothing and only marks the rows. A
     * conversation named in {@code inUseJson} (a JSON array of session ids) is never
     * archived by this call.
     *
     * <p>The record is the file at {@code storePath}; no transcript is touched. Reads that
     * file and one file time per row: call from a background thread.
     *
     * @return {@code {"sessions": [...], "archivedNow": [ids this call archived]}}
     */
    public static native String sessionArchiveApply(String storePath, String workspaceRoot,
            String sessionsJson, int days, String inUseJson);

    /**
     * Archives ({@code archived}) or unarchives the conversations of {@code idsJson}, a
     * JSON array of session ids, in the record at {@code storePath}. An unarchive is
     * remembered, so {@link #sessionArchiveApply} does not archive the conversation again
     * straight away.
     *
     * @return true when it was recorded
     */
    public static native boolean sessionArchiveSet(String storePath, String idsJson, boolean archived);

    /**
     * Drops the conversations of {@code idsJson}, a JSON array of session ids, from the
     * record at {@code storePath} altogether, archived or remembered as unarchived: they
     * were deleted.
     *
     * @return true when the record holds none of them now
     */
    public static native boolean sessionArchiveForget(String storePath, String idsJson);

    // ── Bookmarks (replies the user marked, per conversation) ────────────────

    /**
     * The replies {@link #sessionLoad} renders as text, in order, as a JSON array of
     * {@code {id, text, at}}: the transcript line each one is, its raw text and that
     * line's timestamp ({@code ""} when it has none). The page matches these to the
     * replies on screen by text, as it does for {@link #sessionMessageIds}.
     */
    public static native String sessionReplyIds(String workspaceRoot, String sessionId);

    /**
     * A conversation's bookmarks, oldest reply first, as a JSON array of
     * {@code {uuid, addedAt, writtenAt?}}. They are kept one file per conversation in
     * {@code dir}; a conversation with none has no file.
     */
    public static native String sessionBookmarks(String dir, String sessionId);

    /**
     * Bookmarks the reply {@code uuid} of a conversation ({@code on}) or takes its
     * bookmark away.
     *
     * @param writtenAtMs when the reply was written, 0 when that is not known
     * @return {@code {"ok": <whether it was recorded>, "bookmarks": [the list as it now is]}}
     */
    public static native String sessionBookmarkSet(String dir, String sessionId, String uuid,
            boolean on, long writtenAtMs);

    /**
     * The text of replies of a conversation, read from its transcript: a JSON object of
     * {@code uuid → text}, null for one the transcript does not hold. For a bookmarked
     * reply that is not on screen. Reads the transcript.
     */
    public static native String sessionBookmarkTexts(String workspaceRoot, String sessionId,
            String uuidsJson);

    // ── Prompt cache (what resuming a saved conversation will cost) ──────────

    /**
     * The note a reopened conversation ends with when the prompt cache no longer holds
     * it: how long it sat idle and about how many tokens its next message will cache
     * again, or that it was compacted and nothing has been sent since. Judged from the
     * transcript's own usage numbers and the clock, without asking the API.
     *
     * @return the sentence, or {@code ""} when there is none to show (the cache is still
     *         warm, or the conversation has no reply to go by)
     */
    public static native String sessionResumeNote(String workspaceRoot, String sessionId);

    // ── Opening a saved conversation ─────────────────────────────────────────

    /**
     * A saved conversation for the view to draw, from one reading of its transcript:
     * {@code {items, note, cut, earlier}} — the render items {@link #sessionLoad} gives,
     * each reply also carrying its transcript line ({@code id}) and that line's time
     * ({@code at}); the note of {@link #sessionResumeNote}; and the conversation's last
     * compaction ({@code {uuid, at}}, or null).
     *
     * <p>With {@code fromLastCompaction} the items begin at that compaction, and
     * {@code earlier} ({@code {replies, model, thinking}}, null when nothing was left
     * out) says what the view still has to know of the part before it. Reads the whole
     * transcript: call it off the UI thread.
     */
    public static native String sessionOpen(String workspaceRoot, String sessionId, boolean fromLastCompaction);

    /**
     * The render items of the part of a conversation before one of its compactions —
     * the one whose boundary line is {@code boundaryUuid}, as {@link #sessionOpen} named
     * it — as {@code {items}}; empty when the conversation has no such compaction. Reads
     * the whole transcript: call it off the UI thread.
     */
    public static native String sessionOpenBefore(String workspaceRoot, String sessionId, String boundaryUuid);

    // ── Session history (web — claude.ai) ────────────────────────────────────

    /**
     * Returns the last web session list this Eclipse rendered, or {@code ""} if
     * there is none yet. Cache only — no network, no file scan — so the Web tab
     * can paint immediately while {@link #webSessionList} runs behind it.
     *
     * <p>On Windows the cache survives a restart (encrypted at rest with the
     * logged-in user's DPAPI key); elsewhere it lives only for this process.
     */
    public static native String webSessionCached();

    /**
     * Lists this account's claude.ai conversations as
     * {@code {state, sessions:[{id,title,status,repo,timestamp}]}}, where
     * {@code state} is {@code ok}, {@code signed-out}, {@code expired} or
     * {@code error} (the last carrying a short {@code message}).
     *
     * <p><b>The OAuth token never crosses this boundary.</b> Rust reads it at
     * call time, spends it on one request and zeroizes it; only the display
     * fields above come back. Nothing here can leak a credential into an SWT
     * string, the Eclipse error log or a JVM heap dump.
     *
     * <p><b>Blocking</b> — file I/O plus one HTTPS round trip, and on a stale
     * credential a short-lived {@code claude} process to let the CLI refresh
     * its own token (it stays the only writer of the credentials file, since
     * refresh tokens rotate). Call it off the UI thread.
     *
     * @param claudeCmd the configured {@code claude} command, used only if a
     *     refresh is needed.
     * @param forceRefresh skip the freshness window and re-fetch now.
     */
    public static native String webSessionList(String claudeCmd, boolean forceRefresh);

    /**
     * The account's models ({@code GET /v1/models}), for the Claude Code view's model
     * chooser, as {@code {"ok":true,"data":[{id,display_name}]}} or
     * {@code {"ok":false,state,error}}, where {@code state} is {@code signed-out},
     * {@code expired} or {@code error}.
     *
     * <p>Spent through the same credential path as {@link #webSessionList}: the token is
     * read where the CLI keeps it (the Keychain on macOS), a stale one is renewed by the
     * CLI, and it never crosses this boundary.
     *
     * <p><b>Blocking</b> — call it off the UI thread.
     *
     * @param claudeCmd the configured {@code claude} command, used only if a refresh is
     *     needed.
     */
    public static native String accountModels(String claudeCmd);

    // ── Teleport (continuing a claude.ai session here) ───────────────────────

    /**
     * Classifies a web session against this workspace, for the "Different
     * repository" prompt. Returns
     * {@code {status, proceed, sessionOwner, sessionName, sessionDisplay, currentDisplay}}
     * where {@code status} is {@code match}, {@code no_repo_required},
     * {@code host_unverified}, {@code not_in_repo} or {@code mismatch}.
     *
     * <p>{@code proceed} is true when teleport may start without asking. Only a
     * genuine mismatch, or a folder that is not a checkout at all, interrupt —
     * a session that names no repository (every Remote Control session) simply
     * goes through.
     *
     * <p><b>Blocking</b> — one HTTPS call plus git. Off the UI thread.
     */
    public static native String teleportRepoCheck(String claudeCmd, String sessionId, String workspaceRoot);

    /**
     * Pulls a web session down into this workspace as a local conversation,
     * returning {@code {ok:true, localSessionId, title, branch, messageCount}}
     * or {@code {ok:false, error, message}}.
     *
     * <p>Afterwards {@code localSessionId} is an ordinary local session — the
     * transcript is written to {@code ~/.claude/projects/<hash>/<uuid>.jsonl}
     * in the CLI's own layout, so {@code /resume}, the History panel and every
     * other Claude Code client treat it as a past conversation.
     *
     * <p><b>Nothing here touches the working tree.</b> {@code branch} is only
     * non-empty when the session names one and it actually exists locally or on
     * {@code origin}; acting on it is a separate, explicit call — see
     * {@link #teleportCheckoutBranch}.
     *
     * <p><b>Blocking</b> — several HTTPS round trips and a file write. Off the
     * UI thread.
     */
    public static native String teleportRun(String claudeCmd, String sessionId, String workspaceRoot);

    /**
     * Switches the working tree to a teleported session's branch, returning
     * {@code {ok, branch}} or {@code {ok:false, message}}.
     *
     * <p><b>The only teleport call that writes to the working tree</b>, and it
     * runs solely once the user has answered the branch prompt.
     */
    public static native String teleportCheckoutBranch(String workspaceRoot, String branch);

    /**
     * {@code {clean, changedFiles, currentBranch}} for this workspace — what the
     * branch prompt needs to warn before switching over uncommitted work.
     */
    public static native String teleportGitStatus(String workspaceRoot);

    /**
     * Returns the login-shell environment to inject into a spawned terminal
     * process, as {@code KEY=VALUE} entries (e.g. {@code PATH=...},
     * {@code HTTPS_PROXY=...}).
     *
     * <p>GUI-launched Eclipse on macOS/Linux inherits a sparse environment, so
     * without these entries {@code claude} installed via nvm/asdf/Homebrew/
     * {@code npm -g} is invisible on PATH and shell-rc proxy vars are missing.
     * On Windows this returns an empty array (the full user environment is
     * already inherited). May return {@code null} if the native call fails.
     */
    public static native String[] shellEnvInject();

    /**
     * Enables or disables debug logging in native code.
     */
    public static native void setDebugMode(boolean enabled);

    /**
     * Whether chat processes are launched able to enter Auto mode
     * ({@code bypassPermissions}) without being restarted — the
     * {@link Constants#PREF_LIVE_AUTO_MODE} preference. Applies to conversations
     * started after the call; the ones already running keep what they launched with.
     */
    public static native void setLiveAutoMode(boolean enabled);

    /**
     * Whether chat processes are launched with the plug-in's MCP tools — the
     * {@link Constants#PREF_GUI_MCP_TOOLS} preference. Applies to conversations started
     * after the call; the ones already running keep what they launched with.
     */
    public static native void setChatMcpTools(boolean enabled);

    /**
     * The hook that reports a conversation's permission mode before each eclipseTerminal
     * call, for a Claude Terminal session: the JSON of the {@code hooks} setting, or an
     * empty string when the session cannot enter bypass permissions mode
     * ({@link #setLiveAutoMode}) or the CLI behind {@code claudeCmd} does not know what the
     * hook takes. The tool's own preference plays no part, so that ticking it counts at
     * once. Reads through the CLI's program the first time.
     */
    public static native String eclipseTerminalHooks(String claudeCmd, int mcpPort);

    /**
     * Whether the CLI that {@code claudeCmd} runs knows {@code flag}, read from the
     * program itself — the check the chat's own launch makes before passing a flag that
     * came in with a later CLI, since an unknown one ends the CLI at startup. False when
     * the program cannot be found or read. A native library from before this entry point
     * throws {@link UnsatisfiedLinkError}; see {@code ui.CliFlagSupport}, which asks here
     * first and reads the program itself otherwise.
     */
    public static native boolean cliSupportsFlag(String claudeCmd, String flag);

    // ---- Dictation -------------------------------------------------------

    /**
     * Transcript events for one dictation take. Every one arrives on a native
     * worker thread, never the UI thread.
     */
    public interface SttCallbacks {
        /** Revised guess at the current utterance; supersedes the previous one. */
        void onSttPartial(String text);
        /** The settled transcript for the take. */
        void onSttFinal(String text);
        /** The tail has been flushed; no further events for this take. */
        void onSttDone();
        void onSttError(String message);
        /** Input loudness, "0.0".."1.0", roughly every 100ms while recording. */
        default void onSttLevel(String rms) {}
        /**
         * Diagnostic line for the server view. Only emitted while native debug
         * logging is on, so this stays silent unless Debug mode is enabled.
         */
        default void onSttLog(String line) {}
    }

    /** Registers dictation callbacks. Process-wide: there is one capture at a time. */
    public static native void sttRegisterCallbacks(SttCallbacks callbacks);

    /**
     * Opens the default input device and streams it to the transcription
     * service. Returns as soon as the worker is spawned; results arrive via
     * {@link SttCallbacks}.
     *
     * <p>Requires a signed-in Claude.ai account: the stream authenticates with
     * the OAuth token, which is read and zeroized natively and never crosses
     * into Java or the webview.
     *
     * @param keyterms comma-joined recognition hints (project name, git branch,
     *                 …), or empty for none
     */
    public static native void sttStart(String keyterms);

    /** Ends the take. The final transcript follows on {@link SttCallbacks}. */
    public static native void sttStop();

    public static native boolean sttIsRecording();

    /**
     * Why dictation cannot capture on this machine, or an empty string when it can.
     * Linux and FreeBSD open ALSA at runtime, so the library loads without it and this
     * names what is missing; Windows and macOS always return empty.
     */
    public static native String sttUnavailableReason();

    /**
     * FreeBSD only: true when alsa-plugins, ALSA's bridge to OSS, is not installed.
     * ALSA itself loads without it, but no take can open the microphone. Always false
     * on other platforms.
     */
    public static native boolean sttNeedsAlsaPlugins();

    /**
     * FreeBSD only: the setup guide, as Markdown, that the Claude GUI view shows when
     * the {@code claude} CLI is missing. Compiled into the library from
     * {@code claude-eclipse-core/.settings/org.eclipse.core.freebsd.container}, so it
     * changes only when the natives are rebuilt. Empty on other platforms.
     */
    public static native String freebsdSetupGuide();

    /**
     * FreeBSD only: whether {@code entry} ({@code NAME=value}) is in the environment of
     * process {@code pid}. How the Claude Terminal view finds the CLI its tab started.
     * False on other platforms.
     */
    public static native boolean freebsdProcessHasEnv(long pid, String entry);

    /**
     * FreeBSD only: whether the main thread of the CLI {@code pid} is asleep in a Linux
     * futex wait with no timeout. Seen twice in a row, that CLI has frozen inside the
     * Linux ABI and will never wake. False on other platforms.
     */
    public static native boolean freebsdCliParked(long pid);

    /**
     * FreeBSD only: the first prompt of a Terminal CLI resumed after a freeze, from the
     * {@code hang_recovery} section of the FreeBSD container file. Empty on other
     * platforms.
     */
    public static native String freebsdHangCarryOn();

    /**
     * Windows npm installs only: clears the folders an earlier update left in npm's
     * {@code node_modules\@anthropic-ai}, which make the next {@code claude update} fail
     * once. {@code claudeCmd} is the resolved {@code claude.cmd}. Deletes each one, or
     * renames it aside when a running chat still holds it. A native library from before
     * this entry point throws {@link UnsatisfiedLinkError}.
     *
     * @return {@code {"npm":bool,"removed":[..],"setAside":[..],"kept":[..]}};
     *         {@code {"npm":false}} on other platforms
     */
    public static native String npmClearUpdateLeftovers(String claudeCmd);

    /**
     * Linux only: true when there is nothing to record from — ALSA finds no sound card,
     * and no default capture device (a sound server's, say) opens without one. Always
     * false on other platforms.
     */
    public static native boolean sttNoCaptureDevice();

    // ---- Dialogs outside SWT's reach ------------------------------------

    /**
     * The dialogs Java cannot see as SWT widgets: native ones raised inside this Eclipse
     * (a message box, a file chooser) and, unless {@code inProcessOnly}, the dialogs of
     * other Eclipse instances. Only Eclipse and the Java programs it started are ever
     * looked at.
     *
     * <p><b>Blocking</b> — it asks other windows for their text. Off the UI thread.
     *
     * @return {@code {"dialogs":[{id,title,text,buttons,process,external,blocked}]}}, with
     *         {@code "unavailable"} saying why when the platform refused, and {@code "log"}
     *         carrying diagnostics while debug mode is on
     */
    public static native String dialogsList(boolean inProcessOnly);

    /**
     * Presses the button labelled {@code label}, in full, in the dialog
     * {@link #dialogsList} reported as {@code id}. <b>Blocking</b>, as above.
     *
     * @return {@code {"pressed":…,"dialog":…}} or {@code {"error":…}}
     */
    public static native String dialogsPress(String id, String label);
}
