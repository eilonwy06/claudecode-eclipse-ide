package com.anthropic.claudecode.eclipse.chat;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.compare.rangedifferencer.IRangeComparator;
import org.eclipse.compare.rangedifferencer.RangeDifference;
import org.eclipse.compare.rangedifferencer.RangeDifferencer;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * What a conversation has changed in its folder: the "+12 −3" button over the Claude Code view
 * and the Claude Changes view it opens.
 *
 * <p>As the extension does it, a file's "before" is the first copy the CLI kept of it in the
 * session's file history (the {@code file-history-snapshot} and {@code file-history-delta}
 * lines of the transcript; a {@code null} copy means the file did not exist yet), and its "now"
 * is what is on disk. Files outside the conversation's folder are left out, and so are the
 * CLI's own files and, outside the folder, temporary ones. A file whose first copy was taken
 * late (its first sighting is not version 1), is too large, is not text or is a link is
 * reported as one that could not be compared rather than counted.
 *
 * <p>Reading is incremental: the transcript is read from where the last count stopped, a line
 * that is not a file-history line is skipped after its first bytes, and a file is compared
 * again only when its size, time or first copy has changed. The button's numbers and the
 * view's hunks come from the same line diff ({@link #differences}).
 */
public final class SessionChanges {

    static final int MAX_FILE_BYTES = 2 * 1024 * 1024;
    static final int MAX_LINES = 50_000;
    static final int MAX_FILES = 500;
    private static final int MAX_TRACKED = 5_000;
    private static final int MAX_HISTORY_LINE = 8 * 1024 * 1024;
    private static final byte[] PREFIX = "{\"type\":\"file-history-".getBytes(StandardCharsets.UTF_8);
    private static final boolean FOLD_CASE = isWindows() || isMac();

    private SessionChanges() {}

    /** Where a file started in this session: its first kept copy. */
    static final class Start {
        final Path path;
        /** The copy's name in {@code file-history/<session>/}; null when the file did not exist. */
        final String backupFileName;
        final long takenAt;
        /** The copy was not taken before the first change, so the "before" is not known. */
        boolean late;

        Start(Path path, String backupFileName, long takenAt, boolean late) {
            this.path = path; this.backupFileName = backupFileName; this.takenAt = takenAt; this.late = late;
        }
    }

    /** One file of the comparison. */
    public static final class Change {
        public final Path path;
        /** The path as shown: relative to the folder when inside it. */
        public final String shown;
        /** {@code changed}, {@code deleted}, {@code same} or {@code skipped}. */
        public final String state;
        /** For a skipped file: {@code large}, {@code not text}, {@code link}, {@code outside},
         *  {@code no copy}, or null for one left out for another reason. */
        public final String skippedAs;
        public final int added;
        public final int removed;
        /** True when there was no earlier copy because Claude created the file. */
        public final boolean created;
        final Start start;
        final String stamp;

        Change(Path path, String shown, String state, String skippedAs, int added, int removed,
               boolean created, Start start, String stamp) {
            this.path = path; this.shown = shown; this.state = state; this.skippedAs = skippedAs;
            this.added = added; this.removed = removed; this.created = created;
            this.start = start; this.stamp = stamp;
        }

        /** Counted in the button and listed in the view. */
        public boolean differs() {
            return "changed".equals(state) || "deleted".equals(state);
        }

        /** The view's status letter: A for a file Claude created, D for one it deleted, else M. */
        public String status() {
            if ("deleted".equals(state)) return "D";
            return created ? "A" : "M";
        }
    }

    /** The button's numbers. */
    public record Summary(int files, int added, int removed) {
        public String toJson() {
            return "{\"files\":" + files + ",\"added\":" + added + ",\"removed\":" + removed + "}";
        }
    }

    /** What has been read of one session's transcript, and what was compared last time. */
    static final class Session {
        final Path transcript;
        final Path historyDir;
        final Path folder;
        String identity = "";
        long readTo;
        final LinkedHashMap<String, Start> byPath = new LinkedHashMap<>();
        final Map<String, Start> byName = new HashMap<>();
        final Set<String> trackedNames = new HashSet<>();
        final Map<String, Change> compared = new HashMap<>();

        Session(Path transcript, Path historyDir, Path folder) {
            this.transcript = transcript; this.historyDir = historyDir; this.folder = folder;
        }

        void reset(String identity) {
            this.identity = identity; readTo = 0;
            byPath.clear(); byName.clear(); trackedNames.clear(); compared.clear();
        }
    }

    private static final Map<String, Session> SESSIONS = new LinkedHashMap<>(16, 0.75f, true) {
        private static final long serialVersionUID = 1L;
        @Override protected boolean removeEldestEntry(Map.Entry<String, Session> eldest) { return size() > 8; }
    };

    /** Compares a conversation's files. Empty when its transcript is not there. Not on the UI thread. */
    public static List<Change> compare(String folder, String sessionId) {
        Path transcript;
        try {
            transcript = RewindService.sessionFile(folder, sessionId);
        } catch (Exception e) {
            return List.of();
        }
        Path config = ClaudeConfigDir.path();
        Path history = config.resolve("file-history").resolve(sessionId);
        String key = folder + "\n" + sessionId;
        Session s;
        synchronized (SESSIONS) {
            s = SESSIONS.computeIfAbsent(key, k -> new Session(transcript, history, Paths.get(folder)));
        }
        synchronized (s) {
            return compare(s, config, Paths.get(System.getProperty("java.io.tmpdir", "")));
        }
    }

    /** Adds up the files that differ. */
    public static Summary summary(List<Change> changes) {
        int files = 0, added = 0, removed = 0;
        for (Change c : changes) {
            if (!c.differs()) continue;
            files++; added += c.added; removed += c.removed;
        }
        return new Summary(files, added, removed);
    }

    /** The files that differ, by path, as the view lists them. */
    public static List<Change> differing(List<Change> changes) {
        List<Change> out = new ArrayList<>();
        for (Change c : changes) if (c.differs()) out.add(c);
        out.sort(Comparator.comparing(c -> c.shown.toLowerCase(Locale.ROOT)));
        return out;
    }

    /** The two sides of a file, as text with LF line ends: [before, now]. A side that does not
     *  exist is "". Null when either side cannot be read as text any more. */
    public static String[] texts(String folder, String sessionId, Change c) {
        try {
            Path history = ClaudeConfigDir.path().resolve("file-history").resolve(sessionId);
            byte[] before = c.start.backupFileName == null ? null : readCopy(history, c.start.backupFileName);
            byte[] now = Files.isRegularFile(c.path, LinkOption.NOFOLLOW_LINKS) ? readLimited(c.path) : null;
            return new String[] { before == null ? "" : text(before), now == null ? "" : text(now) };
        } catch (Exception e) {
            return null;
        }
    }

    /** A text's lines, without the empty one after a final line end. */
    public static String[] lines(String text) {
        if (text.isEmpty()) return new String[0];
        String[] l = text.split("\n", -1);
        return text.endsWith("\n") ? java.util.Arrays.copyOf(l, l.length - 1) : l;
    }

    /** Where the two sides differ, line by line: left is before, right is now. */
    public static RangeDifference[] differences(String[] before, String[] now) {
        return RangeDifferencer.findDifferences(new Lines(before), new Lines(now));
    }

    // ---------------------------------------------------------------- comparing

    static List<Change> compare(Session s, Path configDir, Path tmpDir) {
        if (!Files.isRegularFile(s.transcript)) return List.of();
        try {
            read(s);
        } catch (Exception e) {
            return List.of();
        }
        Path folder = real(s.folder);
        Path config = real(configDir);
        Path tmp = tmpDir.toString().isEmpty() ? null : real(tmpDir);
        List<Change> out = new ArrayList<>();
        int compared = 0;
        for (Start start : s.byPath.values()) {
            Path p = realFile(start.path);
            boolean inside = within(folder, p);
            if (within(config, p) || (!inside && tmp != null && within(tmp, p))) continue;
            String shown = inside ? folder.relativize(p).toString() : p.toString();
            String key = fold(p.toString());
            String stamp = stamp(p) + "|" + start.backupFileName + "|" + start.late + "|" + inside;
            Change last = s.compared.get(key);
            if (last != null && last.stamp.equals(stamp)) { out.add(last); continue; }
            Change c;
            if (!inside) c = skipped(p, shown, "outside", start, stamp);
            else if (start.late) c = skipped(p, shown, "no copy", start, stamp);
            else if (compared >= MAX_FILES) c = skipped(p, shown, null, start, stamp);
            else { compared++; c = compareFile(s, p, shown, start, stamp); }
            s.compared.put(key, c);
            out.add(c);
        }
        return out;
    }

    private static Change compareFile(Session s, Path p, String shown, Start start, String stamp) {
        try {
            if (Files.isSymbolicLink(p)) return skipped(p, shown, "link", start, stamp);
            boolean exists = Files.exists(p, LinkOption.NOFOLLOW_LINKS);
            if (exists && !Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) return skipped(p, shown, "not text", start, stamp);
            byte[] before = start.backupFileName == null ? null : readCopy(s.historyDir, start.backupFileName);
            byte[] now = exists ? readLimited(p) : null;
            boolean created = start.backupFileName == null;
            if (before == null && now == null) return new Change(p, shown, "same", null, 0, 0, created, start, stamp);
            if (before != null && now != null && java.util.Arrays.equals(before, now))
                return new Change(p, shown, "same", null, 0, 0, created, start, stamp);
            String[] a = before == null ? new String[0] : checkedLines(before);
            String[] b = now == null ? new String[0] : checkedLines(now);
            int added = 0, removed = 0;
            for (RangeDifference d : differences(a, b)) {
                removed += d.leftLength();
                added += d.rightLength();
            }
            String state = added == 0 && removed == 0 ? "same" : now != null ? "changed" : "deleted";
            return new Change(p, shown, state, null, added, removed, created, start, stamp);
        } catch (Skip e) {
            return skipped(p, shown, e.as, start, stamp);
        } catch (Exception e) {
            return skipped(p, shown, null, start, stamp);
        }
    }

    private static Change skipped(Path p, String shown, String as, Start start, String stamp) {
        return new Change(p, shown, "skipped", as, 0, 0, start.backupFileName == null, start, stamp);
    }

    /** Why a file was not compared. */
    static final class Skip extends Exception {
        private static final long serialVersionUID = 1L;
        final String as;
        Skip(String as) { super(as, null, false, false); this.as = as; }
    }

    private static String[] checkedLines(byte[] bytes) throws Skip {
        boolean utf16 = bytes.length >= 2 && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xfe;
        if (!utf16) {
            int n = Math.min(bytes.length, 8000);
            for (int i = 0; i < n; i++) if (bytes[i] == 0) throw new Skip("not text");
        }
        String[] l = lines(text(bytes));
        if (l.length > MAX_LINES) throw new Skip("large");
        return l;
    }

    static String text(byte[] bytes) {
        boolean utf16 = bytes.length >= 2 && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xfe;
        String t = utf16 ? new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE)
                         : new String(bytes, StandardCharsets.UTF_8);
        if (t.startsWith("﻿")) t = t.substring(1);
        return t.replace("\r\n", "\n");
    }

    private static byte[] readCopy(Path historyDir, String name) throws Exception {
        if (name.contains("/") || name.contains("\\") || name.contains("..")) throw new Skip(null);
        Path p = historyDir.resolve(name);
        if (!Files.isRegularFile(p)) throw new Skip("no copy");
        return readLimited(p);
    }

    private static byte[] readLimited(Path p) throws Exception {
        if (Files.size(p) > MAX_FILE_BYTES) throw new Skip("large");
        return Files.readAllBytes(p);
    }

    private static String stamp(Path p) {
        try {
            BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return a.size() + ":" + a.lastModifiedTime().toMillis() + ":" + a.isSymbolicLink();
        } catch (Exception e) {
            return "absent";
        }
    }

    // ---------------------------------------------------------------- reading the transcript

    /** Reads what was added to the transcript since the last time. */
    static void read(Session s) throws Exception {
        try (FileChannel ch = FileChannel.open(s.transcript, StandardOpenOption.READ)) {
            BasicFileAttributes a = Files.readAttributes(s.transcript, BasicFileAttributes.class);
            String identity = String.valueOf(a.fileKey() != null ? a.fileKey() : a.creationTime().toMillis());
            long size = ch.size();
            if (!identity.equals(s.identity) || size < s.readTo) s.reset(identity);
            long pos = s.readTo, lineStart = pos;
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            boolean skip = false;
            ByteBuffer buf = ByteBuffer.allocate(1 << 20);
            while (pos < size) {
                buf.clear();
                int n = ch.read(buf, pos);
                if (n <= 0) break;
                byte[] arr = buf.array();
                for (int i = 0; i < n; i++) {
                    byte b = arr[i];
                    if (b == '\n') {
                        if (!skip && line.size() > 0) note(s, line.toByteArray());
                        line.reset();
                        skip = false;
                        lineStart = pos + i + 1;
                    } else if (!skip) {
                        line.write(b);
                        int len = line.size();
                        if ((len <= PREFIX.length && b != PREFIX[len - 1]) || len > MAX_HISTORY_LINE) {
                            skip = true;
                            line.reset();
                        }
                    }
                }
                pos += n;
            }
            s.readTo = lineStart;   // an unfinished last line is read again next time
        }
    }

    private static void note(Session s, byte[] raw) {
        JsonObject o;
        try {
            JsonElement e = JsonParser.parseString(new String(raw, StandardCharsets.UTF_8));
            if (!e.isJsonObject()) return;
            o = e.getAsJsonObject();
        } catch (Exception e) {
            return;
        }
        String type = str(o, "type");
        if ("file-history-delta".equals(type)) {
            JsonElement b = o.get("backup");
            if (b != null && b.isJsonObject()) keep(s, str(o, "trackingPath"), b.getAsJsonObject());
        } else if ("file-history-snapshot".equals(type)) {
            JsonElement snap = o.get("snapshot");
            if (snap == null || !snap.isJsonObject()) return;
            JsonElement tracked = snap.getAsJsonObject().get("trackedFileBackups");
            if (tracked == null || !tracked.isJsonObject()) return;
            for (Map.Entry<String, JsonElement> f : tracked.getAsJsonObject().entrySet()) {
                if (f.getValue().isJsonObject()) keep(s, f.getKey(), f.getValue().getAsJsonObject());
            }
        }
    }

    /** First sighting of a path wins: that is the copy from before Claude first changed it. */
    private static void keep(Session s, String tracked, JsonObject backup) {
        if (tracked == null || tracked.isEmpty() || s.byPath.size() >= MAX_TRACKED) return;
        JsonElement nameEl = backup.get("backupFileName");
        String name;
        if (nameEl == null || nameEl.isJsonNull()) name = null;
        else if (nameEl.isJsonPrimitive() && nameEl.getAsJsonPrimitive().isString()) name = nameEl.getAsString();
        else return;
        long takenAt = 0;
        try { takenAt = Instant.parse(str(backup, "backupTime")).toEpochMilli(); } catch (Exception ignored) {}
        if (name != null) {
            Start same = s.byName.get(name);
            if (same != null && takenAt > same.takenAt) same.late = true;
        }
        Path p;
        try {
            String parent = str(backup, "realParentDir");
            Path tp = Paths.get(tracked);
            if (!parent.isEmpty() && Paths.get(parent).isAbsolute()) {
                Path base = tp.getFileName();
                if (base == null) return;
                p = Paths.get(parent).resolve(base.toString());
            } else {
                p = tp.isAbsolute() ? tp : s.folder.resolve(tp);
            }
            p = p.toAbsolutePath().normalize();
        } catch (Exception e) {
            return;
        }
        String key = fold(p.toString());
        if (s.byPath.containsKey(key)) return;
        int version = 1;
        JsonElement v = backup.get("version");
        if (v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber()) version = v.getAsInt();
        boolean late = version != 1 && !s.trackedNames.contains(tracked);
        s.trackedNames.add(tracked);
        Start start = new Start(p, name, takenAt, late);
        s.byPath.put(key, start);
        if (name != null) s.byName.put(name, start);
    }

    // ---------------------------------------------------------------- small helpers

    /** A folder as the files under it are written: Windows gives the temp folder by its short
     *  name (WINDOW~1), while the CLI records paths by their long one. */
    private static Path real(Path dir) {
        Path p = dir.toAbsolutePath().normalize();
        try { return p.toRealPath(); } catch (Exception e) { return p; }
    }

    /** A file's path in the same long form as {@link #real}: its folder resolved, the file itself
     *  not (a link stays the link, to be reported as one), and missing folders kept as written. */
    private static Path realFile(Path file) {
        Path p = file.toAbsolutePath().normalize();
        Path parent = p.getParent(), name = p.getFileName();
        if (parent == null || name == null) return p;
        Path dir = Files.isDirectory(parent) ? real(parent) : realFile(parent);
        return dir.resolve(name.toString());
    }

    private static boolean within(Path dir, Path p) {
        String d = fold(dir.toString()), f = fold(p.toString());
        String sep = dir.getFileSystem().getSeparator();
        return f.equals(d) || f.startsWith(d.endsWith(sep) ? d : d + sep);
    }

    private static String fold(String s) {
        return FOLD_CASE ? s.toLowerCase(Locale.ROOT) : s;
    }

    private static String str(JsonObject o, String k) {
        JsonElement e = o.get(k);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : "";
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private static boolean isMac() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
    }

    /** Lines as the compare engine wants them. */
    private static final class Lines implements IRangeComparator {
        private final String[] lines;
        Lines(String[] lines) { this.lines = lines; }
        @Override public int getRangeCount() { return lines.length; }
        @Override public boolean rangesEqual(int i, IRangeComparator other, int j) {
            return other instanceof Lines o && lines[i].equals(o.lines[j]);
        }
        @Override public boolean skipRangeComparison(int length, int maxLength, IRangeComparator other) { return false; }
    }

}
