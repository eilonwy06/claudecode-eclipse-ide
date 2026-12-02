//! Saves a file's unsaved changes in Eclipse just before Claude Code reads, edits or writes it,
//! so Claude works on what the user sees rather than an older copy on disk.
//!
//! Each conversation started here is given an HTTP `PreToolUse` hook for those three tools,
//! which reports to the workspace server's hook route ([`crate::bypass_guard::ROUTE`]). The
//! server hands the file to Java, which saves it when the preference allows it, and then lets
//! the call go on. Whatever happens, the answer says nothing about the call: Claude Code goes
//! on to its own permission checks exactly as it would have without the hook.
//!
//! The hook is best effort. Claude Code runs no hook under `disableAllHooks` and carries on
//! when one fails or runs out of time, and the user can type into the editor after the save.

use serde_json::{json, Value};

/// The tools the hook is for, as Claude Code's `matcher` takes them.
pub const MATCHER: &str = "Read|Edit|Write";

/// The name the server asks Java for a save by. It starts with `$`, which no tool's name can,
/// so an MCP client cannot reach it through `tools/call` ([`is_reserved`]).
pub const SAVE_REQUEST: &str = "$saveBeforeTool";

/// How long Claude Code waits for the hook. Longer than the eclipseTerminal hook's: a save the
/// UI thread has started is waited for, and an editor's save can take a while.
const TIMEOUT_SECS: u64 = 30;

/// What the CLI's program has to contain before it is given the hook: a field only an HTTP hook
/// has. A CLI that does not know HTTP hooks refuses the whole settings they come in.
const NEEDED: &str = "allowedEnvVars";

/// The hook's entry in `PreToolUse`, when there is a server to report to and the CLI `knows`
/// HTTP hooks.
fn hook(mcp_port: u16, knows: impl Fn(&str) -> bool) -> Option<Value> {
    if mcp_port == 0 || !knows(NEEDED) {
        return None;
    }
    Some(json!({
        "matcher": MATCHER,
        "hooks": [{
            "type": "http",
            "url": format!("http://127.0.0.1:{mcp_port}{}", crate::bypass_guard::ROUTE),
            // Read from the environment by the CLI: the settings can be on a command line.
            "headers": { "Authorization": "Bearer $CLAUDE_IDE_AUTH_TOKEN" },
            "allowedEnvVars": ["CLAUDE_IDE_AUTH_TOKEN"],
            "timeout": TIMEOUT_SECS,
        }],
    }))
}

/// The `hooks` setting a conversation is started with: this hook, and the eclipseTerminal hook
/// when the conversation can enter bypass permissions mode. None for neither.
fn launch_hooks(can_enter_bypass: bool, mcp_port: u16, knows: impl Fn(&str) -> bool) -> Option<Value> {
    let mut entries: Vec<Value> = Vec::new();
    if let Some(terminal) = crate::bypass_guard::hooks(can_enter_bypass, mcp_port, &knows) {
        if let Some(list) = terminal["PreToolUse"].as_array() {
            entries.extend(list.iter().cloned());
        }
    }
    entries.extend(hook(mcp_port, &knows));
    (!entries.is_empty()).then(|| json!({ "PreToolUse": entries }))
}

/// [`launch_hooks`] for the CLI that `claude_cmd` runs.
pub fn launch_hooks_for(can_enter_bypass: bool, claude_cmd: &str, mcp_port: u16) -> Option<Value> {
    launch_hooks(can_enter_bypass, mcp_port, |text| crate::launch::cli_supports_flag(claude_cmd, text))
}

/// What Java is asked to save for a hook report: `{"file_path", "cwd"}`, for a `PreToolUse` of
/// Read, Edit or Write that names a file. None for any other report.
pub fn save_request(hook: &Value) -> Option<Value> {
    if hook["hook_event_name"] != "PreToolUse" {
        return None;
    }
    if !matches!(hook["tool_name"].as_str(), Some("Read" | "Edit" | "Write")) {
        return None;
    }
    let file = hook["tool_input"]["file_path"].as_str().filter(|path| !path.is_empty())?;
    Some(json!({ "file_path": file, "cwd": hook["cwd"].as_str().unwrap_or_default() }))
}

/// Whether `tool_name` is one of the server's own requests to Java rather than a tool.
pub fn is_reserved(tool_name: &str) -> bool {
    tool_name.starts_with('$')
}

// ---------------------------------------------------------------------------
// Tests
// ---------------------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;

    fn report(tool: &str, input: Value) -> Value {
        json!({
            "hook_event_name": "PreToolUse", "tool_name": tool, "tool_use_id": "toolu_1",
            "permission_mode": "default", "cwd": "C:/work", "tool_input": input,
        })
    }

    #[test]
    fn the_hook_reports_reads_and_writes_here_with_the_token_left_in_the_environment() {
        assert_eq!(
            hook(49152, |_| true),
            Some(json!({
                "matcher": "Read|Edit|Write",
                "hooks": [{
                    "type": "http",
                    "url": "http://127.0.0.1:49152/pretooluse",
                    "headers": { "Authorization": "Bearer $CLAUDE_IDE_AUTH_TOKEN" },
                    "allowedEnvVars": ["CLAUDE_IDE_AUTH_TOKEN"],
                    "timeout": 30,
                }],
            }))
        );
    }

    #[test]
    fn there_is_no_hook_without_a_server_or_a_cli_that_knows_http_hooks() {
        assert_eq!(hook(0, |_| true), None, "no server");
        assert_eq!(hook(49152, |text| text != "allowedEnvVars"), None, "no HTTP hooks");
        assert!(hook(49152, |text| text != "claudecode/toolUseId").is_some(), "the call's id is not needed");
    }

    #[test]
    fn every_conversation_gets_the_hook_and_one_that_can_enter_bypass_mode_gets_both() {
        let terminal = crate::bypass_guard::hooks(true, 49152, |_| true).unwrap()["PreToolUse"][0].clone();
        let save = hook(49152, |_| true).unwrap();

        assert_eq!(launch_hooks(true, 49152, |_| true), Some(json!({ "PreToolUse": [terminal, save] })));
        assert_eq!(launch_hooks(false, 49152, |_| true), Some(json!({ "PreToolUse": [save] })));
        assert_eq!(launch_hooks(true, 0, |_| true), None, "no server, no hook at all");
        assert_eq!(launch_hooks(false, 49152, |_| false), None, "a CLI without HTTP hooks gets neither");
    }

    #[test]
    fn the_terminal_hook_keeps_its_own_conditions() {
        let only_save = launch_hooks(true, 49152, |text| text != "claudecode/toolUseId").unwrap();
        assert_eq!(only_save["PreToolUse"].as_array().unwrap().len(), 1);
        assert_eq!(only_save["PreToolUse"][0]["matcher"], MATCHER);
    }

    #[test]
    fn a_read_edit_or_write_asks_for_its_file_with_the_folder_it_is_relative_to() {
        for tool in ["Read", "Edit", "Write"] {
            assert_eq!(
                save_request(&report(tool, json!({ "file_path": "src/A.java", "content": "x" }))),
                Some(json!({ "file_path": "src/A.java", "cwd": "C:/work" })),
                "{tool}"
            );
        }
        let mut no_cwd = report("Read", json!({ "file_path": "C:/work/A.java" }));
        no_cwd.as_object_mut().unwrap().remove("cwd");
        assert_eq!(save_request(&no_cwd), Some(json!({ "file_path": "C:/work/A.java", "cwd": "" })));
    }

    #[test]
    fn any_other_report_asks_for_nothing() {
        for tool in ["Bash", "MultiEdit", "NotebookEdit", "mcp__eclipse__eclipseTerminal", "read", ""] {
            assert_eq!(save_request(&report(tool, json!({ "file_path": "A.java" }))), None, "{tool}");
        }
        for input in [json!({}), json!({ "file_path": "" }), json!({ "file_path": 7 }), Value::Null] {
            assert_eq!(save_request(&report("Edit", input.clone())), None, "{input}");
        }
        let mut post = report("Edit", json!({ "file_path": "A.java" }));
        post["hook_event_name"] = json!("PostToolUse");
        assert_eq!(save_request(&post), None);
        assert_eq!(save_request(&Value::Null), None);
    }

    #[test]
    fn the_servers_own_requests_are_not_tools() {
        assert!(is_reserved(SAVE_REQUEST));
        assert!(is_reserved("$listTools"));
        for tool in ["openFile", "saveDocument", "", "a$b"] {
            assert!(!is_reserved(tool), "{tool}");
        }
    }
}
