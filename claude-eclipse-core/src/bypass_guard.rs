//! Keeps the eclipseTerminal tool to conversations that are in bypass permissions mode.
//!
//! A tool call reaches the server without saying which conversation made it or what mode
//! that conversation is in. Claude Code's `PreToolUse` hook knows both the mode at that
//! moment and the call's id, and the same id arrives with the call itself, in `_meta`
//! (verified on CLI 2.1.332, over SSE, across mode switches in one conversation). So every
//! conversation started here that can enter that mode is given an HTTP hook for that one
//! tool, which reports to this server just before each call. Whether the tool is allowed
//! plays no part in that: the user can allow it while a conversation runs, and nothing
//! shows them when its process started. Java asks the preferences on every call.
//!
//! A call reported in bypass mode is confirmed by its id. Any other is denied there and
//! then, before a permission card is shown for it.
//!
//! The hook on its own lets calls through: Claude Code runs no hook under `disableAllHooks`,
//! and carries on when one fails. What decides is therefore the server. A call counts as
//! made in bypass mode only when its own id was confirmed, which covers a conversation with
//! no hook (started elsewhere, or by a CLI that does not know it) without knowing about it.
//!
//! The outcome reaches Java as which method is called (see `mcp::java_method`), never as an
//! argument: arguments are Claude's to write.

use std::collections::HashMap;
use std::sync::{Mutex, MutexGuard};
use std::time::{Duration, Instant};

use serde_json::{json, Value};

/// The tool this is for, as the server names it.
pub const TOOL: &str = "eclipseTerminal";

/// The same tool as Claude Code names it, in either view.
const HOOKED_TOOL: &str = "mcp__eclipse__eclipseTerminal";

/// Where the hook reports.
pub const ROUTE: &str = "/pretooluse";

const BYPASS: &str = "bypassPermissions";

/// What the CLI's program has to contain before it is given the hook: a field only an HTTP
/// hook has, and the call's id. A CLI that does not know HTTP hooks refuses the whole
/// settings they come in (verified), and would lose everything else passed there.
const NEEDED: [&str; 2] = ["allowedEnvVars", "claudecode/toolUseId"];

/// How long a confirmed call has to arrive.
const KEPT_FOR: Duration = Duration::from_secs(60);

/// The most confirmed calls kept at once.
const MOST_KEPT: usize = 256;

const DENIED: &str = "eclipseTerminal works only in a conversation that is in bypass permissions \
    mode, and this one is not. It also has to be allowed in Preferences > Claude Code \
    (\"Allow Eclipse Terminal control\").";

/// The calls confirmed as made in bypass mode, until each one arrives.
#[derive(Default)]
pub struct ConfirmedCalls(Mutex<HashMap<String, Instant>>);

impl ConfirmedCalls {
    /// Takes in what the hook reports before a call. The answer is what to send back to the
    /// hook: nothing to let Claude Code go on as it would, or its decision to deny.
    pub fn before_tool(&self, hook: &Value, now: Instant) -> Option<Value> {
        if hook["hook_event_name"] != "PreToolUse" || hook["tool_name"] != HOOKED_TOOL {
            return None;
        }
        let id = hook["tool_use_id"].as_str().unwrap_or_default();
        let in_bypass = hook["permission_mode"] == BYPASS;
        if crate::is_debug() {
            // Not what the call would do: that can hold anything.
            crate::elog!("[bypass guard] {} reported in mode {}", id, hook["permission_mode"]);
        }

        let mut calls = self.calls();
        calls.retain(|_, confirmed| now.saturating_duration_since(*confirmed) <= KEPT_FOR);
        if !in_bypass {
            calls.remove(id);
            return Some(json!({ "hookSpecificOutput": {
                "hookEventName": "PreToolUse",
                "permissionDecision": "deny",
                "permissionDecisionReason": DENIED,
            } }));
        }
        if !id.is_empty() && calls.len() < MOST_KEPT {
            calls.insert(id.to_string(), now);
        }
        None
    }

    /// Whether this call of `tool` was confirmed. Asking uses the confirmation up.
    pub fn take(&self, tool: &str, meta: &Value, now: Instant) -> bool {
        if tool != TOOL {
            return false;
        }
        let Some(id) = meta["claudecode/toolUseId"].as_str() else { return false };
        self.calls()
            .remove(id)
            .is_some_and(|confirmed| now.saturating_duration_since(confirmed) <= KEPT_FOR)
    }

    fn calls(&self) -> MutexGuard<'_, HashMap<String, Instant>> {
        self.0.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
    }
}

/// The `hooks` setting a conversation is started with, when it can enter bypass mode and
/// the CLI `knows` what the hook takes. None leaves its settings as they were.
pub(crate) fn hooks(can_enter_bypass: bool, mcp_port: u16, knows: impl Fn(&str) -> bool) -> Option<Value> {
    if !can_enter_bypass || mcp_port == 0 || !NEEDED.into_iter().all(knows) {
        return None;
    }
    Some(json!({ "PreToolUse": [{
        "matcher": HOOKED_TOOL,
        "hooks": [{
            "type": "http",
            "url": format!("http://127.0.0.1:{mcp_port}{ROUTE}"),
            // Read from the environment by the CLI: the settings can be on a command line.
            "headers": { "Authorization": "Bearer $CLAUDE_IDE_AUTH_TOKEN" },
            "allowedEnvVars": ["CLAUDE_IDE_AUTH_TOKEN"],
            "timeout": 5,
        }],
    }] }))
}

/// [`hooks`] for the CLI that `claude_cmd` runs. Launches take it with the save hook, through
/// [`crate::save_hook::launch_hooks_for`]; this one is kept for its tests.
#[cfg(test)]
pub fn hooks_for(can_enter_bypass: bool, claude_cmd: &str, mcp_port: u16) -> Option<Value> {
    hooks(can_enter_bypass, mcp_port, |text| {
        crate::launch::cli_supports_flag(claude_cmd, text)
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn report(tool: &str, id: &str, mode: &str) -> Value {
        json!({
            "hook_event_name": "PreToolUse", "tool_name": tool, "tool_use_id": id,
            "permission_mode": mode, "tool_input": { "command": "ls" },
        })
    }

    fn meta(id: &str) -> Value {
        json!({ "claudecode/toolUseId": id, "progressToken": 2 })
    }

    #[test]
    fn a_call_made_in_bypass_mode_is_confirmed_once() {
        let calls = ConfirmedCalls::default();
        let now = Instant::now();

        assert_eq!(calls.before_tool(&report(HOOKED_TOOL, "toolu_1", BYPASS), now), None);

        assert!(calls.take(TOOL, &meta("toolu_1"), now));
        assert!(!calls.take(TOOL, &meta("toolu_1"), now), "a confirmation is for one call");
    }

    #[test]
    fn a_call_in_any_other_mode_is_denied_and_not_confirmed() {
        let calls = ConfirmedCalls::default();
        let now = Instant::now();

        for mode in ["default", "plan", "acceptEdits", "auto", "dontAsk", "BypassPermissions", ""] {
            let answer = calls
                .before_tool(&report(HOOKED_TOOL, "toolu_1", mode), now)
                .unwrap_or_else(|| panic!("'{mode}' is denied"));
            let decision = &answer["hookSpecificOutput"];
            assert_eq!(decision["hookEventName"], "PreToolUse");
            assert_eq!(decision["permissionDecision"], "deny");
            assert!(decision["permissionDecisionReason"].as_str().unwrap().contains("bypass"));
            assert!(!calls.take(TOOL, &meta("toolu_1"), now), "{mode}");
        }
        let mut no_mode = report(HOOKED_TOOL, "toolu_1", "");
        no_mode.as_object_mut().unwrap().remove("permission_mode");
        assert!(calls.before_tool(&no_mode, now).is_some(), "a report without a mode is denied");
    }

    #[test]
    fn a_later_report_in_another_mode_withdraws_the_confirmation() {
        let calls = ConfirmedCalls::default();
        let now = Instant::now();
        calls.before_tool(&report(HOOKED_TOOL, "toolu_1", BYPASS), now);
        assert_eq!(calls.calls().len(), 1);

        calls.before_tool(&report(HOOKED_TOOL, "toolu_1", "default"), now);

        assert!(!calls.take(TOOL, &meta("toolu_1"), now));
    }

    #[test]
    fn a_call_nothing_reported_is_not_confirmed() {
        let calls = ConfirmedCalls::default();
        let now = Instant::now();
        calls.before_tool(&report(HOOKED_TOOL, "toolu_1", BYPASS), now);

        assert!(!calls.take(TOOL, &meta("toolu_2"), now), "another call's id");
        assert!(!calls.take(TOOL, &Value::Null, now), "no _meta");
        assert!(!calls.take(TOOL, &json!({}), now), "no id");
        assert!(!calls.take(TOOL, &json!({ "claudecode/toolUseId": 7 }), now), "not a text id");
        assert!(calls.take(TOOL, &meta("toolu_1"), now), "none of those used it up");
    }

    #[test]
    fn only_this_tools_calls_are_confirmed_or_denied() {
        let calls = ConfirmedCalls::default();
        let now = Instant::now();

        for tool in ["Bash", "eclipseTerminal", "mcp__other__eclipseTerminal", "mcp__eclipse__runAs"] {
            assert_eq!(calls.before_tool(&report(tool, "toolu_1", BYPASS), now), None);
            assert_eq!(calls.before_tool(&report(tool, "toolu_1", "default"), now), None, "{tool}");
        }
        let mut after = report(HOOKED_TOOL, "toolu_1", BYPASS);
        after["hook_event_name"] = json!("PostToolUse");
        assert_eq!(calls.before_tool(&after, now), None);
        assert_eq!(calls.before_tool(&report(HOOKED_TOOL, "", BYPASS), now), None);
        assert!(calls.calls().is_empty(), "another tool, another event, no id");

        calls.before_tool(&report(HOOKED_TOOL, "toolu_1", BYPASS), now);
        assert_eq!(calls.calls().len(), 1, "this one counts");
    }

    #[test]
    fn another_tools_call_does_not_use_a_confirmation_up() {
        let calls = ConfirmedCalls::default();
        let now = Instant::now();
        calls.before_tool(&report(HOOKED_TOOL, "toolu_1", BYPASS), now);

        assert!(!calls.take("runAs", &meta("toolu_1"), now));
        assert!(calls.take(TOOL, &meta("toolu_1"), now));
    }

    #[test]
    fn a_confirmation_runs_out() {
        let calls = ConfirmedCalls::default();
        let now = Instant::now();
        calls.before_tool(&report(HOOKED_TOOL, "in time", BYPASS), now);
        calls.before_tool(&report(HOOKED_TOOL, "late", BYPASS), now);

        assert!(calls.take(TOOL, &meta("in time"), now + KEPT_FOR));
        assert!(!calls.take(TOOL, &meta("late"), now + KEPT_FOR + Duration::from_millis(1)));
    }

    #[test]
    fn only_so_many_are_kept_and_the_ones_that_ran_out_make_room() {
        let calls = ConfirmedCalls::default();
        let now = Instant::now();
        for i in 0..MOST_KEPT + 10 {
            calls.before_tool(&report(HOOKED_TOOL, &format!("toolu_{i}"), BYPASS), now);
        }
        assert_eq!(calls.calls().len(), MOST_KEPT);

        let later = now + KEPT_FOR + Duration::from_secs(1);
        calls.before_tool(&report(HOOKED_TOOL, "new", BYPASS), later);

        assert_eq!(calls.calls().len(), 1);
        assert!(calls.take(TOOL, &meta("new"), later));
    }

    #[test]
    fn the_hook_reports_this_one_tool_here_with_the_token_left_in_the_environment() {
        let hooks = hooks(true, 49152, |_| true).expect("usable and known");

        assert_eq!(
            hooks,
            json!({ "PreToolUse": [{
                "matcher": "mcp__eclipse__eclipseTerminal",
                "hooks": [{
                    "type": "http",
                    "url": "http://127.0.0.1:49152/pretooluse",
                    "headers": { "Authorization": "Bearer $CLAUDE_IDE_AUTH_TOKEN" },
                    "allowedEnvVars": ["CLAUDE_IDE_AUTH_TOKEN"],
                    "timeout": 5,
                }],
            }] })
        );
    }

    #[test]
    fn a_conversation_that_can_enter_bypass_mode_has_the_hook_from_its_start() {
        // Whatever the tool's own box says then: ticked later, it has to count at once.
        let dir = tempfile::tempdir().unwrap();
        let program = dir.path().join(if cfg!(windows) { "claude-hook-probe.exe" } else { "claude-hook-probe" });
        std::fs::write(&program, "x allowedEnvVars:y \"claudecode/toolUseId\" z").unwrap();
        let program = program.to_string_lossy();

        assert!(hooks_for(true, &program, 49152).is_some());
        assert_eq!(hooks_for(false, &program, 49152), None, "it could never be used there");
    }

    #[test]
    fn a_denial_also_says_where_the_tool_is_allowed() {
        let answer = ConfirmedCalls::default()
            .before_tool(&report(HOOKED_TOOL, "toolu_1", "default"), Instant::now())
            .unwrap();
        let reason = answer["hookSpecificOutput"]["permissionDecisionReason"].as_str().unwrap();
        assert!(reason.contains("Allow Eclipse Terminal control"), "{reason}");
    }

    #[test]
    fn there_is_no_hook_unless_it_can_be_used_and_the_cli_knows_all_it_takes() {
        assert!(hooks(true, 49152, |_| true).is_some());
        assert_eq!(hooks(false, 49152, |_| true), None, "never in bypass mode");
        assert_eq!(hooks(true, 0, |_| true), None, "no server");
        for missing in NEEDED {
            assert_eq!(hooks(true, 49152, |text| text != missing), None, "no {missing}");
        }
    }
}
