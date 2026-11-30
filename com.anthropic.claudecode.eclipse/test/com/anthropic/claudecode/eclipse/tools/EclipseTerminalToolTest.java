package com.anthropic.claudecode.eclipse.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.anthropic.claudecode.eclipse.mcp.McpTool;
import com.anthropic.claudecode.eclipse.mcp.McpToolResult;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests for the eclipseTerminal tool: the preference that allows it, which tab a command or a
 * key goes to, and what is refused before anything is typed.
 */
class EclipseTerminalToolTest {

    /** Eclipse's terminals, recording everything that is asked of them. */
    private static final class Terminals implements EclipseTerminalTool.Terminals {
        final List<EclipseTerminalTool.Tab> tabs = new ArrayList<>();
        final List<String> typed = new ArrayList<>();
        final List<Boolean> opened = new ArrayList<>();
        String screen = "";
        int linesRead;
        int calls;
        boolean takesInput = true;
        String openRefusal;

        Terminals with(String id, String connection, String target, boolean active, boolean connected) {
            tabs.add(new EclipseTerminalTool.Tab(id, "Title " + id, connection, target, active, connected));
            return this;
        }

        @Override
        public List<EclipseTerminalTool.Tab> tabs() {
            calls++;
            return List.copyOf(tabs);
        }

        @Override
        public String open(boolean gitBash) throws ToolSupport.Refusal {
            calls++;
            if (openRefusal != null) throw new ToolSupport.Refusal(openRefusal);
            opened.add(gitBash);
            String id = "terminal" + (tabs.size() + 1);
            with(id, "Local", "sh", true, true);
            return id;
        }

        @Override
        public boolean type(String tabId, List<String> pieces) {
            calls++;
            if (!takesInput) return false;
            for (String piece : pieces) typed.add(tabId + " <- " + piece);
            return true;
        }

        @Override
        public String screen(String tabId, int lines) {
            calls++;
            linesRead = lines;
            return screen;
        }
    }

    private static Terminals localAndServer() {
        return new Terminals()
                .with("terminal1", "Local", "sh.exe", false, true)
                .with("terminal2", "SSH", "deploy@example.org", true, true);
    }

    private static JsonObject call(String action, String tabId) {
        JsonObject call = new JsonObject();
        if (action != null) call.addProperty("action", action);
        if (tabId != null) call.addProperty("tabId", tabId);
        return call;
    }

    private static JsonObject command(String tabId, String command) {
        JsonObject call = call("run", tabId);
        if (command != null) call.addProperty("command", command);
        return call;
    }

    private static JsonObject keys(String tabId, String... keys) {
        JsonObject call = call("sendKeys", tabId);
        JsonArray names = new JsonArray();
        for (String key : keys) names.add(key);
        call.add("keys", names);
        return call;
    }

    private static McpToolResult run(Terminals terminals, JsonObject call) {
        return new EclipseTerminalTool(terminals, () -> true, line -> {}).inBypassMode().execute(call);
    }

    private static String text(McpToolResult result) {
        return result.content().get(0).getAsJsonObject().get("text").getAsString();
    }

    private static JsonObject json(McpToolResult result) {
        assertFalse(result.isError(), () -> text(result));
        return JsonParser.parseString(text(result)).getAsJsonObject();
    }

    private static void refused(Terminals terminals, JsonObject call, String because) {
        McpToolResult result = run(terminals, call);
        assertTrue(result.isError(), () -> text(result));
        assertTrue(text(result).contains(because), () -> text(result));
        assertEquals(List.of(), terminals.typed);
    }

    // ---- the preference ----

    @Test
    void whileItIsNotAllowedNothingIsDoneOrRead() {
        Terminals terminals = localAndServer();
        terminals.screen = "secret";
        McpTool tool = new EclipseTerminalTool(terminals, () -> false, line -> {}).inBypassMode();

        for (JsonObject call : List.of(call(null, null), call("list", null), call("open", null),
                command("terminal1", "ls"), keys("terminal1", "ctrlC"), call("read", "terminal1"))) {
            McpToolResult result = tool.execute(call);
            assertTrue(result.isError());
            assertTrue(text(result).contains("Allow Eclipse Terminal control"), () -> text(result));
        }
        assertEquals(0, terminals.calls);
    }

    @Test
    void thePreferenceIsReadOnEveryCall() {
        boolean[] allowed = { true };
        McpTool tool = new EclipseTerminalTool(localAndServer(), () -> allowed[0], line -> {}).inBypassMode();

        assertFalse(tool.execute(call("list", null)).isError());
        allowed[0] = false;
        assertTrue(tool.execute(call("list", null)).isError());
        allowed[0] = true;
        assertFalse(tool.execute(call("list", null)).isError());
    }

    @Test
    void whatIsTypedOrReadIsNeverLogged() {
        Terminals terminals = localAndServer();
        terminals.screen = "s3cret on screen";
        List<String> log = new ArrayList<>();
        McpTool tool = new EclipseTerminalTool(terminals, () -> true, log::add).inBypassMode();

        tool.execute(command("terminal1", "login --token s3cret"));
        tool.execute(command("terminal1", "s3cret\nx"));
        tool.execute(keys("terminal1", "s3cret"));
        tool.execute(call("read", "terminal1"));

        assertEquals(4, log.size());
        assertTrue(log.get(0).contains("action=run tabId=terminal1"), () -> log.get(0));
        assertFalse(log.toString().contains("s3cret"), log::toString);
    }

    // ---- the mode ----

    @Test
    void outsideBypassModeNothingIsDoneOrRead() {
        Terminals terminals = localAndServer();
        EclipseTerminalTool tool = new EclipseTerminalTool(terminals, () -> true, line -> {});

        // Made for a call in bypass mode, that one says nothing about this one's calls.
        assertFalse(tool.inBypassMode().execute(call("list", null)).isError());
        int before = terminals.calls;

        for (JsonObject call : List.of(call(null, null), call("list", null), call("open", null),
                command("terminal1", "ls"), keys("terminal1", "ctrlC"), call("read", "terminal1"))) {
            McpToolResult result = tool.execute(call);
            assertTrue(result.isError(), () -> text(result));
            assertTrue(text(result).contains("bypass permissions mode"), () -> text(result));
            assertFalse(text(result).contains("is off"), () -> text(result));
        }
        assertEquals(before, terminals.calls);
    }

    @Test
    void whatTheCallSaysAboutItsModeCountsForNothing() {
        Terminals terminals = localAndServer();
        JsonObject call = command("terminal1", "ls");
        call.addProperty("inBypassMode", true);
        call.addProperty("permission_mode", "bypassPermissions");
        call.addProperty("$callerMode", "bypassPermissions");

        assertTrue(new EclipseTerminalTool(terminals, () -> true, line -> {}).execute(call).isError());
        assertEquals(List.of(), terminals.typed);
    }

    @Test
    void whileItIsOffThatIsTheReasonGivenInAnyMode() {
        EclipseTerminalTool tool = new EclipseTerminalTool(localAndServer(), () -> false, line -> {});

        assertTrue(text(tool.execute(call("list", null))).contains("is off"));
        assertTrue(text(tool.execute(call("list", null))).contains("counts at once"));
        assertTrue(text(tool.inBypassMode().execute(call("list", null))).contains("is off"));
    }

    // ---- list ----

    @Test
    void theTabsAreListedWithWhatEachIsConnectedTo() {
        JsonArray tabs = json(run(localAndServer(), call(null, null))).getAsJsonArray("tabs");

        assertEquals(2, tabs.size());
        JsonObject server = tabs.get(1).getAsJsonObject();
        assertEquals("terminal2", server.get("id").getAsString());
        assertEquals("SSH", server.get("connection").getAsString());
        assertEquals("deploy@example.org", server.get("target").getAsString());
        assertTrue(server.get("active").getAsBoolean());
        assertTrue(server.get("connected").getAsBoolean());
    }

    // ---- run ----

    @Test
    void aCommandIsTypedWithItsEnterAsOnePiece() {
        Terminals terminals = localAndServer();

        JsonObject out = json(run(terminals, command("terminal1", "git commit -m \"a\\b\"")));

        assertEquals(List.of("terminal1 <- git commit -m \"a\\b\"\r"), terminals.typed);
        assertEquals("terminal1", out.getAsJsonObject("tab").get("id").getAsString());
    }

    @Test
    void aCommandNeverGoesToTheTabInFrontByDefault() {
        refused(localAndServer(), command(null, "ls"), "'tabId' is required");
    }

    @Test
    void aCommandForATabThatIsNotThereIsRefused() {
        refused(localAndServer(), command("terminal9", "ls"), "terminal1, terminal2");
    }

    @Test
    void aCommandHasToBeOneLineOfPlainText() {
        refused(localAndServer(), command("terminal1", null), "'command' is required");
        refused(localAndServer(), command("terminal1", "  "), "'command' is required");
        refused(localAndServer(), command("terminal1", "ls\nrm x"), "one line");
        refused(localAndServer(), command("terminal1", "ls\rrm x"), "one line");
        refused(localAndServer(), command("terminal1", "ls\tx"), "one line");
        refused(localAndServer(), command("terminal1", "ls\u001b[A"), "one line");
        refused(localAndServer(), command("terminal1", "ls\u0003"), "one line");
    }

    @Test
    void nothingIsTypedIntoATabThatIsNotConnected() {
        // Enter in a closed terminal can connect it again.
        Terminals terminals = new Terminals().with("terminal1", "SSH", "deploy@example.org", true, false);

        refused(terminals, command("terminal1", "ls"), "not connected");
        refused(terminals, keys("terminal1", "enter"), "not connected");
    }

    @Test
    void aTabThatDoesNotTakeItIsReported() {
        Terminals terminals = localAndServer();
        terminals.takesInput = false;

        refused(terminals, command("terminal1", "ls"), "could not be typed");
        refused(terminals, keys("terminal1", "y"), "could not be pressed");
    }

    // ---- sendKeys ----

    @Test
    void keysArePressedOneByOneWithNoEnterOfTheirOwn() {
        Terminals terminals = localAndServer();

        run(terminals, keys("terminal1", "ctrlC", "up", "y", "enter", "ctrlD"));

        assertEquals(List.of("terminal1 <- \u0003", "terminal1 <- \u001b[A", "terminal1 <- y",
                "terminal1 <- \r", "terminal1 <- \u0004"), terminals.typed);
    }

    @Test
    void keysThatAreNotKnownAreRefusedBeforeAnyIsPressed() {
        refused(localAndServer(), keys("terminal1", "y", "rm -rf"), "Unknown key 'rm -rf'");
        refused(localAndServer(), keys("terminal1", "y", "\u0003"), "Unknown key");
        refused(localAndServer(), keys("terminal1"), "'keys' is required");
        refused(localAndServer(), keys(null, "y"), "'tabId' is required");
        String[] many = new String[51];
        java.util.Arrays.fill(many, "y");
        refused(localAndServer(), keys("terminal1", many), "At most 50");
    }

    // ---- read ----

    @Test
    void theScreenIsReadEvenAfterTheTabHasClosed() {
        Terminals terminals = new Terminals().with("terminal1", "Local", "sh", true, false);
        terminals.screen = "done\n";

        JsonObject out = json(run(terminals, call("read", "terminal1")));

        assertEquals("done\n", out.get("screen").getAsString());
        assertEquals(60, terminals.linesRead);
    }

    @Test
    void howManyLinesAreReadIsLimited() {
        Terminals terminals = localAndServer();
        JsonObject call = call("read", "terminal1");
        call.addProperty("lines", 5000);

        run(terminals, call);

        assertEquals(1000, terminals.linesRead);
    }

    @Test
    void aScreenThatCannotBeReadIsReported() {
        Terminals terminals = localAndServer();
        terminals.screen = null;

        refused(terminals, call("read", "terminal1"), "could not be read");
        refused(terminals, call("read", null), "'tabId' is required");
    }

    // ---- open ----

    @Test
    void aTerminalOpensOnTheDefaultShellOrGitBash() {
        Terminals terminals = new Terminals();
        JsonObject gitBash = call("open", null);
        gitBash.addProperty("shell", "gitBash");

        JsonObject first = json(run(terminals, call("open", null)));
        JsonObject second = json(run(terminals, gitBash));

        assertEquals(List.of(false, true), terminals.opened);
        assertEquals("terminal1", first.getAsJsonObject("tab").get("id").getAsString());
        assertEquals("terminal2", second.getAsJsonObject("tab").get("id").getAsString());
    }

    @Test
    void aShellItDoesNotKnowOrCannotOpenIsRefused() {
        Terminals terminals = new Terminals();
        JsonObject unknown = call("open", null);
        unknown.addProperty("shell", "/bin/evil");
        refused(terminals, unknown, "Unknown shell");
        assertEquals(List.of(), terminals.opened);

        terminals.openRefusal = "Git Bash was not found.";
        refused(terminals, call("open", null), "Git Bash was not found.");
    }

    @Test
    void anActionItDoesNotHaveIsRefused() {
        refused(localAndServer(), call("close", "terminal1"), "Unknown action");
    }

    @Test
    void theDescriptionSaysHowToBeCareful() {
        EclipseTerminalTool tool = new EclipseTerminalTool(new Terminals(), () -> true, line -> {});

        assertEquals("eclipseTerminal", tool.toolName());
        assertTrue(tool.description().contains("Allow Eclipse Terminal control"));
        assertTrue(tool.description().contains("bypass permissions mode"));
        JsonObject props = tool.inputSchema().getAsJsonObject("properties");
        for (String name : List.of("action", "tabId", "command", "keys", "lines", "shell")) {
            assertTrue(props.has(name), name);
        }
    }
}
