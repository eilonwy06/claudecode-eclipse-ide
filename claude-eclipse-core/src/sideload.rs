//! Organizations that refuse `--mcp-config`.
//!
//! The managed setting `disableSideloadFlags` makes the CLI refuse to start when its command
//! line names MCP servers, plugins or agents of its own, and every session of ours names the
//! plug-in's server. There is no asking ahead: the setting can come from a file, the registry
//! or Anthropic's servers. So a refused session is started again without our server, with what
//! had been written to it, and the sessions after it leave the server out from the start. The
//! server is never registered some other way instead: whether it may be is the
//! organization's call, not ours.

use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;

/// What the conversation is told, once per tab.
pub const NOTICE: &str =
    "Eclipse tools are off: your organization's managed settings (disableSideloadFlags) do not allow them.";

/// Whether the CLI has refused our server since Eclipse started.
static REFUSED: AtomicBool = AtomicBool::new(false);

pub fn refused() -> bool {
    REFUSED.load(Ordering::SeqCst)
}

pub fn note_refused() {
    REFUSED.store(true, Ordering::SeqCst);
}

/// Whether a launch names the plug-in's server: one is running, the preference is on and no
/// organization has refused it.
pub fn names_server(mcp_port: u16, wanted: bool, refused: bool) -> bool {
    mcp_port > 0 && wanted && !refused
}

/// Whether a conversation started now is owed [`NOTICE`]: the tools are missing against the
/// user's wish. Switched off in the preferences, there is nothing to tell.
pub fn owes_notice(mcp_port: u16, wanted: bool, refused: bool) -> bool {
    mcp_port > 0 && wanted && refused
}

/// Whether `stderr`, all a process wrote before it ended, is that refusal. Told by the
/// setting's name, which stays when the sentence around it is reworded.
pub fn is_refusal(stderr: &str) -> bool {
    stderr.contains("disableSideloadFlags")
}

/// The launch arguments that name the plug-in's server (`config` is `--mcp-config`'s value),
/// or with `None` only what still applies without it.
pub fn server_args(config: Option<String>) -> Vec<String> {
    let mut args = Vec::new();
    if let Some(config) = config {
        args.push("--mcp-config".to_string());
        args.push(config);
    }
    // Blocking diff tools stay disallowed (the approval card + DiffPreview handle edits), and
    // so does the legacy question shim: questions flow through the built-in AskUserQuestion
    // via the control channel. The real diff tools are the qualified MCP names; a bare
    // "openDiff" is not a known tool and the CLI warns on it ("matches no known tool").
    // Passed without our server too: the user may have registered it themselves, and the CLI
    // does not warn on a server it does not have.
    args.push("--disallowed-tools".to_string());
    args.push("mcp__ide__openDiff".to_string());
    args.push("mcp__eclipse__openDiff".to_string());
    args.push("mcp__eclipse__askUserQuestion".to_string());
    args
}

/// The lines written to a process that has not said anything yet. A process that ends
/// without a word read none of them, so they can go to the one replacing it.
#[derive(Default)]
pub struct Unheard(Mutex<Option<Vec<String>>>);

impl Unheard {
    /// Starts keeping lines: what is written before this is the launch's own and is
    /// written again by the next launch.
    pub fn start(&self) {
        *self.0.lock().unwrap() = Some(Vec::new());
    }

    pub fn note(&self, line: &str) {
        if let Some(lines) = self.0.lock().unwrap().as_mut() {
            lines.push(line.to_string());
        }
    }

    /// The process has answered: from here on what it was sent is its own business.
    pub fn heard(&self) {
        *self.0.lock().unwrap() = None;
    }

    pub fn take(&self) -> Vec<String> {
        self.0.lock().unwrap().take().unwrap_or_default()
    }
}

// ---------------------------------------------------------------------------
// Tests
// ---------------------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;

    /// CLI 2.1.346's own words, as it wrote them to stderr under the setting.
    const REFUSAL: &str = "--mcp-config is disabled by your organization's managed settings \
        (disableSideloadFlags). Plugins, custom agents, and MCP servers can only be loaded from sources \
        your administrator has approved. Ask your administrator to remove disableSideloadFlags from \
        managed settings, or use an approved marketplace / settings file instead.\n";

    #[test]
    fn the_refusal_is_told_by_the_settings_name() {
        assert!(is_refusal(REFUSAL));
        assert!(is_refusal("Blocked by policy: disableSideloadFlags"));
        assert!(!is_refusal(""));
        assert!(!is_refusal("error: unknown option '--mcp-config'"));
        assert!(!is_refusal("MCP config file not found: C:\\ws\\x.json"));
    }

    #[test]
    fn with_the_server_the_arguments_are_what_they_always_were() {
        assert_eq!(server_args(Some("cfg.json".into())),
                   ["--mcp-config", "cfg.json", "--disallowed-tools", "mcp__ide__openDiff",
                    "mcp__eclipse__openDiff", "mcp__eclipse__askUserQuestion"]);
    }

    #[test]
    fn without_the_server_nothing_the_setting_refuses_is_passed() {
        let args = server_args(None);
        for flag in ["--mcp-config", "--plugin-dir", "--plugin-url", "--agents"] {
            assert!(!args.iter().any(|a| a == flag), "{flag} in {args:?}");
        }
        // What the model is not to have stays denied: the IDE link is there without our server,
        // and the user may have registered the server themselves.
        assert_eq!(args, ["--disallowed-tools", "mcp__ide__openDiff", "mcp__eclipse__openDiff",
                          "mcp__eclipse__askUserQuestion"]);
    }

    #[test]
    fn the_server_is_named_unless_switched_off_or_refused() {
        assert!(names_server(10000, true, false));
        assert!(!names_server(10000, false, false), "switched off in the preferences");
        assert!(!names_server(10000, true, true), "refused by the organization");
        assert!(!names_server(0, true, false), "no server running");
    }

    #[test]
    fn only_an_organizations_refusal_is_told_to_the_conversation() {
        assert!(owes_notice(10000, true, true));
        assert!(!owes_notice(10000, true, false), "the tools are there");
        assert!(!owes_notice(10000, false, false), "the user's own choice");
        assert!(!owes_notice(10000, false, true), "off anyway, whatever the organization says");
        assert!(!owes_notice(0, true, true), "no server running");
    }

    #[test]
    fn lines_written_before_the_first_answer_are_kept_in_order() {
        let u = Unheard::default();
        u.note("launch's own");
        u.start();
        u.note("one");
        u.note("two");
        assert_eq!(u.take(), ["one", "two"]);
        assert!(u.take().is_empty(), "given away once");
    }

    #[test]
    fn nothing_is_kept_once_the_process_has_answered() {
        let u = Unheard::default();
        u.start();
        u.note("one");
        u.heard();
        u.note("two");
        assert!(u.take().is_empty());
    }
}
