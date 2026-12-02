package com.anthropic.claudecode.eclipse.ui.handlers;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.expressions.PropertyTester;
import org.eclipse.jdt.junit.model.ITestCaseElement;
import org.eclipse.jdt.junit.model.ITestElement;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.ui.handlers.HandlerUtil;

import com.anthropic.claudecode.eclipse.Activator;

/**
 * "Fix with Claude Code" on a failed test in the JUnit view: the test and the start of its trace,
 * put into the Claude Code view's composer, not sent. Shown for a test that failed or ended in an
 * error ({@link Failed}). Only loaded where JUnit is installed.
 */
public class FixTestFailureHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        try {
            if (!(HandlerUtil.getCurrentSelection(event) instanceof IStructuredSelection selected)) return null;
            if (!(selected.getFirstElement() instanceof ITestCaseElement test) || !Failed.failed(test)) return null;
            ITestElement.FailureTrace failure = test.getFailureTrace();
            String text = SendToClaudeText.testFailure(test.getTestClassName() + "." + test.getTestMethodName(),
                    failure != null ? failure.getTrace() : null);
            SendToClaude.deliver(event, text, SendToClaude.Target.CODE);
        } catch (RuntimeException e) {
            Activator.logError("Failed to send a test failure to Claude Code", e);
        }
        return null;
    }

    /** {@code com.anthropic.claudecode.eclipse.failedTest}: whether a test in the JUnit view failed
     *  or ended in an error, for when the command is shown. */
    public static class Failed extends PropertyTester {
        @Override
        public boolean test(Object receiver, String property, Object[] args, Object expectedValue) {
            return receiver instanceof ITestCaseElement test && failed(test);
        }

        static boolean failed(ITestCaseElement test) {
            ITestElement.Result result = test.getTestResult(false);
            return result == ITestElement.Result.FAILURE || result == ITestElement.Result.ERROR;
        }
    }
}
