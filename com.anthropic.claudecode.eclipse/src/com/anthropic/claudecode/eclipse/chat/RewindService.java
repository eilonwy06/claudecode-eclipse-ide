package com.anthropic.claudecode.eclipse.chat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Checkpoint rewind for the Claude GUI — the Eclipse counterpart of VSCode's
 * "Rewind to…" dialog.
 *
 * <p>The CLI checkpoints files per user message: each session transcript
 * ({@code ~/.claude/projects/<hash>/<sessionId>.jsonl}) carries
 * {@code file-history-snapshot} entries whose {@code trackedFileBackups} map a
 * workspace-relative path to a backup blob in
 * {@code ~/.claude/file-history/<sessionId>/}. The snapshot recorded for user
 * message M holds each tracked file's content <em>as of M</em> (a
 * {@code backupFileName} of {@code null} means the file did not exist yet), so
 * rewinding to M is: write every tracked backup back, delete null-backup files.
 *
 * <p>Forking mirrors the CLI's own approach: copy the transcript lines that
 * precede M into a fresh session id (rewriting the {@code sessionId} field) so
 * the forked conversation can be resumed with {@code --resume <newId>}, and
 * carry the referenced backup blobs over so the forked session can itself be
 * rewound later.
 */
public final class RewindService {

    private RewindService() {}

    // ── Public API (returns JSON strings for the JS bridge) ─────────────────

    /**
     * Typed user messages of a session, in order: {@code [{id,text,ts}]}, with
     * {@code "beforeCompaction": true} on each one from before the conversation's last
     * compaction. Those can be rewound to like any other (the fork keeps the lines before
     * the message, which is the conversation as it was, uncompacted); the mark is for the
     * page, which leaves them out while it is hiding what was said before a compaction.
     */
    public static String list(String workspaceRoot, String sessionId) {
        try {
            return listOf(readSession(workspaceRoot, sessionId)).toString();
        } catch (Throwable ignored) {
            return "[]";
        }
    }

    /** {@link #list} over the lines of a transcript. */
    static JsonArray listOf(List<JsonObject> lines) {
        JsonArray out = new JsonArray();
        for (JsonObject line : lines) {
            if (isCompactBoundary(line)) {
                for (JsonElement before : out) before.getAsJsonObject().addProperty("beforeCompaction", true);
                continue;
            }
            JsonObject m = typedUserMessage(line);
            if (m != null) out.add(m);
        }
        return out;
    }

    /** The line a compaction of the conversation itself leaves (a subagent's is its own). */
    private static boolean isCompactBoundary(JsonObject line) {
        return "system".equals(str(line, "type")) && "compact_boundary".equals(str(line, "subtype"))
                && !bool(line, "isSidechain");
    }

    /**
     * What rewinding to {@code messageId} would change on disk:
     * {@code {files:[{path,adds,dels}]}} — {@code dels} lines vanish from the
     * current file, {@code adds} lines come back from the checkpoint.
     */
    public static String preview(String workspaceRoot, String sessionId, String messageId) {
        JsonObject out = new JsonObject();
        JsonArray files = new JsonArray();
        out.add("files", files);
        try {
            if (snapshotFor(workspaceRoot, sessionId, messageId) == null) {
                // The CLI never checkpointed this message (it predates checkpointing
                // being enabled) — distinct from "checkpoint matches disk". `queued` is
                // the other reason: a message sent while Claude was working is never
                // checkpointed (the CLI itself answers "No file checkpoint found for this
                // message." to a rewind to one), so the page words the two differently.
                out.addProperty("noCheckpoint", true);
                if (isQueuedMessage(workspaceRoot, sessionId, messageId)) out.addProperty("queued", true);
                return out.toString();
            }
            for (Restore r : restorePlan(workspaceRoot, sessionId, messageId)) {
                JsonObject f = new JsonObject();
                f.addProperty("path", r.relPath);
                f.addProperty("adds", r.adds);
                f.addProperty("dels", r.dels);
                files.add(f);
            }
        } catch (Throwable t) {
            out.addProperty("error", String.valueOf(t.getMessage()));
        }
        return out.toString();
    }

    /**
     * Restores the checkpointed files and forks the conversation before
     * {@code messageId}. Returns {@code {sessionId:<forked id or "">, prompt:<the
     * selected message's text>}} — an empty forked id means the rewind point was
     * the first message (nothing to fork; the caller starts a fresh tab).
     */
    public static String apply(String workspaceRoot, String sessionId, String messageId) {
        return applyInternal(workspaceRoot, sessionId, messageId, true, true);
    }

    /**
     * "Fork conversation from here": splits the conversation at {@code messageId}
     * and leaves every file on disk exactly as it is. Same return shape as
     * {@link #apply}.
     */
    public static String forkOnly(String workspaceRoot, String sessionId, String messageId) {
        return applyInternal(workspaceRoot, sessionId, messageId, false, true);
    }

    /**
     * "Rewind code to here": restores the checkpointed files in place and leaves
     * the conversation alone (no fork, no new tab). Returns
     * {@code {restored:<file count>}} or {@code {error:…}}.
     */
    public static String restoreOnly(String workspaceRoot, String sessionId, String messageId) {
        return applyInternal(workspaceRoot, sessionId, messageId, true, false);
    }

    /**
     * A conversation's lines as its fork holds them: each under the fork's id, and without the
     * {@code bridge-session} lines. Those record which Remote Control session the conversation
     * is reached through. Carried into the fork under the fork's id, they name the parent's
     * session as the fork's own: switching Remote Control on in the fork then takes that
     * session over, and the parent's tab is cut off from the other devices. A fork is a new
     * conversation and gets a session of its own.
     *
     * <p>The parent's title lines are left out too: a fork is named by {@link #forkTitleLine}, so that
     * the two do not share a name in the history.
     */
    static List<String> forkedLines(List<String> lines, String sessionId, String newId) {
        List<String> out = new ArrayList<>(lines.size());
        for (String raw : lines) {
            JsonObject line = parse(raw);
            String type = line == null ? "" : str(line, "type");
            if ("bridge-session".equals(type) || "custom-title".equals(type) || "ai-title".equals(type)) continue;
            out.add(raw.replace("\"sessionId\":\"" + sessionId + "\"",
                                "\"sessionId\":\"" + newId + "\""));
        }
        return out;
    }

    private static final java.util.regex.Pattern IDE_WRAPPER =
            java.util.regex.Pattern.compile("<(ide_[a-z_]*)\\b[^>]*>[\\s\\S]*?</\\1>", java.util.regex.Pattern.CASE_INSENSITIVE);

    /**
     * The line that names a fork, as the VS Code extension names one: the conversation's title and
     * {@code " (fork)"}. The title is the user's rename of it, else the AI's, else what the first message
     * said, else "Forked session". Written for the fork {@code newId}, as a {@code custom-title} line
     * (what a rename writes), so every list that reads titles shows it.
     */
    static String forkTitleLine(List<String> lines, String newId) {
        String custom = "", ai = "", first = "";
        for (String raw : lines) {
            JsonObject line = parse(raw);
            if (line == null) continue;
            String type = str(line, "type");
            if ("custom-title".equals(type) && !str(line, "customTitle").isEmpty()) custom = str(line, "customTitle");
            else if ("ai-title".equals(type) && !str(line, "aiTitle").isEmpty()) ai = str(line, "aiTitle");
            else if (first.isEmpty()) {
                JsonObject typed = typedUserMessage(line);
                if (typed != null) {
                    String said = IDE_WRAPPER.matcher(typed.get("text").getAsString()).replaceAll("")
                            .replace('\n', ' ').trim();
                    first = said.length() > 100 ? said.substring(0, 100).trim() : said;
                }
            }
        }
        String base = !custom.isEmpty() ? custom : !ai.isEmpty() ? ai : !first.isEmpty() ? first : "Forked session";
        JsonObject title = new JsonObject();
        title.addProperty("type", "custom-title");
        title.addProperty("sessionId", newId);
        title.addProperty("customTitle", base + " (fork)");
        return title.toString();
    }

    /**
     * The fork's file: the {@code kept} lines under the fork's id ({@link #forkedLines}) and the line
     * that names it. The name is looked for in the whole {@code parent}: the CLI names a
     * conversation once it is under way, often after the message a fork is cut at.
     */
    static List<String> forkOf(List<String> parent, List<String> kept, String sessionId, String newId) {
        List<String> out = forkedLines(kept, sessionId, newId);
        out.add(forkTitleLine(parent, newId));
        return out;
    }

    /**
     * Whether {@code kept} holds anything of the conversation itself. The CLI writes lines of its own
     * ahead of the first message ({@code bridge-session}, {@code queue-operation}); a fork of only
     * those is a session it cannot resume ("No conversation found"), so the first message is
     * nothing to fork, and the caller starts a new conversation with it, as the VS Code extension
     * does.
     */
    static boolean holdsAMessage(List<String> kept) {
        for (String raw : kept) {
            JsonObject line = parse(raw);
            String type = line == null ? "" : str(line, "type");
            if ("user".equals(type) || "assistant".equals(type)) return true;
        }
        return false;
    }

    private static String applyInternal(String workspaceRoot, String sessionId, String messageId,
                                        boolean restoreFiles, boolean fork) {
        JsonObject out = new JsonObject();
        try {
            // 1. Put the code back the way it was at the selected message.
            int restored = 0;
            for (Restore r : restoreFiles ? restorePlan(workspaceRoot, sessionId, messageId)
                                          : java.util.List.<Restore>of()) {
                if (r.backup == null) {
                    Files.deleteIfExists(r.absPath);
                } else {
                    if (r.absPath.getParent() != null) Files.createDirectories(r.absPath.getParent());
                    Files.copy(r.backup, r.absPath, StandardCopyOption.REPLACE_EXISTING);
                }
                refreshWorkspaceFile(r.absPath);
                restored++;
            }
            if (restoreFiles) out.addProperty("restored", restored);
            if (!fork) return out.toString();

            // 2. Fork: transcript lines BEFORE the selected message become a new
            //    session; the message itself goes back to the composer instead.
            List<String> raw = readSessionRaw(workspaceRoot, sessionId);
            int cut = -1;
            String prompt = "";
            List<String> kept = new ArrayList<>();
            List<String> blobs = new ArrayList<>();
            for (int i = 0; i < raw.size(); i++) {
                JsonObject line = parse(raw.get(i));
                if (line == null) { if (cut < 0) kept.add(raw.get(i)); continue; }
                if (cut < 0 && isCutPoint(line, messageId)) cut = i;
                if (cut < 0) {
                    kept.add(raw.get(i));
                    collectBlobs(line, blobs);
                }
                if (prompt.isEmpty()) {
                    JsonObject m = typedUserMessage(line);
                    if (m == null) m = queuedUserMessage(line);
                    if (m != null && messageId.equals(m.get("id").getAsString()))
                        prompt = m.get("text").getAsString();
                }
            }
            String newId = "";
            if (cut > 0 && holdsAMessage(kept)) {
                newId = UUID.randomUUID().toString();
                Path forked = sessionFile(workspaceRoot, newId);
                Files.write(forked, forkOf(raw, kept, sessionId, newId), StandardCharsets.UTF_8);
                copyBackupBlobs(sessionId, newId, blobs);
                copySessionPrefs(sessionId, newId);
            }
            out.addProperty("sessionId", newId);
            out.addProperty("prompt", prompt);
        } catch (Throwable t) {
            out.addProperty("error", String.valueOf(t.getMessage()));
        }
        return out.toString();
    }

    // ── Restore plan ─────────────────────────────────────────────────────────

    private static final class Restore {
        final String relPath;
        final Path absPath;
        final Path backup;    // null = file did not exist at the checkpoint → delete
        final int adds, dels;
        Restore(String relPath, Path absPath, Path backup, int adds, int dels) {
            this.relPath = relPath; this.absPath = absPath; this.backup = backup;
            this.adds = adds; this.dels = dels;
        }
    }

    /**
     * Every file's backup representing its content at {@code messageId}, or null
     * if that message was never checkpointed.
     *
     * <p>A file enters the CLI's registry at its FIRST edit — which runs AFTER
     * that message's {@code file-history-snapshot} line was already written, so
     * the snapshot alone never mentions the file the turn is about to change. The
     * CLI back-fills it with a separate {@code file-history-delta} line:
     *
     * <pre>{@code
     * {"type":"file-history-delta","snapshotMessageId":"<the asking message>",
     *  "trackingPath":"src\\Foo.java",
     *  "backup":{"backupFileName":"<hash>@v1","version":1,...}}
     * }</pre>
     *
     * <p>That backup is the PRE-edit content, and folding it into the snapshot it
     * names is exactly what the CLI's own reducer does in memory. Reading only the
     * snapshot lines left those entries invisible, so the forward merge fell
     * through to the NEXT snapshot — which already points at the POST-edit
     * version, byte-identical to what was on disk. Every comparison then came out
     * equal and the dialog always said the code had not changed: rewind could
     * never undo an edit.
     *
     * <p>Measured over every transcript on disk: folding the deltas in changes
     * 1402 (rewind point, file) resolutions from {@code @v2} to the correct
     * {@code @v1}, recovers 261 files that resolved to nothing at all, and in 3
     * places stops a rewind from writing post-edit content over a file that was
     * already correctly rewound — i.e. applying the edit instead of undoing it.
     * Nothing is lost: no pair resolves from the snapshots alone but not with the
     * deltas folded in.
     *
     * <p>The forward merge still matters for files a LATER turn first touched:
     * their delta lands on that later message, and first-wins keeps M's own view.
     * A file created during a turn is recorded as a null backup (restoring it
     * deletes the file).
     */
    private static JsonObject snapshotFor(String workspaceRoot, String sessionId,
                                          String messageId) throws Exception {
        // First-appearance order == message order (the initial snapshot line
        // precedes its user message); the LAST registry per message wins
        // (mid-turn updates rewrite the same snapshot with more files).
        java.util.LinkedHashMap<String, JsonObject> snaps = new java.util.LinkedHashMap<>();
        List<JsonObject> lines = readSession(workspaceRoot, sessionId);
        for (JsonObject line : lines) {
            if (!"file-history-snapshot".equals(str(line, "type"))) continue;
            JsonObject snap = obj(line, "snapshot");
            if (snap == null) continue;
            String mid = str(snap, "messageId");
            JsonObject tb = obj(snap, "trackedFileBackups");
            if (!mid.isEmpty() && tb != null) snaps.put(mid, tb.deepCopy());
        }
        // Second pass: the back-filled PRE-edit backups. A delta only ever ADDS a
        // file its snapshot didn't know about and never overwrites one it did —
        // the CLI's own reducer skips a path that is already tracked.
        for (JsonObject line : lines) {
            if (!"file-history-delta".equals(str(line, "type"))) continue;
            String smid = str(line, "snapshotMessageId");
            String path = str(line, "trackingPath");
            JsonObject backup = obj(line, "backup");
            if (smid.isEmpty() || path.isEmpty() || backup == null) continue;
            JsonObject registry = snaps.get(smid);
            if (registry != null && !registry.has(path)) registry.add(path, backup);
        }
        if (!snaps.containsKey(messageId)) return null;
        JsonObject merged = new JsonObject();
        boolean reached = false;
        for (Map.Entry<String, JsonObject> s : snaps.entrySet()) {
            if (!reached) {
                if (!s.getKey().equals(messageId)) continue;
                reached = true;
            }
            for (Map.Entry<String, JsonElement> f : s.getValue().entrySet()) {
                if (!merged.has(f.getKey())) merged.add(f.getKey(), f.getValue());
            }
        }
        return merged;
    }

    /** Files whose on-disk content differs from the checkpoint at {@code messageId}. */
    private static List<Restore> restorePlan(String workspaceRoot, String sessionId,
                                             String messageId) throws Exception {
        List<Restore> plan = new ArrayList<>();
        JsonObject registry = snapshotFor(workspaceRoot, sessionId, messageId);
        if (registry == null) return plan;

        Path historyDir = claudeHome().resolve("file-history").resolve(sessionId);
        for (Map.Entry<String, JsonElement> e : registry.entrySet()) {
            if (!e.getValue().isJsonObject()) continue;
            JsonObject entry = e.getValue().getAsJsonObject();
            String rel = e.getKey();
            Path abs = resolvePath(workspaceRoot, rel);

            Path backup = null;
            byte[] target = null;   // null = file should not exist at the checkpoint
            JsonElement bf = entry.get("backupFileName");
            if (bf != null && !bf.isJsonNull()) {
                String name = bf.getAsString();
                if (name.contains("/") || name.contains("\\") || name.contains("..")) continue;
                backup = historyDir.resolve(name);
                if (!Files.isRegularFile(backup)) continue;   // blob missing — leave the file alone
                target = Files.readAllBytes(backup);
            }
            byte[] current = Files.isRegularFile(abs) ? Files.readAllBytes(abs) : null;

            if (java.util.Arrays.equals(current, target)) continue;              // already at checkpoint
            if (current == null && target == null) continue;
            int[] counts = diffCounts(text(current), text(target));
            plan.add(new Restore(rel, abs, backup, counts[0], counts[1]));
        }
        return plan;
    }

    /** {adds, dels} turning {@code current} into {@code target} (guarded line LCS). */
    private static int[] diffCounts(String current, String target) {
        String[] a = current.isEmpty() ? new String[0] : current.split("\n", -1);
        String[] b = target.isEmpty() ? new String[0] : target.split("\n", -1);
        int lo = 0, ahi = a.length, bhi = b.length;
        while (lo < ahi && lo < bhi && a[lo].equals(b[lo])) lo++;
        while (ahi > lo && bhi > lo && a[ahi - 1].equals(b[bhi - 1])) { ahi--; bhi--; }
        int n = ahi - lo, m = bhi - lo;
        if (n == 0 || m == 0 || (long) n * m > 1_000_000L)
            return new int[] { m, n };   // too big for LCS — count the whole middle
        int[] prev = new int[m + 1], cur = new int[m + 1];
        for (int i = n - 1; i >= 0; i--) {
            for (int j = m - 1; j >= 0; j--) {
                cur[j] = a[lo + i].equals(b[lo + j]) ? prev[j + 1] + 1
                                                     : Math.max(prev[j], cur[j + 1]);
            }
            int[] t = prev; prev = cur; cur = t;
            java.util.Arrays.fill(cur, 0);
        }
        int common = prev[0];
        return new int[] { m - common, n - common };
    }

    private static String text(byte[] bytes) {
        return bytes == null ? "" : new String(bytes, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    // ── Fork helpers ─────────────────────────────────────────────────────────

    /** The fork keeps everything before the selected message — cutting at its
     *  own snapshot line (which the CLI writes just ahead of the message). */
    static boolean isCutPoint(JsonObject line, String messageId) {
        String type = str(line, "type");
        if ("user".equals(type) && messageId.equals(str(line, "uuid"))) return true;
        if ("file-history-snapshot".equals(type) && messageId.equals(str(line, "messageId"))
                && !bool(line, "isSnapshotUpdate")) return true;
        // A message sent while Claude was working has no user line and no snapshot of its
        // own: the attachment that hands it to Claude is the line to cut at.
        if (queuedUserMessage(line) != null && messageId.equals(str(line, "uuid"))) return true;
        return false;
    }

    /** Whether {@code messageId} is a message sent while Claude was working. */
    private static boolean isQueuedMessage(String workspaceRoot, String sessionId, String messageId) {
        try {
            for (JsonObject line : readSession(workspaceRoot, sessionId)) {
                if (messageId.equals(str(line, "uuid")) && queuedUserMessage(line) != null) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static void collectBlobs(JsonObject line, List<String> blobs) {
        if (!"file-history-snapshot".equals(str(line, "type"))) return;
        JsonObject snap = obj(line, "snapshot");
        JsonObject tb = snap == null ? null : obj(snap, "trackedFileBackups");
        if (tb == null) return;
        for (Map.Entry<String, JsonElement> e : tb.entrySet()) {
            if (!e.getValue().isJsonObject()) continue;
            JsonElement bf = e.getValue().getAsJsonObject().get("backupFileName");
            if (bf != null && !bf.isJsonNull()) blobs.add(bf.getAsString());
        }
    }

    /** Backup blobs referenced by the kept transcript move with the fork so the
     *  forked session can be rewound too. */
    private static void copyBackupBlobs(String oldId, String newId, List<String> blobs) {
        try {
            Path oldDir = claudeHome().resolve("file-history").resolve(oldId);
            Path newDir = claudeHome().resolve("file-history").resolve(newId);
            boolean made = false;
            for (String name : new java.util.LinkedHashSet<>(blobs)) {
                if (name.contains("/") || name.contains("\\") || name.contains("..")) continue;
                Path src = oldDir.resolve(name);
                if (!Files.isRegularFile(src)) continue;
                if (!made) { Files.createDirectories(newDir); made = true; }
                Files.copy(src, newDir.resolve(name), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Throwable ignored) {}
    }

    /** Carry the composer sidecar (effort/model/thinking/permission mode) to the
     *  forked session. */
    private static void copySessionPrefs(String oldId, String newId) {
        try {
            JsonObject p = JsonParser.parseString(
                    com.anthropic.claudecode.eclipse.ui.SessionPrefsStore.load(oldId)).getAsJsonObject();
            if (p.size() == 0) return;
            com.anthropic.claudecode.eclipse.ui.SessionPrefsStore.save(newId,
                    str(p, "effort"), str(p, "model"), str(p, "thinking"), str(p, "permMode"),
                    str(p, "ultracode"));
        } catch (Throwable ignored) {}
    }

    // ── Transcript parsing ───────────────────────────────────────────────────

    /** A typed user message as {@code {id,text,ts}}, or null for anything else
     *  (tool results, system-injected notifications, meta, sidechains). */
    private static JsonObject typedUserMessage(JsonObject line) {
        if (!"user".equals(str(line, "type"))) return null;
        if (bool(line, "isMeta") || bool(line, "isSidechain") || bool(line, "isCompactSummary")) return null;
        if (line.has("origin") && line.get("origin").isJsonObject()) return null;   // e.g. task notifications
        if ("system".equals(str(line, "promptSource"))) return null;
        JsonObject msg = obj(line, "message");
        if (msg == null || !"user".equals(str(msg, "role"))) return null;
        String text = promptText(msg.get("content"));
        if (text == null) return null;
        String uuid = str(line, "uuid");
        if (uuid.isEmpty()) return null;
        JsonObject out = new JsonObject();
        out.addProperty("id", uuid);
        out.addProperty("text", text);
        out.addProperty("ts", str(line, "timestamp"));
        return out;
    }

    /**
     * A message the user sent while Claude was working, as {@code {id,text,ts}}, or null for
     * anything else. The CLI does not write a user line for it: it queues it and, when it
     * hands it over, writes an attachment of type {@code queued_command} carrying the words
     * ({@code commandMode} "prompt"; a background task's notice is queued the same way and is
     * nobody's message). The {@code id} is that line's own uuid — its {@code source_uuid}
     * matches no line when the sender gave the message none, as this plugin does not. Not in
     * {@link #list}: the message may also have a user line of its own (an interrupted turn
     * writes both), and that line is the one the list names.
     */
    static JsonObject queuedUserMessage(JsonObject line) {
        if (!"attachment".equals(str(line, "type"))) return null;
        JsonObject a = obj(line, "attachment");
        if (a == null || !"queued_command".equals(str(a, "type")) || !"prompt".equals(str(a, "commandMode")))
            return null;
        String text = promptText(a.get("prompt"));
        String uuid = str(line, "uuid");
        if (text == null || uuid.isEmpty()) return null;
        JsonObject out = new JsonObject();
        out.addProperty("id", uuid);
        out.addProperty("text", text);
        String ts = str(a, "timestamp");
        out.addProperty("ts", ts.isEmpty() ? str(line, "timestamp") : ts);
        return out;
    }

    /**
     * The typed prompt inside a user line's {@code content}, or null when there
     * isn't one. A plain string is the common case; a message sent WITH IMAGES is
     * stored as content blocks instead, so its {@code text} blocks are joined —
     * without this, every image-bearing message vanished from the rewind list and
     * forking from one lost its prompt. An array with no text block is a
     * tool_result turn and still yields null.
     */
    private static String promptText(JsonElement content) {
        if (content == null) return null;
        if (content.isJsonPrimitive()) return content.getAsString();
        if (!content.isJsonArray()) return null;
        StringBuilder sb = new StringBuilder();
        for (JsonElement b : content.getAsJsonArray()) {
            if (!b.isJsonObject()) continue;
            JsonObject blk = b.getAsJsonObject();
            if (!"text".equals(str(blk, "type"))) continue;
            String t = str(blk, "text");
            if (t.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(t);
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static List<JsonObject> readSession(String workspaceRoot, String sessionId) throws Exception {
        List<JsonObject> out = new ArrayList<>();
        for (String raw : readSessionRaw(workspaceRoot, sessionId)) {
            JsonObject o = parse(raw);
            if (o != null) out.add(o);
        }
        return out;
    }

    private static List<String> readSessionRaw(String workspaceRoot, String sessionId) throws Exception {
        Path p = sessionFile(workspaceRoot, sessionId);
        if (!Files.isRegularFile(p)) throw new Exception("Session transcript not found.");
        return Files.readAllLines(p, StandardCharsets.UTF_8);
    }

    static Path sessionFile(String workspaceRoot, String sessionId) throws Exception {
        if (sessionId == null || sessionId.isEmpty() || sessionId.contains("/")
                || sessionId.contains("\\") || sessionId.contains(".."))
            throw new Exception("Bad session id.");
        return claudeHome().resolve("projects").resolve(projectHash(workspaceRoot))
                .resolve(sessionId + ".jsonl");
    }

    private static Path claudeHome() {
        return ClaudeConfigDir.path();
    }

    /** Same algorithm as session.rs: every non-ASCII-alphanumeric char becomes '-'. */
    private static String projectHash(String root) {
        StringBuilder sb = new StringBuilder(root.length());
        for (int i = 0; i < root.length(); i++) {
            char c = root.charAt(i);
            boolean alnum = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
            sb.append(alnum ? c : '-');
        }
        return sb.toString();
    }

    /** Tracked-backup keys are relative to the session cwd (the workspace root). */
    private static Path resolvePath(String workspaceRoot, String rel) {
        Path p = Paths.get(rel);
        return p.isAbsolute() ? p : Paths.get(workspaceRoot).resolve(p);
    }

    private static void refreshWorkspaceFile(Path abs) {
        try {
            var file = org.eclipse.core.resources.ResourcesPlugin.getWorkspace().getRoot()
                    .getFileForLocation(org.eclipse.core.runtime.Path.fromOSString(abs.toString()));
            if (file != null)
                file.refreshLocal(org.eclipse.core.resources.IResource.DEPTH_ZERO, null);
        } catch (Throwable ignored) {}
    }

    private static JsonObject parse(String raw) {
        try {
            JsonElement e = JsonParser.parseString(raw);
            return e.isJsonObject() ? e.getAsJsonObject() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String str(JsonObject o, String k) {
        JsonElement e = o.get(k);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : "";
    }

    private static boolean bool(JsonObject o, String k) {
        JsonElement e = o.get(k);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean() && e.getAsBoolean();
    }

    private static JsonObject obj(JsonObject o, String k) {
        JsonElement e = o.get(k);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }
}
