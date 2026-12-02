package com.anthropic.claudecode.eclipse.ui.handlers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.Map;

import org.eclipse.core.resources.IMarker;
import org.eclipse.ui.IMarkerResolution;
import org.junit.jupiter.api.Test;

/**
 * Tests for "Fix with Claude Code" as a quick fix: which problems have it, what it puts into the
 * composer, and that the quickFix tool can tell it apart, so it is never offered to Claude.
 * Markers are {@link Proxy} fakes.
 */
class FixWithClaudeResolutionsTest {

    private static IMarker marker(int severity, int line, String message) {
        Map<String, Object> attributes = Map.of(IMarker.SEVERITY, severity, IMarker.LINE_NUMBER, line, IMarker.MESSAGE, message);
        return (IMarker) Proxy.newProxyInstance(IMarker.class.getClassLoader(), new Class<?>[] { IMarker.class },
                (self, method, args) -> {
                    switch (method.getName()) {
                        case "getAttribute":
                            return args.length == 2 ? attributes.getOrDefault((String) args[0], args[1]) : attributes.get(args[0]);
                        case "exists": return true;
                        case "equals": return self == args[0];
                        case "hashCode": return System.identityHashCode(self);
                        default: return null;
                    }
                });
    }

    @Test
    void errorsAndWarningsHaveTheFixAndInformationDoesNot() {
        FixWithClaudeResolutions generator = new FixWithClaudeResolutions(() -> true);

        assertTrue(generator.hasResolutions(marker(IMarker.SEVERITY_ERROR, 3, "e")));
        assertTrue(generator.hasResolutions(marker(IMarker.SEVERITY_WARNING, 3, "w")));
        assertFalse(generator.hasResolutions(marker(IMarker.SEVERITY_INFO, 3, "i")));
        assertEquals(0, generator.getResolutions(marker(IMarker.SEVERITY_INFO, 3, "i")).length);
        assertFalse(new FixWithClaudeResolutions(() -> false).hasResolutions(marker(IMarker.SEVERITY_ERROR, 3, "e")),
                "not while the terminal is used exclusively");
    }

    @Test
    void theFixIsLabelledAndTheQuickFixToolKnowsItForOurs() {
        IMarkerResolution[] fixes = new FixWithClaudeResolutions(() -> true).getResolutions(marker(IMarker.SEVERITY_ERROR, 3, "e"));

        assertEquals(1, fixes.length);
        assertEquals("Fix with Claude Code", fixes[0].getLabel());
        assertTrue(FixWithClaudeResolutions.isOurs(fixes[0]));
        IMarkerResolution other = new IMarkerResolution() {
            @Override public String getLabel() { return "Fix with Claude Code"; }
            @Override public void run(IMarker marker) {}
        };
        assertFalse(FixWithClaudeResolutions.isOurs(other), "by what it is, not by its label");
    }

    @Test
    void theComposerGetsTheProblemAfterSayingToFixIt() {
        assertEquals("Fix this problem: Warning: Unused import",
                FixWithClaudeResolutions.textFor(marker(IMarker.SEVERITY_WARNING, 1, "Unused import")));
    }
}
