package com.anthropic.claudecode.eclipse.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import org.junit.jupiter.api.Test;

import com.anthropic.claudecode.eclipse.ui.TerminalLaunchArgs.Options;
import com.google.gson.JsonObject;

/**
 * Tests for what the Claude Terminal adds to the {@code claude} command line for the
 * preferences that reach it, against a stand-in for "does the installed CLI know this flag".
 */
class TerminalLaunchArgsTest {

    private static final String CONFIG = "C:/state/terminal/mcp-10123.json";
    private static final String HIDDEN = "mcp__eclipse__openDiff,mcp__eclipse__acceptDiff,"
            + "mcp__eclipse__rejectDiff,mcp__eclipse__closeAllDiffTabs,"
            + "mcp__eclipse__askUserQuestion";

    /** A CLI that knows every flag asked about. */
    private static final Predicate<String> CURRENT = flag -> true;

    private static final Options NOTHING = new Options(false, false, false, "");
    private static final Options TOOLS = new Options(true, false, false, "");
    private static final Options BYPASS = new Options(false, true, false, "");
    private static final Options REMOTE = new Options(false, false, true, "");
    private static final Options PLAN = new Options(false, false, false, "plan");

    /** What every launch gets, whether or not it names the plug-in's server. */
    private static final List<String> DENIED = List.of("--disallowed-tools", HIDDEN);

    private static Predicate<String> knowing(String... flags) {
        return Set.of(flags)::contains;
    }

    /** What a launch without the plug-in's server adds to the deny list it always has. */
    private static List<String> besidesTheDenyList(List<String> userArgs, Options options) {
        List<String> args = new ArrayList<>(TerminalLaunchArgs.build(userArgs, options, CURRENT, CONFIG));
        int at = args.indexOf("--disallowed-tools");
        assertTrue(at >= 0, "no deny list in " + args);
        assertEquals(HIDDEN, args.get(at + 1));
        args.subList(at, at + 2).clear();
        return args;
    }

    @Test
    void withEveryPreferenceOffOnlyTheDenyListIsAdded() {
        // The user may have registered the plug-in's server with the CLI themselves: what the
        // Terminal must not be shown stays hidden there too.
        assertEquals(DENIED, TerminalLaunchArgs.build(List.of(), NOTHING, CURRENT, CONFIG));
    }

    @Test
    void theDenyListAloneGoesUnderTheNameAnOlderCliKnows() {
        assertEquals(List.of("--disallowedTools", HIDDEN),
                TerminalLaunchArgs.build(List.of(), NOTHING, knowing("--disallowedTools"), CONFIG));
    }

    @Test
    void aCliThatTakesNoDenyListIsGivenNothing() {
        assertEquals(List.of(), TerminalLaunchArgs.build(List.of(), NOTHING, knowing("--mcp-config"), CONFIG));
    }

    @Test
    void theToolServerComesWithTheToolsTheTerminalMustNotBeShown() {
        assertEquals(List.of("--mcp-config", CONFIG, "--disallowed-tools", HIDDEN),
                TerminalLaunchArgs.build(List.of(), TOOLS, CURRENT, CONFIG));
    }

    @Test
    void anOrganizationsRefusalOfTheServerIsReadOffTheScreen() {
        // CLI 2.1.346's own words, cut by the terminal's width in the middle of the setting's name.
        assertTrue(TerminalLaunchArgs.refusesServer("--mcp-config is disabled by your organization's managed\n"
                + "settings (disableSideload\nFlags). Plugins, custom agents, and MCP servers can only be\n"));
        assertFalse(TerminalLaunchArgs.refusesServer("error: unknown option '--mcp-config'\n"));
        assertFalse(TerminalLaunchArgs.refusesServer(""));
        assertFalse(TerminalLaunchArgs.refusesServer(null));
    }

    @Test
    void theIdeLinksOwnDiffToolIsNotAmongTheHiddenOnes() {
        // The CLI opens the diff editor itself through mcp__ide__openDiff; denying that
        // would take the Terminal's diff review away.
        for (String token : TerminalLaunchArgs.build(List.of(), TOOLS, CURRENT, CONFIG)) {
            assertFalse(token.contains("mcp__ide__"), token);
        }
    }

    @Test
    void aUsersOwnToolServersAndDenyListAreAddedToNotReplaced() {
        List<String> theirs = List.of("--mcp-config", "mine.json", "--disallowed-tools", "WebSearch");

        assertEquals(List.of("--mcp-config", CONFIG, "--disallowed-tools", HIDDEN),
                TerminalLaunchArgs.build(theirs, TOOLS, CURRENT, CONFIG));
    }

    @Test
    void aUserWhoAskedForOnlyTheirOwnServersGetsOnlyThose() {
        assertEquals(DENIED,
                TerminalLaunchArgs.build(List.of("--strict-mcp-config"), TOOLS, CURRENT, CONFIG));
    }

    @Test
    void withoutAConfigFileTheToolServerIsLeftOut() {
        assertEquals(DENIED, TerminalLaunchArgs.build(List.of(), TOOLS, CURRENT, null));
    }

    @Test
    void aCliWithoutTheToolServerFlagIsNotGivenIt() {
        assertEquals(DENIED,
                TerminalLaunchArgs.build(List.of(), TOOLS, knowing("--disallowed-tools"), CONFIG));
    }

    @Test
    void anOlderCliIsGivenTheDenyListUnderTheNameItKnows() {
        assertEquals(List.of("--mcp-config", CONFIG, "--disallowedTools", HIDDEN),
                TerminalLaunchArgs.build(List.of(), TOOLS, knowing("--mcp-config", "--disallowedTools"), CONFIG));
    }

    @Test
    void aCliThatCannotHideToolsIsNotGivenTheToolServer() {
        // Without a deny list the model could open and accept its own diffs.
        assertEquals(List.of(),
                TerminalLaunchArgs.build(List.of(), TOOLS, knowing("--mcp-config"), CONFIG));
    }

    @Test
    void bypassIsAllowedNotEntered() {
        assertEquals(List.of("--allow-dangerously-skip-permissions"),
                besidesTheDenyList(List.of(), BYPASS));
    }

    @Test
    void aCliThatDoesNotKnowTheBypassFlagIsNotGivenIt() {
        assertEquals(List.of(), TerminalLaunchArgs.build(List.of(), BYPASS, knowing("--mcp-config"), CONFIG));
    }

    @Test
    void aUsersOwnBypassFlagIsNotRepeated() {
        assertEquals(List.of(),
                besidesTheDenyList(List.of("--allow-dangerously-skip-permissions"), BYPASS));
        assertEquals(List.of(),
                besidesTheDenyList(List.of("--dangerously-skip-permissions"), BYPASS));
    }

    @Test
    void remoteControlIsSwitchedOnAtLaunch() {
        assertEquals(List.of("--remote-control"),
                besidesTheDenyList(List.of(), REMOTE));
    }

    @Test
    void aCliThatDoesNotKnowRemoteControlIsNotGivenIt() {
        assertEquals(List.of(), TerminalLaunchArgs.build(List.of(), REMOTE, knowing("--mcp-config"), CONFIG));
    }

    @Test
    void aUsersOwnRemoteControlFlagIsNotRepeated() {
        assertEquals(List.of(), besidesTheDenyList(List.of("--rc"), REMOTE));
        assertEquals(List.of(),
                besidesTheDenyList(List.of("--remote-control", "desk"), REMOTE));
        assertEquals(List.of(),
                besidesTheDenyList(List.of("--remote-control=desk"), REMOTE));
    }

    @Test
    void remoteControlComesLastSoItsOptionalNameCannotSwallowAnotherArgument() {
        List<String> all = TerminalLaunchArgs.build(List.of(), new Options(true, true, true, ""), CURRENT, CONFIG);

        assertEquals("--remote-control", all.get(all.size() - 1));
        assertEquals("--allow-dangerously-skip-permissions", all.get(0));
        assertEquals(6, all.size());
    }

    @Test
    void theInitialPermissionModeIsTheModeTheSessionStartsIn() {
        assertEquals(List.of("--permission-mode", "plan"),
                besidesTheDenyList(List.of(), PLAN));
    }

    @Test
    void aCliThatDoesNotKnowThePermissionModeFlagIsNotGivenIt() {
        assertEquals(List.of(), TerminalLaunchArgs.build(List.of(), PLAN, knowing("--mcp-config"), CONFIG));
    }

    @Test
    void aUsersOwnStartingModeIsLeftAsTheyGaveIt() {
        assertEquals(List.of(),
                besidesTheDenyList(List.of("--permission-mode", "acceptEdits"), PLAN));
        assertEquals(List.of(),
                besidesTheDenyList(List.of("--permission-mode=acceptEdits"), PLAN));
        // Starts the session in bypass, so it is a starting mode of the user's own too.
        assertEquals(List.of(),
                besidesTheDenyList(List.of("--dangerously-skip-permissions"), PLAN));
    }

    @Test
    void thePermissionModeComesBeforeRemoteControlWhichStaysLast() {
        List<String> all = TerminalLaunchArgs.build(List.of(), new Options(true, true, true, "plan"), CURRENT, CONFIG);

        assertEquals("--remote-control", all.get(all.size() - 1));
        assertEquals("plan", all.get(all.indexOf("--permission-mode") + 1));
        assertEquals(8, all.size());
    }

    @Test
    void everyFlagThatMayBePassedIsOneTheCliIsAskedAbout() {
        for (String token : TerminalLaunchArgs.build(List.of(), new Options(true, true, true, "plan"), CURRENT, CONFIG)) {
            if (token.startsWith("--")) assertTrue(TerminalLaunchArgs.PROBED.contains(token), token);
        }
        assertTrue(TerminalLaunchArgs.PROBED.contains("--disallowedTools"));
    }

    @Test
    void thinkingLeftOnSaysNothingSoTheUsersOwnSettingStands() {
        JsonObject settings = new JsonObject();

        TerminalLaunchArgs.applyThinking(settings, true);

        assertFalse(settings.has("alwaysThinkingEnabled"));
    }

    @Test
    void thinkingSwitchedOffIsWrittenAsOff() {
        JsonObject settings = new JsonObject();

        TerminalLaunchArgs.applyThinking(settings, false);

        assertFalse(settings.get("alwaysThinkingEnabled").getAsBoolean());
    }

    @Test
    void aHookIsWrittenBesideTheOtherSettings() {
        JsonObject settings = new JsonObject();
        TerminalLaunchArgs.applyThinking(settings, false);

        TerminalLaunchArgs.applyHooks(settings, "{\"PreToolUse\":[{\"matcher\":\"x\"}]}");

        assertEquals("{\"alwaysThinkingEnabled\":false,\"hooks\":{\"PreToolUse\":[{\"matcher\":\"x\"}]}}",
                settings.toString());
    }

    @Test
    void withNoHookTheSettingsStayAsTheyWere() {
        JsonObject settings = new JsonObject();

        TerminalLaunchArgs.applyHooks(settings, "");
        TerminalLaunchArgs.applyHooks(settings, null);

        assertEquals("{}", settings.toString());
    }

    @Test
    void theToolServerConfigNamesThePluginsServerOnItsPort() {
        assertEquals("{\"mcpServers\":{\"eclipse\":{\"type\":\"sse\",\"url\":\"http://127.0.0.1:10123/sse\"}}}",
                TerminalLaunchArgs.mcpConfigJson(10123));
    }
}
