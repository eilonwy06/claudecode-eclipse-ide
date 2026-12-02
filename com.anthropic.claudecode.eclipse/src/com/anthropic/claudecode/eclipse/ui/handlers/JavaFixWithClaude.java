package com.anthropic.claudecode.eclipse.ui.handlers;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.compiler.IProblem;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.ui.text.java.IInvocationContext;
import org.eclipse.jdt.ui.text.java.IJavaCompletionProposal;
import org.eclipse.jdt.ui.text.java.IProblemLocation;
import org.eclipse.jdt.ui.text.java.IQuickFixProcessor;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.contentassist.IContextInformation;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.Point;
import org.eclipse.ui.PlatformUI;

import com.anthropic.claudecode.eclipse.ui.ClaudeGuiView;

/**
 * "Fix with Claude Code" in a Java editor's Ctrl+1, for the problems JDT finds while you type,
 * which have no marker yet. A problem that has one gets the fix from
 * {@link FixWithClaudeResolutions} instead (JDT's own Ctrl+1 offers marker fixes), so it is
 * skipped here and never shows twice. Only loaded where JDT is installed.
 */
public class JavaFixWithClaude implements IQuickFixProcessor {

    @Override
    public boolean hasCorrections(ICompilationUnit unit, int problemId) {
        return SendToClaude.codeViewEnabled();
    }

    @Override
    public IJavaCompletionProposal[] getCorrections(IInvocationContext context, IProblemLocation[] locations)
            throws CoreException {
        if (!SendToClaude.codeViewEnabled() || locations == null || locations.length == 0) return null;
        ICompilationUnit unit = context.getCompilationUnit();
        IResource resource = unit != null ? unit.getResource() : null;
        IPath location = resource != null ? resource.getLocation() : null;
        String mention = location != null
                ? SendToClaudeText.mentionPath(location.toOSString(), ClaudeGuiView.frontFolder()) : null;
        CompilationUnit ast = context.getASTRoot();
        List<String> lines = new ArrayList<>();
        for (IProblemLocation problem : locations) {
            if (hasMarker(resource, problem)) continue;
            IProblem found = problemAt(ast, problem);
            if (found == null || !(found.isError() || found.isWarning())) continue;
            lines.add(SendToClaudeText.fixProblem(SendToClaudeText.problem(mention, found.getSourceLineNumber(),
                    found.isError() ? IMarker.SEVERITY_ERROR : IMarker.SEVERITY_WARNING, found.getMessage())));
        }
        if (lines.isEmpty()) return null;
        return new IJavaCompletionProposal[] { new Proposal(String.join("\n", lines)) };
    }

    /** Whether the problem at {@code problem} has a marker, and so the marker's own fix. */
    private static boolean hasMarker(IResource resource, IProblemLocation problem) {
        if (resource == null || !resource.exists()) return false;
        try {
            int start = problem.getOffset(), end = start + problem.getLength();
            for (IMarker marker : resource.findMarkers(IMarker.PROBLEM, true, IResource.DEPTH_ZERO)) {
                if (marker.getAttribute(IMarker.CHAR_START, -1) == start && marker.getAttribute(IMarker.CHAR_END, -1) == end) {
                    return true;
                }
            }
        } catch (CoreException e) {
            return false;
        }
        return false;
    }

    private static IProblem problemAt(CompilationUnit ast, IProblemLocation problem) {
        if (ast == null) return null;
        for (IProblem candidate : ast.getProblems()) {
            if (candidate.getSourceStart() == problem.getOffset() && candidate.getID() == problem.getProblemId()) {
                return candidate;
            }
        }
        return null;
    }

    private static final class Proposal implements IJavaCompletionProposal {
        private final String text;

        Proposal(String text) {
            this.text = text;
        }

        @Override
        public void apply(IDocument document) {
            SendToClaude.toCodeView(PlatformUI.getWorkbench().getActiveWorkbenchWindow(), text);
        }

        @Override
        public int getRelevance() {
            return -10;   // under JDT's own fixes
        }

        @Override
        public String getDisplayString() {
            return FixWithClaudeResolutions.LABEL;
        }

        @Override
        public Point getSelection(IDocument document) {
            return null;
        }

        @Override
        public String getAdditionalProposalInfo() {
            return null;
        }

        @Override
        public Image getImage() {
            return null;
        }

        @Override
        public IContextInformation getContextInformation() {
            return null;
        }
    }
}
