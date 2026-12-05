package com.anthropic.claudecode.eclipse.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * What the "+N −M" button counts and the Claude Changes view lists: each file's first kept copy
 * in the session's file history against what is on disk.
 */
class SessionChangesTest {

    // Not @TempDir: under the CI's OSGi test launch the bundle cannot load that annotation.
    Path tmp;
    Path folder, history, config, transcript, elsewhere;

    @BeforeEach
    void setUp() throws Exception {
        tmp = Files.createTempDirectory("session-changes");
        folder = Files.createDirectories(tmp.resolve("work"));
        config = Files.createDirectories(tmp.resolve("config"));
        history = Files.createDirectories(config.resolve("file-history").resolve("s1"));
        elsewhere = Files.createDirectories(tmp.resolve("elsewhere"));
        transcript = config.resolve("s1.jsonl");
        Files.writeString(transcript, "");
    }

    @AfterEach
    void tearDown() throws Exception {
        try (var walk = Files.walk(tmp)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        }
    }

    private SessionChanges.Session session() {
        return new SessionChanges.Session(transcript, history, folder);
    }

    private List<SessionChanges.Change> compare(SessionChanges.Session s) {
        return SessionChanges.compare(s, config, tmp.resolve("no-such-tmp"));
    }

    private void line(String json) throws Exception {
        Files.writeString(transcript, json + "\n", StandardOpenOption.APPEND);
    }

    private static String esc(String s) { return s.replace("\\", "\\\\"); }

    private static String entry(String name, int version) {
        return "{\"backupFileName\":" + (name == null ? "null" : "\"" + name + "\"") + ",\"version\":" + version
                + ",\"backupTime\":\"2026-12-03T01:00:00.000Z\"}";
    }

    private void snapshot(String path, String name, int version) throws Exception {
        line("{\"type\":\"file-history-snapshot\",\"messageId\":\"m\",\"snapshot\":{\"messageId\":\"m\","
                + "\"trackedFileBackups\":{\"" + esc(path) + "\":" + entry(name, version) + "}},\"isSnapshotUpdate\":false}");
    }

    private void delta(String path, String name, int version) throws Exception {
        line("{\"type\":\"file-history-delta\",\"messageId\":\"x\",\"snapshotMessageId\":\"m\",\"trackingPath\":\""
                + esc(path) + "\",\"backup\":" + entry(name, version) + "}");
    }

    private void copy(String name, String text) throws Exception {
        Files.writeString(history.resolve(name), text);
    }

    private SessionChanges.Change find(List<SessionChanges.Change> l, String file) {
        return l.stream().filter(c -> c.path.getFileName().toString().equals(file)).findFirst().orElse(null);
    }

    @Test
    void anEditedFileCountsItsAddedAndRemovedLines() throws Exception {
        copy("a@v1", "one\ntwo\nthree\n");
        Files.writeString(folder.resolve("a.txt"), "one\nTWO\nthree\nfour\n");
        snapshot("a.txt", "a@v1", 1);
        SessionChanges.Change c = find(compare(session()), "a.txt");
        assertNotNull(c);
        assertEquals("changed", c.state);
        assertEquals("M", c.status());
        assertEquals(2, c.added);
        assertEquals(1, c.removed);
    }

    @Test
    void aCreatedFileIsAddedLines() throws Exception {
        Files.writeString(folder.resolve("new.txt"), "a\nb\nc\n");
        delta("new.txt", null, 1);
        SessionChanges.Change c = find(compare(session()), "new.txt");
        assertEquals("changed", c.state);
        assertEquals("A", c.status());
        assertEquals(3, c.added);
        assertEquals(0, c.removed);
    }

    @Test
    void aDeletedFileIsRemovedLines() throws Exception {
        copy("d@v1", "x\ny\n");
        snapshot("gone.txt", "d@v1", 1);
        SessionChanges.Change c = find(compare(session()), "gone.txt");
        assertEquals("deleted", c.state);
        assertEquals("D", c.status());
        assertEquals(2, c.removed);
    }

    @Test
    void anUnchangedFileAndLineEndingsAloneAreNotCounted() throws Exception {
        copy("u@v1", "a\nb\n");
        Files.writeString(folder.resolve("u.txt"), "a\r\nb\r\n");
        snapshot("u.txt", "u@v1", 1);
        SessionChanges.Change c = find(compare(session()), "u.txt");
        assertEquals("same", c.state);
        assertEquals(0, SessionChanges.summary(compare(session())).files());
    }

    @Test
    void theFirstCopyWins() throws Exception {
        copy("f@v1", "start\n");
        copy("f@v2", "middle\n");
        Files.writeString(folder.resolve("f.txt"), "middle\n");
        snapshot("f.txt", "f@v1", 1);
        snapshot("f.txt", "f@v2", 2);
        SessionChanges.Change c = find(compare(session()), "f.txt");
        assertEquals("changed", c.state, "compared with the copy from before the first change");
        assertEquals(1, c.added);
        assertEquals(1, c.removed);
    }

    @Test
    void aCopyTakenLateIsNotCompared() throws Exception {
        copy("l@v3", "x\n");
        Files.writeString(folder.resolve("l.txt"), "y\n");
        snapshot("l.txt", "l@v3", 3);
        SessionChanges.Change c = find(compare(session()), "l.txt");
        assertEquals("skipped", c.state);
        assertEquals("no copy", c.skippedAs);
        assertFalse(c.differs());
    }

    @Test
    void aFileOutsideTheFolderIsNotCounted() throws Exception {
        Path out = elsewhere.resolve("o.txt");
        Files.writeString(out, "changed\n");
        delta(out.toString(), null, 1);
        SessionChanges.Change c = find(compare(session()), "o.txt");
        assertEquals("skipped", c.state);
        assertEquals("outside", c.skippedAs);
    }

    @Test
    void theClisOwnFilesAreLeftOut() throws Exception {
        Path plan = Files.createDirectories(config.resolve("plans")).resolve("p.md");
        Files.writeString(plan, "plan\n");
        delta(plan.toString(), null, 1);
        assertTrue(compare(session()).isEmpty());
    }

    @Test
    void aBinaryFileIsNotCompared() throws Exception {
        Files.write(folder.resolve("b.bin"), new byte[] { 1, 0, 2, 0 });
        delta("b.bin", null, 1);
        SessionChanges.Change c = find(compare(session()), "b.bin");
        assertEquals("not text", c.skippedAs);
    }

    @Test
    void theSummaryAddsUpTheFilesThatDiffer() throws Exception {
        copy("a@v1", "1\n2\n");
        Files.writeString(folder.resolve("a.txt"), "1\n2\n3\n");
        Files.writeString(folder.resolve("n.txt"), "x\ny\n");
        snapshot("a.txt", "a@v1", 1);
        delta("n.txt", null, 1);
        SessionChanges.Summary sum = SessionChanges.summary(compare(session()));
        assertEquals(2, sum.files());
        assertEquals(3, sum.added());
        assertEquals(0, sum.removed());
        assertEquals("{\"files\":2,\"added\":3,\"removed\":0}", sum.toJson());
    }

    @Test
    void readingCarriesOnFromWhereItStoppedAndWaitsForAWholeLine() throws Exception {
        // A long line that is not file history, then the first file.
        line("{\"type\":\"user\",\"message\":\"" + "z".repeat(3_000_000) + "\"}");
        Files.writeString(folder.resolve("one.txt"), "1\n");
        delta("one.txt", null, 1);
        SessionChanges.Session s = session();
        assertEquals(1, SessionChanges.summary(compare(s)).files());
        // Half a line: not read yet.
        Files.writeString(folder.resolve("two.txt"), "2\n");
        String half = "{\"type\":\"file-history-delta\",\"trackingPath\":\"two.txt\",\"backup\":";
        Files.writeString(transcript, half, StandardOpenOption.APPEND);
        assertEquals(1, SessionChanges.summary(compare(s)).files());
        Files.writeString(transcript, entry(null, 1) + "}\n", StandardOpenOption.APPEND);
        assertEquals(2, SessionChanges.summary(compare(s)).files());
    }

    @Test
    void aFileChangedAgainIsComparedAgain() throws Exception {
        copy("a@v1", "1\n");
        Path a = folder.resolve("a.txt");
        Files.writeString(a, "1\n2\n");
        snapshot("a.txt", "a@v1", 1);
        SessionChanges.Session s = session();
        assertEquals(1, find(compare(s), "a.txt").added);
        Files.writeString(a, "1\n2\n3\n4\n", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(a, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5000));
        assertEquals(3, find(compare(s), "a.txt").added);
    }

    @Test
    void theViewsTextsAndHunksAgreeWithTheCount() throws Exception {
        String[] before = SessionChanges.lines("a\nb\nc\n");
        String[] now = SessionChanges.lines("a\nB\nc\nd\n");
        int added = 0, removed = 0;
        for (var d : SessionChanges.differences(before, now)) { added += d.rightLength(); removed += d.leftLength(); }
        assertEquals(2, added);
        assertEquals(1, removed);
        assertEquals(0, SessionChanges.lines("").length);
        assertEquals(2, SessionChanges.lines("x\ny").length);
    }
}
