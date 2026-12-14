# Claude Code for Eclipse IDE (Unofficial)

> ## ****Unofficial community port** — This is an independent Eclipse IDE adaptation of the [Claude Code VS Code extension](https://marketplace.visualstudio.com/items?itemName=Anthropic.claude-code). It is not affiliated with, endorsed by, or maintained by Anthropic.**

An Eclipse IDE plugin that integrates [Claude Code](https://claude.ai/code) — Anthropic's AI-powered CLI — directly into your Eclipse development environment.

## Installation

1. Open Eclipse and go to **Help → Install New Software**
2. Click **Add** and enter:
   - Name: `Claude Code`
   - URL: `https://eilonwy06.github.io/claudecode-eclipse-ide/com.anthropic.claudecode.eclipse.site/`
3. Select the **Claude Code for Eclipse IDE (Unofficial)** feature and follow the install prompts
4. Restart Eclipse when prompted

## Prerequisites

- Eclipse IDE 2025-09 or later
- Java 21 or later
- [Claude Code CLI](https://claude.ai/code) installed and available on your PATH
- An Anthropic account, or an Anthropic API key
- **Windows:** x86_64 and aarch64 (ARM64)
- **Linux:** x86_64, aarch64 (ARM64) and riscv64 (RISC-V)
- **macOS:** aarch64 (Apple Silicon) and x86_64 (Intel)
- **FreeBSD:** x86_64 and aarch64 (ARM64)

### Required Eclipse Terminal bundles

The **Claude Terminal** view embeds the Eclipse Terminal, so these bundles must be present (version **1.0.0 or newer**, within the `1.x` range):

- `org.eclipse.terminal.control`
- `org.eclipse.terminal.connector.process`
- `org.eclipse.terminal.connector.local`

…plus their transitive dependencies (notably CDT's native PTY support, `org.eclipse.cdt.core.native`), which p2 resolves automatically.

These bundles ship with most Eclipse packages (Eclipse IDE for C/C++ Developers, for Committers, for Enterprise Java Developers, and the full SDK), and the plugin's feature declares them, so p2 normally pulls them in during installation. If you're on the minimal **Eclipse IDE for Java Developers** and installation reports them as missing, install them first via **Help → Install New Software** from the main Eclipse release update site (search for *Terminal*). Eclipse 2025-09 or later is required, since these bundles first ship there.

### Setting Up Claude Code CLI

1. **Install Node.js** (v18 or later) from [nodejs.org](https://nodejs.org) if you don't have it
2. **Install Claude Code CLI** globally via npm:
   ```bash
   npm install -g @anthropic-ai/claude-code
   ```
3. **Verify the install** — open a terminal and run:
   ```bash
   claude --version
   ```
   You should see a version number. If the command is not found, ensure your npm global bin directory is on your PATH.

### Signing In

Claude Code CLI needs to be signed in to an Anthropic account, or given an API key. You have two options:

**Option A — Sign in (recommended):**
```bash
claude auth login
```
Follow the prompts to sign in with your Anthropic account. Your credentials are stored securely and reused automatically; `claude auth status` shows who you're signed in as.

**Option B — Environment variable:**

Set `ANTHROPIC_API_KEY` in your environment before launching Eclipse:

- **Windows:** In System Properties → Environment Variables, add `ANTHROPIC_API_KEY` = `sk-ant-...`
- **macOS/Linux:** Add to your shell profile (`~/.bashrc`, `~/.zshrc`, etc.):
  ```bash
  export ANTHROPIC_API_KEY="sk-ant-..."
  ```

> You can get an API key from [console.anthropic.com](https://console.anthropic.com).

## Usage

### Opening the Views

Go to **Window → Show View → Other → Claude Code** and open the views you want:
- **Claude Code** — a VS Code-style graphical chat panel. A row of **directory tabs** sits on top, one per working folder, each with its own conversations and its own session history; beneath it, multiple conversation tabs run concurrently, each backed by its own Claude process. Model, reasoning effort, extended thinking and permission mode are set **per conversation**. Also: an in-panel status bar (live model, context usage, cost, session and weekly usage), inline permission / question / diff-review cards, live extended-thinking reveal, image paste, per-message fork / rewind / delete, local and web session history, inline file diffs, Scroll Lock, Find in Conversation, speech-to-text dictation, an Agents panel for subagents, an MCP servers window, Remote Control (carry on a conversation from claude.ai or your phone), `@browser` to hand Claude a Chrome tab, and a light or dark palette that follows Eclipse's theme — the conversation tab strip samples your editor tabs' own colors, so it matches whatever theme, OS or desktop environment you run
- **Claude Terminal** — dedicated interactive terminal, built on the Eclipse Terminal with full ANSI/24-bit color, scrollback, copy/paste, customizable colors, an optional Claude status line, and Ctrl/⌘-click navigation to file paths and links mentioned in Claude's answers


### Getting Started

1. Open the **Claude Code** view for a graphical chat experience, or the **Claude Terminal** view for the interactive CLI
2. Claude can read your open files, selection, and workspace context automatically via MCP tools

> **Note (all platforms):** The Claude Terminal view embeds the Eclipse Terminal control and launches `claude` over a local PTY (ConPTY on Windows, native PTY on Linux/macOS), with full ANSI/24-bit color, scrollback, and resize. Copy/paste is available via the right-click menu or the keyboard, and every paste trigger handles both text **and** images: `Ctrl/⌘+V`, `Ctrl/⌘+Shift+V`, or `Shift+Insert` to paste; `Ctrl/⌘+Shift+C` or `Ctrl/⌘+Insert` to copy; and `Ctrl/⌘+C` copies when text is selected (otherwise it passes through to interrupt Claude).
>
> **Image paste on Linux** relies on a clipboard helper that the Claude CLI shells out to — install `xclip` (X11) or `wl-clipboard` (Wayland), e.g. `sudo apt install xclip`. Without it the CLI reports "No image found in clipboard"; text paste is unaffected.

> **Open files, links, and Java references:** Claude often references file paths, URLs and Java type/member names in its answers. **Ctrl-click** (⌘-click on macOS) any such token in the **Claude Terminal** view to jump straight to it — a file opens in an editor, an `http`/`https` URL opens in your browser, and a Java reference (e.g. `java.util.List`, `com.foo.Bar:21`, `Bar#baz(int)`) opens in the Java editor (only if JDT is installed). Paths and file names containing spaces are fully supported — absolute or workspace-relative, even when the path wraps across terminal lines or a file name appears mid-sentence — clicking any segment opens the right file. You can also select text and choose **Open** from the right-click menu.

> **Font customization (all platforms):** The console font can be changed in **Window → Preferences → General → Appearance → Colors and Fonts → Claude Code → Claude Terminal Font**. By default it inherits from Eclipse's "Text Font" setting. **Linux users:** If you see horizontal lines or other rendering artifacts, try setting the font to one commonly used by terminal emulators (e.g., MesloLGS NF, JetBrains Mono, or your terminal's default font).

> **Color customization (all platforms):** The Claude Terminal's background and foreground colors can be set in **Window → Preferences → General → Appearance → Colors and Fonts → Claude Code** ("Claude Terminal Background" and "Claude Terminal Foreground"). These are independent of Eclipse's built-in Terminal colors and apply immediately without restart.

### Keyboard Shortcuts

| Shortcut | Action |
|---|---|
| ``Ctrl+` ``    | Activate Claude Terminal view |
| `Ctrl+Alt+S` | Send current editor selection to Claude |
| `Ctrl+Alt+A` | Add current file to Claude's context |
| `Esc` | Dismiss the card currently awaiting an answer (`Ctrl+G` on the Emacs scheme) |
| `Ctrl+F` | Find in Conversation, in the Claude Code view |
| `Ctrl+Alt+F` | Toggle Focus View, in the Claude Code view |
| `Ctrl+D` | Start or stop dictation, in the Claude Code view (when speech-to-text is enabled) |

These are also available from the **Claude Code** menu in the menu bar and from the right-click context menu in any text editor. A project's context menu carries **Open Claude Here**, holding **Claude Code** and **Claude Terminal**, and **Show In ▸ Claude Code** opens the selected folder as a directory tab. The **Problems** and **Console** views' context menus carry **Send to Claude Terminal** and **Send to Claude Code**: the selected problems, each as its file at its line with its message, or the selected console text (the caret's line when nothing is selected), put at Claude's prompt to send with your question. **Send Selection to Claude Code** and **Add File to Claude Code** do the same from the editor and the **Claude Code** menu, and **Send to Claude Code** in the Project and Package Explorers mentions the selected files and folders. **Fix with Claude Code** is a quick fix for errors and warnings (the Problems view, and Ctrl+1 in an editor) and is on a failed test's context menu in the JUnit view: it puts the problem, or the test and the start of its trace, into the Claude Code view's message box. Nothing is sent until you send it.

### Chat Controls

In the **Claude Code** view:
- **New Session** — opens a fresh conversation tab (multiple run concurrently)
- **New Claude root directory** — adds a directory tab, so a conversation can run in any folder rather than only the workspace root
- **Model picker** — sets the model, reasoning effort, and extended thinking for the current conversation
- **Permission mode** — Manual, Edit automatically, Plan or Auto (plus Bypass permissions, when allowed in the preferences), remembered per conversation and applied immediately
- **History** — browse, resume, or delete past conversations
- **Scroll Lock** — holds your place while Claude writes; a **Jump to latest** button appears while you're held back
- **Clear** — clears the current conversation's display
- **Changes** (New Look only; `+12 −3`, an icon in a narrow view, hidden in the narrowest) — how many lines the conversation has added and removed in its folder's files, each file compared with the copy Claude Code kept before Claude first changed it. A click opens the **Session changes** view: every changed file's diff one under another, and the files listed beside them with their status (`A` added, `M` changed, `D` deleted). Click a file in the list to go to its diff, click a file's header to fold it, and double-click to open the file at that line; the **Open File** mark at the right of a file's header opens it at its first change. The view's toolbar has **Go to Previous Change**, **Go to Next Change** and **Collapse All Diffs** / **Expand All Diffs**. Files changed only by shell commands are left out, and files outside the folder, very large files and binary files are not compared

Hovering a message you sent reveals per-message actions: **Fork conversation from here**, **Rewind code to here**, **Fork conversation and rewind code**, and **Delete**, which removes that message from the conversation's history for every Claude Code client reading the project. Slash commands including `/compact`, `/context`, `/mcp`, `/remote-control`, `/rewind` and `/advisor` work from the composer, and a banner offers to run Claude Code's own updater when a newer CLI release is published. When Claude Code offers a new automatic compaction size, a banner above the message box shows its offer with its choices, which it saves through `/autocompact`.

### What Claude Can Do in Eclipse

Claude has access to the following MCP tools, which it invokes automatically:

| Tool | Description |
|---|---|
| `openFile` | Open a file at a specific line/column with optional text selection |
| `getOpenEditors` | List all open editor tabs |
| `getCurrentSelection` | Get the currently selected text and its location |
| `getLatestSelection` | Get the most recent selection (even after focus change) |
| `getWorkspaceFolders` | List all open Eclipse projects |
| `getDiagnostics` | Get errors and warnings from Eclipse's problem markers |
| `saveDocument` | Save a file |
| `checkDocumentDirty` | Check if a file has unsaved changes |
| `openDiff` | Show a diff view comparing proposed vs. current file content |
| `acceptDiff` / `rejectDiff` | Apply or discard a diff being reviewed |
| `closeAllDiffTabs` | Close all open diff tabs |
| `refresh` | Refresh projects from the filesystem, so files changed outside Eclipse are picked up |
| `clean` | Discard build output and problem markers |
| `build` | Clean and/or rebuild projects and report the resulting compile errors |
| `forge` | Run the whole build procedure in one call — refresh, clean, build, refresh, build — and report the errors after each pass |
| `autoBuild` | Report whether the workspace builds automatically, or switch that on or off |
| `runAs` | Run a project the way **Run As** does, or a saved launch configuration by name |
| `launches` | List running and finished launches, read a launch's console output, or stop it |
| `errorLog` | Read Eclipse's error log (the Error Log view), newest first, filtered by severity or plug-in |
| `debug` | Debug a program started in debug mode: threads, stack and variables, evaluate expressions, line breakpoints, resume and step |
| `format` | Format a file with Eclipse's formatter for its language and the project's settings, then save it |
| `refactorResource` | Rename or move a file, folder or project as an Eclipse refactoring — references follow, and Edit → Undo reverts it |
| `quickFix` | List the quick fixes Eclipse offers for a file's problems, and apply one |
| `projects` | List the workspace's projects, open or close them, or import a folder as a project |
| `localHistory` | List a file's earlier contents in Eclipse's local history, read one, or restore it |
| `tasks` | List the TODO, FIXME and other task markers of the Tasks view |
| `workspaceSearch` ‡ | Search file contents with Eclipse's File Search: unsaved editor contents and linked folders included, build output skipped |
| `targetPlatform` ‡ | Show the target platform plug-in projects are built against, or reload it after a `.target` file has changed |
| `mavenUpdate` ‡ | Update Maven projects from their `pom.xml`, as **Maven → Update Project** does |
| `eclipseShowView` | Open or close a view such as Problems, Console or Git Staging, or list the views this Eclipse has |
| `eclipseOpenPerspective` | Switch to or close a perspective such as Java, Debug or Git, or list the perspectives this Eclipse has |
| `eclipseCustomizePerspective` | Do what **Window → Perspective → Customize Perspective** does — show or hide toolbar and menu items, action sets and the shortcuts under New, Open Perspective and Show View — and hide or show the main toolbar |
| `eclipseDialog` | List the dialogs that are open, in this Eclipse or another Eclipse instance, and press a button in one by its label |
| `claudeCodeEclipse` | Drive the plugin's own views. In the Claude Code view: list, open, set up, prompt and close conversation tabs — under any folder already trusted — run slash commands, reopen past conversations and switch Remote Control; read a tab's conversation, stop its turn, attach files to a prompt, fork, rewind or delete at a message, bookmark replies, archive or rename a saved conversation, get the usage figures or the conversation as text, bring a tab to the front, answer a tab's question card (never an approval) and close a folder tab. In the Claude Terminal: list, open and close tabs, send a prompt or a slash command, set the model and effort, switch plan mode or Remote Control on, read what the terminal shows and press keys in it |
| `findReferences` † | Find every reference to a Java type or member |
| `getSymbolInfo` † | Resolve the Java symbol at a position — kind, declaring type, signature |
| `getTypeHierarchy` † | Show a Java type's supertypes and subtypes |
| `runTests` † | Run JUnit tests and report the results |
| `getSource` † | Read the source of a Java type or member, including library classes inside JARs |
| `refactorJava` † | Rename a Java type, method or field, or move a type to another package, updating every reference |
| `organizeImports` † | Add missing imports, remove unused ones, and order them by the project's settings |
| `callHierarchy` † | Show what calls a Java method, or what it calls, as a tree several levels deep |
| `classpath` † | Show a Java project's build path — source folders, projects, libraries and containers — and its problems |
| `generateJava` † | Generate getters and setters, a constructor from fields, or stubs overriding inherited methods |
| `cIndex` ‡ | C and C++ through CDT's index: where a symbol is defined, declared and used, which functions call it, what a file includes and what includes it, and how a macro expands |
| `pydevCode` ‡ | Python through PyDev: where the name at a position is defined, and every place it is used |
| `coverage` † ‡ | Run a launch configuration under code coverage (EclEmma) and read the result: per project and package, or a source file's covered, partly covered and missed lines |

† Requires the Java Development Tools (JDT). The plugin never hard-depends on JDT — these tools are simply absent from the tool list when it isn't installed, and everything else works without it.

‡ Present only when the plug-in it drives is installed: Eclipse's File Search for `workspaceSearch`, the Plug-in Development Environment (PDE) for `targetPlatform`, Maven integration (m2e) for `mavenUpdate`, EclEmma (Java Code Coverage) for `coverage`, the C/C++ Development Tools (CDT) for `cIndex`, and PyDev for `pydevCode`.

In each view these tools are available while that view's **Enable MCP tools integration** is ticked in the preferences, which it is by default.

### Configuration

Go to **Window → Preferences → Claude Code** to configure:

**General configuration** — for both views:

| Setting | Default | Description |
|---|---|---|
| Track editor selection in real-time | On | Continuously track cursor/selection for Claude context |
| Automatically save files before Claude reads or writes them. | On | Saves a file's unsaved changes in its editor just before Claude reads, edits or writes it, in both views. A read-only file, or one changed on disk since it was opened, is left as it is. Best effort: Claude Code carries on without it when its hooks are turned off or Eclipse cannot start the save within 3 seconds, and saving runs your editor's save actions |
| Scroll Lock enabled by default | Off | New Claude Code and Claude Terminal tabs start with Scroll Lock on |
| Claude command | `claude` | Path to the Claude CLI executable, or to a `.bat`/`.cmd`/`.sh` wrapper around it |
| Arguments | *(empty)* | Additional CLI arguments (e.g., `--model claude-opus-4-7-20260418`) |
| Port range (min/max) | 10000–65535 | Port range for the internal HTTP+SSE server |
| Enable Remote Control for all sessions | Off | Turns on Remote Control for each conversation as it starts |
| Enable Thinking by default | On | New conversations start with extended thinking on |
| Allow bypass permissions mode | Off | Makes Bypass permissions available as a permission mode. Recommended only for sandboxes with no internet access |
| Exclusively use terminal | Off | Launches Claude in the Claude Terminal instead of the Claude Code view, which is closed and hidden along with its commands |
| Initial Permission Mode | *(unset)* | The permission mode new conversations start in; unset leaves it to the Claude Code CLI. Bypass permissions is listed only while it is allowed above |
| Archive Inactive Sessions | 14 days | Archives a conversation after this long with no activity (Never, 1, 2, 7 or 14 days). Open, running, waiting or unread conversations are never archived automatically |

**Claude Terminal view configuration:**

| Setting | Default | Description |
|---|---|---|
| Open new Claude Terminal automatically on Eclipse launch | Off | Opens a Claude Terminal tab when Eclipse starts |
| Enable MCP tools integration | On | Gives Claude in the Claude Terminal the plugin's MCP tools — see [What Claude Can Do in Eclipse](#what-claude-can-do-in-eclipse) |
| Persistent vertical scrollbar | On | Shown only on desktops with auto-hiding (overlay) scrollbars: keeps the Claude Terminal's scrollbar visible |

**Claude Code view configuration** — greyed out while **Exclusively use terminal** is ticked:

| Setting | Default | Description |
|---|---|---|
| Enable MCP tools integration | On | Gives Claude in the Claude Code view the plugin's MCP tools — see [What Claude Can Do in Eclipse](#what-claude-can-do-in-eclipse). Applies to conversations started after the change |
| New Look | Automatic | Try the new look of the Claude Code panel. **On** shows the `+12 −3` changes button in the tab strip; the time at the end of a reply beside Copy and Bookmark; a command as `$ command` with a **Running** badge while it runs; Focus view folds worded by what they did ("Read 2 files, edited a file +2 −1"); a message sent while Claude works marked **Queued**, with **Remove from queue**, **Edit** (back into the message box) and **Send now** (stops what Claude is doing) on hover; the working line with the seconds and thinking tokens; banners stacked over the message box (the usage-limit one with **Get more usage** and **View usage**, the browser one with **Disconnect**); the Agent map under the header; question cards with an accent edge; and a moon peeking over the message box on an empty conversation and over question cards. **Automatic** uses the look the plug-in shows by default, the classic one. Applies at once |
| Enable focus view by default | Off | Start the Claude Code view in Focus view: each run of tool calls and thinking folds into one line. The Command menu's Focus view and `Ctrl+Alt+F` switch it while the view is open |
| Enable Speech-to-text (STT) [Experimental] | On | Dictation in the Claude Code view |
| Enable Speech-to-text (STT) for Mac [Experimental] | Off | macOS only: dictation there is opt-in |
| Enable editable commands on permission card | Off | Change a Bash or PowerShell command on its permission card, or a Write or Edit in its diff preview, before you approve it |
| Smart Scroll Lock | Off | Still jump to the bottom for your own actions while Scroll Lock is on |
| Start a tool's input, output and diff cards | Showing a few lines | Hidden (only the tool line; its arrow shows them), collapsed to one line, a few lines, or everything. Bash commands, file edits, search results, agents and web tools can each have their own start; the rest follow this one. Each card's own buttons and the arrow move it between the views from there |
| Show the time above your messages and Claude's replies | Off | A small local-time line above each message you sent and each of Claude's replies, the full date and time on hover, and one divider at the start of each day, in live conversations and in history loaded from disk |
| Show the time in the New Look | On hover | When the New Look shows the time on your messages and Claude's replies: on hover, or always |
| Hide the root directories row | Off | Removes the working-folder picker, its collapsed stand-in and its toolbar toggle — for anyone who only ever works in one folder |
| Hide messages from before a compaction | On | Hides everything above a conversation's last compaction; unticked, it is kept under one collapsed line |

The Claude Terminal's colors and font are under **Colors and Fonts** instead — see the notes under [Getting Started](#getting-started).

**Claude status bar** — a status line for the Claude Terminal, assembled from the parts you choose:

| Setting | Default |
|---|---|
| Show status bar (applies to newly launched sessions) | On |
| Show model | On |
| Show effort level | On |
| Show thinking indicator | Off |
| Show context-window usage | On |
| Show session cost (USD) | Off |
| Show 5-hour (session) usage limit | On |
| Show reset time for 5-hour (session) usage limit | On |
| Show weekly (7-day) usage limit | On |
| Show reset time for weekly (7-day) usage limit | On |
| Status refresh interval (seconds) | 60 |

**Network / Proxy** — `HTTP_PROXY`, `HTTPS_PROXY` and `NO_PROXY`. Empty by default, in which case they are auto-detected from your shell.

**Decision card timeouts** — how long an unanswered card waits before Claude Code assumes an answer and continues. Set independently for **Permission approval**, **Ask-user question** and **Diff review**; each is Default (30 minutes), Never, or a custom number of seconds.

**Miscellaneous Configuration** — the working-indicator verbs both views cycle through, and debug mode:

| Setting | Default | Description |
|---|---|---|
| Working-indicator verb categories | *(varies)* | *deprecated*, *expansion pack one*, *expansion pack two*, *expansion pack three*, *dank*, *vibecoder*, and **Use custom spinner verbs** — see [Custom Working-Indicator Verbs](#custom-working-indicator-verbs) |
| Debug mode | Off | Shows the Claude IDE Server view, where the plugin writes diagnostic lines |

### Custom Working-Indicator Verbs

While Claude is working, the Claude Code view and the Claude Terminal cycle through a list of gerunds — *Thinking…*, *Pondering…*, *Noodling…*. You can add your own words to that rotation, or replace it outright.

1. **Open `~/.claude/settings.json`** — the Claude Code CLI's own user-scope settings file. Create it if it isn't there; it has to hold a single JSON object.
2. **Add a `spinnerVerbs` object** with a `mode` and a `verbs` list:

   ```json
   {
     "spinnerVerbs": {
       "mode": "append",
       "verbs": ["Refactoring", "Yak-shaving", "Overthinking"]
     }
   }
   ```

   - `"mode": "append"` — your words join the built-in rotation.
   - `"mode": "replace"` — only your words are used, and the built-ins drop out entirely.
   - `verbs` is a plain list of strings. Write them bare — the trailing `...` is added for you, so `"Refactoring"`, not `"Refactoring..."`.

3. **Tick Window → Preferences → Claude Code → Miscellaneous Configuration → "Use custom spinner verbs"** (on by default). Unticking it takes your words out of the Claude Code view's rotation without you having to edit `settings.json` again.
4. **Click back into the Claude Code view** and your change is live. The Claude Terminal reads the list when a session starts, so there it reaches the next tab you open.

> **Known limitation:** words you put in `spinnerVerbs` always show up in the Claude Terminal's spinner, whether or not "Use custom spinner verbs" is ticked. That checkbox governs only the Claude Code view.

## Architecture

The plugin follows a **Rust-first** approach: the heavy logic — HTTP/SSE server, MCP/JSON-RPC protocol, chat process management, session-history reconstruction, shell and proxy environment detection, and lock-file handling — lives in a native Rust library (`claude-eclipse-core`) loaded via JNI. Java is a thin glue layer for Eclipse/SWT API calls.

```
Claude CLI  <--NDJSON-->  Rust (chat.rs)  --JNI callbacks-->  Java (NativeCore → ChatProcessManager)
                          Rust (mcp.rs)   --JNI tool call-->  Java (McpToolRegistry)
                          Rust (server.rs) --SSE-->           Claude CLI
```

## Project Structure

| Project | Description |
|---|---|
| `claude-eclipse-core` | Rust native library — HTTP+SSE server, MCP/JSON-RPC protocol, chat process manager, lock-file management. Built as a cdylib (`claude_eclipse_core.dll` / `libclaude_eclipse_core.so` / `libclaude_eclipse_core.dylib`) |
| `com.anthropic.claudecode.eclipse` | Eclipse plugin — UI views, MCP tool implementations, JNI bridge, chat HTML/JS |
| `com.anthropic.claudecode.eclipse.feature` | Eclipse feature definition — declares the plugin and its metadata |
| `com.anthropic.claudecode.eclipse.site` | p2 update site definition (`category.xml`, `site.xml`); CI builds the site from it and publishes it to GitHub Pages |

### Building the Plugin with Tycho

The plugin, feature, and p2 site can all be built headlessly from source with Maven/Tycho instead of Eclipse's PDE Export wizard:

```bash
mkdir -p com.anthropic.claudecode.eclipse/src/core
cp claude-eclipse-core/src/*.rs com.anthropic.claudecode.eclipse/src/core/
mvn integration-test
```

The copy puts the Rust sources where the plugin jar packages them (`src/core/`); the folder is build-time only and git-ignored. This compiles `com.anthropic.claudecode.eclipse`, runs its test suite, packages the feature, and builds the p2 update site into `com.anthropic.claudecode.eclipse.site/target/repository/`.

Requirements: JDK 21+ and Maven. The target platform ([claudecode.target](claudecode.target)) resolves against the Eclipse release train, CDT, JDT and Terminal from the main Eclipse p2 repository, and PyDev from its SourceForge mirror rather than `pydev.org` directly — PyDev's own site proxies artifact downloads through a GitHub Releases redirect that Eclipse's p2 transport can't follow, even though most HTTP clients handle it fine.

This does not build the native libraries under `native/`: a local build packages whatever is there. Releases work differently — the **Deploy update site** workflow ([deploy.yml](.github/workflows/deploy.yml)) cross-compiles all 9 native libraries from source, builds the site with Tycho against them, and publishes it to GitHub Pages.

### Building the Native Library

Releases compile these in CI (above). To build one locally, compile it for its target platform:

**Windows x86_64 (native build):**
```bash
cd claude-eclipse-core
cargo build --release
cp target/release/claude_eclipse_core.dll ../com.anthropic.claudecode.eclipse/native/windows/x86_64/
```

**Windows aarch64 (cross-compiled from an x86_64 Windows host):**
```bash
rustup target add aarch64-pc-windows-msvc
cd claude-eclipse-core
cargo build --release --target aarch64-pc-windows-msvc
cp target/aarch64-pc-windows-msvc/release/claude_eclipse_core.dll    ../com.anthropic.claudecode.eclipse/native/windows/aarch64/
```

**Linux (via Docker):**

*From Linux/macOS:*
```bash
cd claude-eclipse-core
docker run --rm -v "$(pwd):/src" -w /src rust:slim-bullseye cargo build --release
cp target/release/libclaude_eclipse_core.so \
   ../com.anthropic.claudecode.eclipse/native/linux/x86_64/
```

*From Windows (CMD):*
```cmd
docker run --rm -v "%cd%:/src" -w /src rust:slim-bullseye cargo build --release
copy claude-eclipse-core\target\release\libclaude_eclipse_core.so ^
     com.anthropic.claudecode.eclipse\native\linux\x86_64\
```

*From Windows (PowerShell):*
```powershell
docker run --rm -v "${PWD}:/src" -w /src rust:slim-bullseye cargo build --release
copy claude-eclipse-core\target\release\libclaude_eclipse_core.so `
     com.anthropic.claudecode.eclipse\native\linux\x86_64\
```

**Linux aarch64 (via Docker, emulated ARM64 container):**

Add `--platform linux/arm64` to the same command — Docker Desktop (or QEMU binfmt on Linux) runs the build inside an ARM64 container, so the output is a native aarch64 `.so`. Note it lands in the same `target/release/` folder as the x86_64 build, so copy it out before rebuilding for the other architecture:

```powershell
docker run --rm -v "${PWD}:/src" -w /src --platform linux/arm64 rust:slim-bullseye cargo build --release
copy claude-eclipse-core\target\release\libclaude_eclipse_core.so `
     com.anthropic.claudecode.eclipse\native\linux\aarch64\
```

**Linux riscv64 (cross-compiled via Docker):**

This one cannot use the trick above: the official `rust` image publishes no
`linux/riscv64` variant, so there is nothing to run under emulation. It is
cross-compiled instead, which is also faster — no QEMU. Debian supplies the
whole toolchain (compiler, glibc, headers) as ordinary cross packages, so no
sysroot has to be fetched.

Use a recent Debian: the ISA string rustc emits for riscv64 names Z-extensions
that older `ld` releases reject outright (`Invalid or unknown z ISA extension:
'zifencei'`), which fails every object including `libcore`. Bookworm's binutils
is borderline; trixie's (2.44) links it cleanly.

```dockerfile
FROM rust:slim-trixie
RUN apt-get update && apt-get install -y --no-install-recommends \
        gcc-riscv64-linux-gnu libc6-dev-riscv64-cross \
 && rm -rf /var/lib/apt/lists/*
RUN rustup target add riscv64gc-unknown-linux-gnu
ENV CARGO_TARGET_RISCV64GC_UNKNOWN_LINUX_GNU_LINKER=riscv64-linux-gnu-gcc
```

```powershell
docker build -f Dockerfile.riscv64 -t claude-riscv64-builder .
docker run --rm -v "${PWD}:/src" -w /src claude-riscv64-builder `
    cargo build --release --target riscv64gc-unknown-linux-gnu
copy claude-eclipse-core\target\riscv64gc-unknown-linux-gnu\release\libclaude_eclipse_core.so `
     com.anthropic.claudecode.eclipse\native\linux\riscv64\
```

`riscv64gc-unknown-linux-gnu` is tier 2, so `rustup target add` is enough — no
nightly and no `-Z build-std`.

**FreeBSD (cross-compiled via Docker):**

FreeBSD is not a Linux kernel, so there is no "run the FreeBSD container" equivalent of the Linux builds. Instead the library is compiled on Debian with `clang`/`lld` aimed at a sysroot unpacked from FreeBSD's own release base archive — only the C runtime, libc and headers have to come from FreeBSD itself. A binary linked against a given FreeBSD major runs on that major's later point releases, so a 14.x build covers the whole 14 series.

The two architectures differ in how much Rust gives you for free:

- **x86_64** is tier 2 — prebuilt `std`, stable toolchain:
  ```bash
  cargo build --release --target x86_64-unknown-freebsd
  ```
- **aarch64** is tier 3 — no prebuilt `std`, so it needs nightly to build `std` from source, and its sysroot comes from the matching [`base.txz`](https://download.freebsd.org/releases/arm64/aarch64/), which is ~200 MB and is fetched manually:
  ```bash
  cargo +nightly build --release -Z build-std=std,panic_abort         --target aarch64-unknown-freebsd
  ```

Copy the resulting `libclaude_eclipse_core.so` into
`com.anthropic.claudecode.eclipse/native/freebsd/x86_64/` or `.../aarch64/`.

**macOS (native build — must be built on a Mac):**
```bash
rustup target add aarch64-apple-darwin x86_64-apple-darwin
cd claude-eclipse-core
cargo build --release --target aarch64-apple-darwin
cargo build --release --target x86_64-apple-darwin
cp target/aarch64-apple-darwin/release/libclaude_eclipse_core.dylib \
   ../com.anthropic.claudecode.eclipse/native/macos/aarch64/
cp target/x86_64-apple-darwin/release/libclaude_eclipse_core.dylib \
   ../com.anthropic.claudecode.eclipse/native/macos/x86_64/
```
> Cross-compiling to macOS from Windows/Linux requires Apple's SDK and is not supported — build on a Mac.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) for how to set up a fork, what CI runs on your pull
request, and which generated files to leave to the maintainer.

## Changelog

See [CHANGELOG.md](CHANGELOG.md) for the full release history.

## Credits

Special thanks to [xgsa](https://github.com/xgsa), [jmoraleda](https://github.com/jmoraleda) and [LalaLolLucky](https://github.com/LalaLolLucky) for the fixes and improvements they have contributed to the plugin.

## License

[MIT](LICENSE)

## Copyright

Copyright (c) 2026 Carlo Louis Felipe (eilonwy06). Not affiliated with, endorsed by, or maintained by Anthropic, PBC. "Claude" and "Claude Code" are trademarks of Anthropic, PBC.
