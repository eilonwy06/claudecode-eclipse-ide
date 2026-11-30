package com.anthropic.claudecode.eclipse.mcp;

/**
 * A tool that works only for a conversation in bypass permissions mode. As registered it
 * refuses every call; a call the native core has confirmed as made in that mode goes to
 * {@link #inBypassMode()} instead (see {@code bypass_guard.rs}).
 */
public interface BypassModeTool extends McpTool {

    /** This tool for a confirmed call. */
    McpTool inBypassMode();
}
