package com.anthropic.claudecode.eclipse.ui.handlers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Paths;

import org.eclipse.core.resources.IMarker;
import org.junit.jupiter.api.Test;

/**
 * Tests for the text "Send to Claude Terminal" and "Send to Claude Code" put at Claude's prompt
 * from the Problems and Console views.
 */
class SendToClaudeTextTest {

    private static final String FOLDER = Paths.get("work").toAbsolutePath().normalize().toString();

    @Test
    void aProblemIsItsFileAtItsLineThenItsSeverityAndMessage() {
        assertEquals("@src/A.java#L12 Error: x cannot be resolved",
                SendToClaudeText.problem("src/A.java", 12, IMarker.SEVERITY_ERROR, "x cannot be resolved"));
        assertEquals("@pom.xml#L3 Warning: Overriding managed version",
                SendToClaudeText.problem("pom.xml", 3, IMarker.SEVERITY_WARNING, "Overriding managed version"));
        assertEquals("@README.md#L1 Info: Spelling",
                SendToClaudeText.problem("README.md", 1, IMarker.SEVERITY_INFO, "Spelling"));
    }

    @Test
    void aProblemWithoutALineOrAFileSaysWhatItHas() {
        assertEquals("@app Error: Build path is incomplete",
                SendToClaudeText.problem("app", -1, IMarker.SEVERITY_ERROR, "Build path is incomplete"));
        assertEquals("Warning: Unbound classpath container",
                SendToClaudeText.problem(null, 4, IMarker.SEVERITY_WARNING, "Unbound classpath container"));
    }

    @Test
    void aMessageOverSeveralLinesIsKeptOnOne() {
        assertEquals("@A.java#L2 Error: first second",
                SendToClaudeText.problem("A.java", 2, IMarker.SEVERITY_ERROR, "first\r\n  second"));
    }

    @Test
    void aPathUnderTheFolderIsMentionedRelativeToItAndAnyOtherInFull() {
        String inside = Paths.get(FOLDER, "src", "A.java").toString();
        String outside = Paths.get(FOLDER).getParent().resolve("other").resolve("B.java").toString();

        assertEquals("src/A.java", SendToClaudeText.mentionPath(inside, FOLDER));
        assertEquals(asMentioned(outside), SendToClaudeText.mentionPath(outside, FOLDER));
        assertEquals(asMentioned(inside), SendToClaudeText.mentionPath(inside, null));
    }

    /** A full path as a mention spells it: forward slashes, quoted when it holds a space (as
     *  this machine's own folders may). */
    private static String asMentioned(String path) {
        String slashed = path.replace('\\', '/');
        return slashed.contains(" ") ? '"' + slashed + '"' : slashed;
    }

    @Test
    void aPathWithASpaceIsQuotedAsTheCliReadsIt() {
        String spaced = Paths.get(FOLDER, "my src", "A.java").toString();

        assertEquals("\"my src/A.java\"", SendToClaudeText.mentionPath(spaced, FOLDER));
        assertEquals("@\"my src/A.java\"#L4 Error: e",
                SendToClaudeText.problem(SendToClaudeText.mentionPath(spaced, FOLDER), 4, IMarker.SEVERITY_ERROR, "e"));
    }

    @Test
    void consoleTextIsTheSelectionOrElseTheLineTheCaretIsOn() {
        String doc = "first line\r\nException in thread \"main\"\r\n\tat A.main(A.java:3)\r\n";

        assertEquals("Exception in thread \"main\"\r\n\tat A.main(A.java:3)",
                SendToClaudeText.consoleText(doc, 12, 48));
        assertEquals("Exception in thread \"main\"", SendToClaudeText.consoleText(doc, 20, 0));
        assertEquals("first line", SendToClaudeText.consoleText(doc, 0, 0));
        assertEquals("\tat A.main(A.java:3)", SendToClaudeText.consoleText(doc, doc.length() - 3, 0));
    }

    @Test
    void anEmptyLineOrNothingAtAllIsNothingToSend() {
        assertNull(SendToClaudeText.consoleText("a\n\nb", 2, 0));
        assertNull(SendToClaudeText.consoleText("", 0, 0));
        assertNull(SendToClaudeText.consoleText("   ", 1, 0));
        assertNull(SendToClaudeText.consoleText(null, 0, 0));
        assertNull(SendToClaudeText.consoleText("abc", 5, 0));
    }

    @Test
    void oneLineGoesToTheTerminalAsItIsAndSeveralAsOnePaste() {
        assertEquals("@A.java#L1 Error: e", SendToClaudeText.forTerminal("@A.java#L1 Error: e"));
        assertEquals("\u001b[200~one\rtwo\u001b[201~", SendToClaudeText.forTerminal("one\r\ntwo"));
        assertEquals("\u001b[200~one\rtwo\u001b[201~", SendToClaudeText.forTerminal("one\ntwo\n"));
    }

    @Test
    void aSelectionIsItsFileAtItsLines() {
        assertEquals("@src/A.java#L12", SendToClaudeText.selection("src/A.java", 12, 12));
        assertEquals("@src/A.java#L3-9", SendToClaudeText.selection("src/A.java", 3, 9));
        assertEquals("@\"my src/A.java\"#L1-2", SendToClaudeText.selection("\"my src/A.java\"", 1, 2));
    }

    @Test
    void severalFilesAndFoldersAreMentionedOnOneLine() {
        assertEquals("@src/A.java @docs @\"my src\"",
                SendToClaudeText.mentions(java.util.List.of("src/A.java", "docs", "\"my src\"")));
        assertEquals("", SendToClaudeText.mentions(java.util.List.of()));
    }

    @Test
    void aProblemToFixSaysSoBeforeTheProblem() {
        assertEquals("Fix this problem: @src/A.java#L12 Error: x cannot be resolved",
                SendToClaudeText.fixProblem(SendToClaudeText.problem("src/A.java", 12, IMarker.SEVERITY_ERROR, "x cannot be resolved")));
    }

    @Test
    void aTestFailureToFixIsTheTestThenTheStartOfItsTrace() {
        StringBuilder trace = new StringBuilder("org.opentest4j.AssertionFailedError: expected: <1> but was: <2>\r\n");
        for (int i = 0; i < 40; i++) trace.append("\tat a.B.c(B.java:").append(i).append(")\r\n");

        String text = SendToClaudeText.testFailure("com.x.FooTest.bar", trace.toString());

        String[] lines = text.split("\n", -1);
        assertEquals("Fix this test failure: com.x.FooTest.bar", lines[0]);
        assertEquals("org.opentest4j.AssertionFailedError: expected: <1> but was: <2>", lines[1]);
        assertEquals(1 + SendToClaudeText.TRACE_LINES, lines.length, "the trace is cut short");
        assertEquals("\tat a.B.c(B.java:" + (SendToClaudeText.TRACE_LINES - 2) + ")", lines[lines.length - 1]);
        assertEquals("Fix this test failure: com.x.FooTest.bar", SendToClaudeText.testFailure("com.x.FooTest.bar", null));
        assertEquals("Fix this test failure: com.x.FooTest.bar", SendToClaudeText.testFailure("com.x.FooTest.bar", " \r\n"));
    }
}
