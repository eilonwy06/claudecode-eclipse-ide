package com.anthropic.claudecode.eclipse.ui.handlers;

import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.IPath;
import org.eclipse.ui.IMarkerResolution;
import org.eclipse.ui.IMarkerResolutionGenerator2;
import org.eclipse.ui.PlatformUI;

import com.anthropic.claudecode.eclipse.ui.ClaudeGuiView;

/**
 * "Fix with Claude Code" as a quick fix for errors and warnings, in the Problems view and, for a
 * problem with a marker, in an editor's Ctrl+1 (JDT's included). It puts the problem into the
 * Claude Code view's composer, not sent. Never offered to Claude itself: the quickFix tool leaves
 * it out ({@link #isOurs}).
 */
public class FixWithClaudeResolutions implements IMarkerResolutionGenerator2 {

    static final String LABEL = "Fix with Claude Code";

    /** Whether the Claude Code view is in use; the preferences' answer outside the tests. */
    private final java.util.function.BooleanSupplier codeViewEnabled;

    public FixWithClaudeResolutions() {
        this(SendToClaude::codeViewEnabled);
    }

    FixWithClaudeResolutions(java.util.function.BooleanSupplier codeViewEnabled) {
        this.codeViewEnabled = codeViewEnabled;
    }

    @Override
    public boolean hasResolutions(IMarker marker) {
        int severity = marker.getAttribute(IMarker.SEVERITY, IMarker.SEVERITY_INFO);
        return severity >= IMarker.SEVERITY_WARNING && codeViewEnabled.getAsBoolean();
    }

    @Override
    public IMarkerResolution[] getResolutions(IMarker marker) {
        return hasResolutions(marker) ? new IMarkerResolution[] { new Resolution() } : new IMarkerResolution[0];
    }

    /** Whether {@code resolution} is this one, which the quickFix tool must not offer Claude. */
    public static boolean isOurs(IMarkerResolution resolution) {
        return resolution instanceof Resolution;
    }

    /** The composer's text for {@code marker}: "Fix this problem: @path#L12 Error: …". */
    static String textFor(IMarker marker) {
        IResource resource = marker.getResource();
        IPath location = resource != null ? resource.getLocation() : null;
        String mention = location != null
                ? SendToClaudeText.mentionPath(location.toOSString(), ClaudeGuiView.frontFolder()) : null;
        return SendToClaudeText.fixProblem(SendToClaudeText.problem(mention,
                marker.getAttribute(IMarker.LINE_NUMBER, -1),
                marker.getAttribute(IMarker.SEVERITY, IMarker.SEVERITY_INFO),
                marker.getAttribute(IMarker.MESSAGE, "")));
    }

    private static final class Resolution implements IMarkerResolution {
        @Override
        public String getLabel() {
            return LABEL;
        }

        @Override
        public void run(IMarker marker) {
            if (!marker.exists()) return;
            SendToClaude.toCodeView(PlatformUI.getWorkbench().getActiveWorkbenchWindow(), textFor(marker));
        }
    }
}
