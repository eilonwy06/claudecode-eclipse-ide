use std::sync::Arc;

use jni::objects::{JObject, JValue};
use serde_json::{Value, json};
use tokio::sync::mpsc::UnboundedSender;

use crate::server::{AppState, SseEvent};

// ---------------------------------------------------------------------------
// Entry point called from the POST /messages Axum handler
// ---------------------------------------------------------------------------

pub async fn handle_message(
    state: Arc<AppState>,
    session_id: String,
    sender: UnboundedSender<SseEvent>,
    body: String,
) {
    let msg: Value = match serde_json::from_str(&body) {
        Ok(v) => v,
        Err(e) => {
            if crate::is_debug() {
                crate::elog!("MCP: failed to parse JSON: {} — body: {}", e, body);
            }
            return;
        }
    };

    if msg.get("jsonrpc").and_then(Value::as_str) != Some("2.0") {
        return;
    }

    if msg.get("method").is_some() {
        handle_request(state, &session_id, sender, msg).await;
    }
    // Responses (result/error) from Claude are informational only; we ignore them.
}

// ---------------------------------------------------------------------------
// Request dispatch
// ---------------------------------------------------------------------------

async fn handle_request(
    state: Arc<AppState>,
    session_id: &str,
    sender: UnboundedSender<SseEvent>,
    msg: Value,
) {
    let method = msg["method"].as_str().unwrap_or("");
    let id = msg.get("id").cloned();

    match method {
        "initialize" => handle_initialize(Arc::clone(&state), session_id, sender, id, &msg["params"]["clientInfo"]),
        "initialized" => {} // notification, no response
        "tools/list" => handle_tools_list(state, sender, id).await,
        "tools/call" => handle_tools_call(state, sender, id, &msg).await,
        "shutdown" => {
            if let Some(id) = id {
                send_result(&sender, &id, json!({}));
            }
            // Closing the sender ends the SSE stream for this client.
        }
        _ => {
            if let Some(id) = id {
                send_error(&sender, &id, -32601, &format!("Method not found: {}", method));
            }
        }
    }
}

// ---------------------------------------------------------------------------
// initialize
// ---------------------------------------------------------------------------

/// Claude Code 2.1.181 and later count selection lines from 0 (they add 1 before
/// showing them); 2.1.179 and earlier show them as given. Only a client that says it
/// is one of the newer ones is sent lines from 0: anything unknown or unreadable keeps
/// the numbering every client got before this check existed.
fn counts_lines_from_zero(client_info: &Value) -> bool {
    if client_info["name"].as_str() != Some("claude-code") {
        return false;
    }
    let Some(version) = client_info["version"].as_str() else { return false };
    // "2.1.290-dev.1" reads as 2.1.290: each part's leading digits.
    let mut parts = version.split('.').map(|part| {
        let digits: String = part.chars().take_while(char::is_ascii_digit).collect();
        digits.parse::<u64>().ok()
    });
    match (parts.next().flatten(), parts.next().flatten(), parts.next().flatten()) {
        (Some(major), Some(minor), Some(patch)) => (major, minor, patch) >= (2, 1, 181),
        _ => false,
    }
}

fn handle_initialize(
    state: Arc<AppState>,
    session_id: &str,
    sender: UnboundedSender<SseEvent>,
    id: Option<Value>,
    client_info: &Value,
) {
    let id = match id {
        Some(id) => id,
        None => return,
    };

    // Before the reply, so a selection broadcast right after it is already in the
    // numbering this client reads.
    let from_zero = counts_lines_from_zero(client_info);
    if from_zero {
        state.sessions_counting_from_zero.lock().unwrap().insert(session_id.to_string());
    }
    if crate::is_debug() {
        crate::elog!(
            "MCP: initialize from {} {}: selection lines sent {}",
            client_info["name"].as_str().unwrap_or("?"),
            client_info["version"].as_str().unwrap_or("?"),
            if from_zero { "counted from 0" } else { "as given" }
        );
    }

    let result = json!({
        "protocolVersion": "2024-11-05",
        "capabilities": { "tools": { "listChanged": false } },
        "serverInfo": { "name": "claude-code-eclipse", "version": "1.0.0" }
    });
    send_result(&sender, &id, result);

    // Replay the last known editor selection so Claude knows the active file the
    // moment it connects — without the user having to move the cursor first. The
    // cached messages are already in the CLI's "selection_changed" shape, one per
    // line numbering.
    let cached = if from_zero { &state.last_selection_from_zero } else { &state.last_selection };
    if let Some(sel) = cached.lock().unwrap().clone() {
        let _ = sender.send(SseEvent {
            event_type: "message".to_string(),
            data: sel,
        });
    }

    // A new MCP client just connected — close any Eclipse diff tabs that were
    // left open from a previous session (same as what happens when the user
    // types a new command and Claude calls closeAllDiffTabs at the turn start).
    let guard = state.tool_callback.lock().unwrap();
    if let Some(cb) = guard.as_ref() {
        let java_vm  = Arc::clone(&cb.java_vm);
        let callback = Arc::clone(&cb.callback);
        std::thread::spawn(move || {
            call_java_tool(&java_vm, &callback, "closeAllDiffTabs", "{}");
        });
    }
}

// ---------------------------------------------------------------------------
// tools/list — asked of the Java McpToolRegistry at request time
// ---------------------------------------------------------------------------

/// Sentinel tool name that makes the existing `executeEclipseTool` callback return the
/// registry's own tool definitions. Deliberately NOT a new JNI method: adding one to
/// `NativeCore.ToolCallback` would change the interface the DLL looks up by signature, so
/// a DLL and a plugin jar of different vintages would stop talking to each other. Reusing
/// the one call that already exists keeps both directions compatible — an older plugin
/// simply answers "Unknown tool" and we fall back below.
///
/// The leading `$` cannot collide with a registered tool: names come from
/// `McpTool.toolName()`, which are all plain identifiers.
const LIST_TOOLS_SENTINEL: &str = "$listTools";

async fn handle_tools_list(
    state: Arc<AppState>,
    sender: UnboundedSender<SseEvent>,
    id: Option<Value>,
) {
    let id = match id {
        Some(id) => id,
        None => return,
    };

    if let Some(tools) = tools_from_java(state).await {
        send_result(&sender, &id, json!({ "tools": tools }));
        return;
    }

    // Fallback only. Reached when no callback is registered yet (a client connecting
    // before Eclipse finishes wiring the bridge) or when the plugin predates the
    // sentinel. It is allowed to be incomplete — Java is the source of truth, and
    // anything missing here is still callable, just not advertised.
    send_result(&sender, &id, json!({ "tools": fallback_tools() }));
}

/// Asks Java for the live tool definitions. `None` on any failure, so the caller can fall
/// back rather than serve an empty list and leave the client with no tools at all.
async fn tools_from_java(state: Arc<AppState>) -> Option<Value> {
    let (java_vm, callback) = {
        let guard = state.tool_callback.lock().unwrap();
        let cb = guard.as_ref()?;
        (Arc::clone(&cb.java_vm), Arc::clone(&cb.callback))
    };

    // Same blocking-thread treatment as tools/call: JNI must not stall the executor.
    let raw = tokio::task::spawn_blocking(move || {
        call_java_tool(&java_vm, &callback, LIST_TOOLS_SENTINEL, "{}")
    })
    .await
    .ok()?;

    // Java answers in the standard McpToolResult envelope, so the array arrives as text
    // inside content[0]. An older plugin returns isError with "Unknown tool: $listTools",
    // which fails one of the steps below and lands us on the fallback.
    let envelope: Value = serde_json::from_str(&raw).ok()?;
    if envelope.get("isError").and_then(Value::as_bool).unwrap_or(false) {
        return None;
    }
    let text = envelope.get("content")?.get(0)?.get("text")?.as_str()?;
    let tools: Value = serde_json::from_str(text).ok()?;
    match tools.as_array() {
        Some(a) if !a.is_empty() => Some(tools),
        _ => None,
    }
}

fn fallback_tools() -> Value {
    json!([
        {
            "name": "openFile",
            "description": "Open a file in the Eclipse editor at an optional line and column, with optional text selection.",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "file_path": { "type": "string", "description": "Absolute path to the file to open" },
                    "line":      { "type": "integer", "description": "Line number to navigate to (1-based)" },
                    "column":    { "type": "integer", "description": "Column number (1-based)" },
                    "select_text": { "type": "string", "description": "Text to select after opening" }
                },
                "required": ["file_path"]
            }
        },
        {
            "name": "openDiff",
            "description": "Open a diff/compare view in Eclipse showing changes to a file.",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "old_file_path":    { "type": "string", "description": "Absolute path of the original file" },
                    "new_file_contents":{ "type": "string", "description": "New file contents to diff against" },
                    "new_file_path":    { "type": "string", "description": "Path for the new file side" },
                    "tab_name":         { "type": "string", "description": "Label for the diff tab" }
                },
                "required": ["old_file_path", "new_file_contents"]
            }
        },
        {
            "name": "getCurrentSelection",
            "description": "Get the current text selection in the active Eclipse editor.",
            "inputSchema": { "type": "object", "properties": {} }
        },
        {
            "name": "getLatestSelection",
            "description": "Get the most recent text selection tracked by the selection tracker.",
            "inputSchema": { "type": "object", "properties": {} }
        },
        {
            "name": "getOpenEditors",
            "description": "List all currently open editor tabs in Eclipse.",
            "inputSchema": { "type": "object", "properties": {} }
        },
        {
            "name": "getWorkspaceFolders",
            "description": "Get the list of workspace folders and open project paths.",
            "inputSchema": { "type": "object", "properties": {} }
        },
        {
            "name": "checkDocumentDirty",
            "description": "Check whether a file has unsaved changes in the Eclipse editor.",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "file_path": { "type": "string", "description": "Absolute path to check" }
                },
                "required": ["file_path"]
            }
        },
        {
            "name": "saveDocument",
            "description": "Save a file that is currently open in the Eclipse editor.",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "file_path": { "type": "string", "description": "Absolute path of the file to save" }
                },
                "required": ["file_path"]
            }
        },
        {
            "name": "getDiagnostics",
            "description": "Get Eclipse workspace diagnostics (errors, warnings, info markers).",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "file_path": { "type": "string", "description": "Optional file path to filter diagnostics" }
                }
            }
        },
        {
            "name": "closeAllDiffTabs",
            "description": "Close all open diff/compare editor tabs in Eclipse.",
            "inputSchema": { "type": "object", "properties": {} }
        },
        {
            "name": "acceptDiff",
            "description": "Accept the proposed changes from a diff view, writing them to disk and closing the diff tab.",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "file_path": { "type": "string", "description": "Absolute path of the file whose diff to accept" }
                },
                "required": ["file_path"]
            }
        },
        {
            "name": "rejectDiff",
            "description": "Reject the proposed changes from a diff view, closing the diff tab without writing.",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "file_path": { "type": "string", "description": "Absolute path of the file whose diff to reject" }
                },
                "required": ["file_path"]
            }
        },
        {
            "name": "build",
            "description": "Clean and/or rebuild Eclipse projects and report the resulting compile errors. Scope: the named projects, or the whole workspace when none are given. Modes: clean-rebuild (default), clean, rebuild (full build), incremental. Returns per-project error/warning counts plus the problem markers themselves.",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "projects": {
                        "type": "array",
                        "description": "Project names to build. Omit or leave empty to build the whole workspace.",
                        "items": { "type": "string" }
                    },
                    "mode": {
                        "type": "string",
                        "description": "clean-rebuild (default) | clean | rebuild | incremental",
                        "enum": ["clean-rebuild", "clean", "rebuild", "incremental"]
                    }
                }
            }
        },
        {
            "name": "runAs",
            "description": "Run a project the way right-click > Run As does — including 'Eclipse Application', 'Java Application', 'JUnit Plug-in Test', or any other launcher installed in this IDE, plus any saved launch configuration by name. Call without 'option' to list what is available for the project. Note that an Eclipse Application launch starts a second, long-running IDE.",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "project": { "type": "string", "description": "Project name, e.g. com.anthropic.claudecode.eclipse" },
                    "option":  { "type": "string", "description": "Run As option label or id, e.g. 'Eclipse Application'. Omit to list the options instead of launching." },
                    "config":  { "type": "string", "description": "Name of an existing launch configuration to run instead of a Run As option. Takes precedence over 'option'." },
                    "mode": {
                        "type": "string",
                        "description": "run (default) or debug",
                        "enum": ["run", "debug"]
                    },
                    "force": { "type": "boolean", "description": "Run the option even when it does not apply to this project type (default false)." },
                    "waitSeconds": { "type": "integer", "description": "Seconds to wait for the launched process to exit before returning (default 0). Leave at 0 for an Eclipse Application, which is not meant to terminate." }
                },
                "required": ["project"]
            }
        },
        {
            "name": "askUserQuestion",
            "description": "Ask the user one or more multiple-choice questions and wait for their selection. Use this instead of the built-in AskUserQuestion. Returns the user's chosen answers as text.",
            "inputSchema": {
                "type": "object",
                "properties": {
                    "questions": {
                        "type": "array",
                        "description": "The questions to ask",
                        "items": {
                            "type": "object",
                            "properties": {
                                "question":    { "type": "string", "description": "The full question text" },
                                "header":      { "type": "string", "description": "Short tab label (max ~12 chars)" },
                                "multiSelect": { "type": "boolean", "description": "Allow multiple selections" },
                                "options": {
                                    "type": "array",
                                    "items": {
                                        "type": "object",
                                        "properties": {
                                            "label":       { "type": "string" },
                                            "description": { "type": "string" }
                                        },
                                        "required": ["label"]
                                    }
                                }
                            },
                            "required": ["question", "header", "options"]
                        }
                    }
                },
                "required": ["questions"]
            }
        }
    ])
}

// ---------------------------------------------------------------------------
// tools/call — dispatched to Java via JNI callback
// ---------------------------------------------------------------------------

async fn handle_tools_call(
    state: Arc<AppState>,
    sender: UnboundedSender<SseEvent>,
    id: Option<Value>,
    msg: &Value,
) {
    let id = match id {
        Some(id) => id,
        None => return,
    };

    let params = msg.get("params").cloned().unwrap_or_else(|| json!({}));
    let tool_name = params["name"].as_str().unwrap_or("").to_string();
    let tool_args = params
        .get("arguments")
        .cloned()
        .unwrap_or_else(|| json!({}));
    let args_json = tool_args.to_string();
    // The server's own requests to Java ($listTools, the save hook's) are not tools.
    if crate::save_hook::is_reserved(&tool_name) {
        send_error(&sender, &id, -32602, &format!("Unknown tool: {tool_name}"));
        return;
    }
    let in_bypass = state
        .confirmed_calls
        .take(&tool_name, &params["_meta"], std::time::Instant::now());

    // Snapshot callback ref under lock (don't hold lock across await).
    // Arc::clone increments refcounts only — no JVM interaction needed.
    let (java_vm, callback) = {
        let guard = state.tool_callback.lock().unwrap();
        match guard.as_ref() {
            Some(cb) => (Arc::clone(&cb.java_vm), Arc::clone(&cb.callback)),
            None => {
                send_error(&sender, &id, -32603, "No tool callback registered");
                return;
            }
        }
    };

    // Execute on a blocking thread so JNI doesn't stall the async executor.
    let result_json = tokio::task::spawn_blocking(move || {
        call_java(&java_vm, &callback, java_method(in_bypass), &tool_name, &args_json)
    })
    .await
    .unwrap_or_else(|e| tool_error(&format!("spawn_blocking panic: {}", e)));

    // Parse the JSON returned by Java and wrap it in a JSON-RPC result envelope.
    let result_value: Value = serde_json::from_str(&result_json).unwrap_or_else(|_| {
        json!({
            "content": [{ "type": "text", "text": result_json }],
            "isError": false
        })
    });
    send_result(&sender, &id, result_value);
}

/// The callback's method for a tool call, which is how Java learns that the call was
/// confirmed as made in bypass permissions mode (see `crate::bypass_guard`). Not through
/// the arguments: Claude writes those, and a library older than this passes them on as they
/// are. Such a library never calls the second method, so there the tool stays refused.
fn java_method(in_bypass: bool) -> &'static str {
    if in_bypass {
        "executeEclipseToolInBypassMode"
    } else {
        "executeEclipseTool"
    }
}

/// Attaches the current thread to the JVM, calls `callback.executeEclipseTool(name, argsJson)`,
/// and returns the JSON string result.
pub fn call_java_tool(
    java_vm: &jni::JavaVM,
    callback: &jni::objects::GlobalRef,
    tool_name: &str,
    args_json: &str,
) -> String {
    call_java(java_vm, callback, java_method(false), tool_name, args_json)
}

/// [`call_java_tool`] through the callback's `method`, one of [`java_method`]'s.
fn call_java(
    java_vm: &jni::JavaVM,
    callback: &jni::objects::GlobalRef,
    method: &str,
    tool_name: &str,
    args_json: &str,
) -> String {
    let mut env = match java_vm.attach_current_thread() {
        Ok(env) => env,
        Err(e) => return tool_error(&format!("JVM attach failed: {}", e)),
    };

    let tool_name_jstr = match env.new_string(tool_name) {
        Ok(s) => s,
        Err(e) => return jni_error_result(&format!("new_string(tool_name): {}", e)),
    };
    let args_jstr = match env.new_string(args_json) {
        Ok(s) => s,
        Err(e) => return jni_error_result(&format!("new_string(args_json): {}", e)),
    };

    let tn_obj = JObject::from(tool_name_jstr);
    let aj_obj = JObject::from(args_jstr);

    let call_result = env.call_method(
        callback,
        method,
        "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
        &[JValue::Object(&tn_obj), JValue::Object(&aj_obj)],
    );

    match call_result {
        Err(e) => {
            let _ = env.exception_clear();
            jni_error_result(&format!("call_method: {}", e))
        }
        Ok(result_jvalue) => {
            let result_jobj = match result_jvalue.l() {
                Err(e) => return jni_error_result(&format!("result.l(): {}", e)),
                Ok(obj) => obj,
            };
            let jstr = jni::objects::JString::from(result_jobj);
            let s: Result<String, _> = env.get_string(&jstr).map(|s| s.into());
            match s {
                Err(e) => jni_error_result(&format!("get_string: {}", e)),
                Ok(s) => s,
            }
        }
    }
}

fn jni_error_result(msg: &str) -> String {
    tool_error(&format!("JNI error: {}", msg))
}

/// A failed tool result carrying `text`, as a JSON string. Built by serde_json, so
/// any text (a Windows path, a newline, quotes) comes through as valid JSON: a
/// malformed one would be read back as a *successful* plain-text result.
fn tool_error(text: &str) -> String {
    json!({ "content": [{ "type": "text", "text": text }], "isError": true }).to_string()
}

// ---------------------------------------------------------------------------
// SSE response helpers
// ---------------------------------------------------------------------------

fn send_result(sender: &UnboundedSender<SseEvent>, id: &Value, result: Value) {
    let json = json!({
        "jsonrpc": "2.0",
        "id": id,
        "result": result
    })
    .to_string();
    let _ = sender.send(SseEvent {
        event_type: "message".to_string(),
        data: json,
    });
}

fn send_error(sender: &UnboundedSender<SseEvent>, id: &Value, code: i32, message: &str) {
    let json = json!({
        "jsonrpc": "2.0",
        "id": id,
        "error": { "code": code, "message": message }
    })
    .to_string();
    let _ = sender.send(SseEvent {
        event_type: "message".to_string(),
        data: json,
    });
}

// ---------------------------------------------------------------------------
// Tests
// ---------------------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::{HashMap, HashSet};
    use std::sync::Mutex;

    /// Server state as it is before Eclipse registers its tool callback, so nothing
    /// here reaches Java.
    fn state(last_selection: Option<&str>) -> Arc<AppState> {
        state_with(last_selection, None)
    }

    /// `last_selection` as sent to a CLI that shows lines as given, `from_zero` as sent
    /// to one that counts them from 0.
    fn state_with(last_selection: Option<&str>, from_zero: Option<&str>) -> Arc<AppState> {
        Arc::new(AppState {
            clients: Mutex::new(HashMap::new()),
            auth_token: "token".to_string(),
            tool_callback: Mutex::new(None),
            status_callback: Mutex::new(None),
            preferred_port: None,
            last_selection: Mutex::new(last_selection.map(str::to_string)),
            last_selection_from_zero: Mutex::new(from_zero.map(str::to_string)),
            sessions_counting_from_zero: Mutex::new(HashSet::new()),
            confirmed_calls: Default::default(),
        })
    }

    /// The session every message in these tests arrives on.
    const SESSION: &str = "s1";

    /// Everything the server sent back over SSE for one incoming message.
    async fn replies(state: Arc<AppState>, body: &str) -> Vec<SseEvent> {
        let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel();
        handle_message(state, SESSION.to_string(), tx, body.to_string()).await;
        let mut out = Vec::new();
        while let Ok(event) = rx.try_recv() {
            out.push(event);
        }
        out
    }

    fn json_of(event: &SseEvent) -> Value {
        assert_eq!(event.event_type, "message");
        serde_json::from_str(&event.data).expect("SSE data is JSON")
    }

    #[tokio::test]
    async fn initialize_reports_the_protocol_version_and_server_name() {
        let out = replies(state(None), r#"{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}"#).await;
        assert_eq!(out.len(), 1);
        let reply = json_of(&out[0]);
        assert_eq!(reply["jsonrpc"], "2.0");
        assert_eq!(reply["id"], 1);
        assert_eq!(reply["result"]["protocolVersion"], "2024-11-05");
        assert_eq!(reply["result"]["serverInfo"]["name"], "claude-code-eclipse");
        assert_eq!(reply["result"]["capabilities"]["tools"]["listChanged"], false);
    }

    #[tokio::test]
    async fn initialize_replays_the_last_selection_verbatim() {
        let cached = r#"{"jsonrpc":"2.0","method":"selection_changed","params":{"filePath":"C:/a.rs"}}"#;
        let out = replies(state(Some(cached)), r#"{"jsonrpc":"2.0","id":1,"method":"initialize"}"#).await;
        assert_eq!(out.len(), 2, "the reply, then the cached selection");
        assert_eq!(out[1].event_type, "message");
        assert_eq!(out[1].data, cached);
    }

    #[tokio::test]
    async fn the_servers_own_requests_to_java_cannot_be_called_as_tools() {
        for name in [crate::save_hook::SAVE_REQUEST, "$listTools"] {
            let call = json!({"jsonrpc":"2.0","id":7,"method":"tools/call","params":{"name": name, "arguments":{}}});
            let out = replies(state(None), &call.to_string()).await;
            assert_eq!(out.len(), 1, "{name}");
            let reply = json_of(&out[0]);
            assert_eq!(reply["id"], 7);
            assert!(reply["result"].is_null(), "{name}: {reply}");
            assert!(reply["error"]["message"].as_str().unwrap().contains("Unknown tool"), "{name}: {reply}");
        }
    }

    /// An initialize request from a client announcing `client_info`.
    fn initialize_from(client_info: Value) -> String {
        json!({"jsonrpc":"2.0","id":1,"method":"initialize","params":{"clientInfo": client_info}}).to_string()
    }

    #[test]
    fn claude_code_from_2_1_181_on_counts_selection_lines_from_zero() {
        for version in ["2.1.181", "2.1.287", "2.1.300", "2.2.0", "3.0.0", "2.1.290-dev.1"] {
            let info = json!({"name": "claude-code", "title": "Claude Code", "version": version});
            assert!(counts_lines_from_zero(&info), "{version}");
        }
    }

    #[test]
    fn older_unknown_or_unreadable_clients_keep_lines_as_given() {
        for version in ["2.1.179", "2.1.173", "2.1.0", "2.0.999", "1.99.999", "2.1", "", "abc", "2.x.181"] {
            let info = json!({"name": "claude-code", "version": version});
            assert!(!counts_lines_from_zero(&info), "{version:?}");
        }
        assert!(!counts_lines_from_zero(&json!({"name": "claude-code"})), "no version");
        assert!(!counts_lines_from_zero(&json!({"name": "other-client", "version": "2.1.287"})), "another client");
        assert!(!counts_lines_from_zero(&json!({"version": "2.1.287"})), "no name");
        assert!(!counts_lines_from_zero(&Value::Null), "no clientInfo at all");
    }

    #[tokio::test]
    async fn initialize_from_a_cli_counting_from_zero_replays_that_version_and_remembers_the_session() {
        let as_given = r#"{"jsonrpc":"2.0","method":"selection_changed","params":{"line":22}}"#;
        let from_zero = r#"{"jsonrpc":"2.0","method":"selection_changed","params":{"line":21}}"#;
        let state = state_with(Some(as_given), Some(from_zero));
        let out = replies(Arc::clone(&state), &initialize_from(json!({"name": "claude-code", "version": "2.1.287"}))).await;
        assert_eq!(out.len(), 2, "the reply, then the cached selection");
        assert_eq!(out[1].data, from_zero);
        assert!(state.sessions_counting_from_zero.lock().unwrap().contains(SESSION));
    }

    #[tokio::test]
    async fn initialize_from_an_older_cli_replays_lines_as_given_and_remembers_nothing() {
        let as_given = r#"{"jsonrpc":"2.0","method":"selection_changed","params":{"line":22}}"#;
        let from_zero = r#"{"jsonrpc":"2.0","method":"selection_changed","params":{"line":21}}"#;
        let state = state_with(Some(as_given), Some(from_zero));
        let out = replies(Arc::clone(&state), &initialize_from(json!({"name": "claude-code", "version": "2.1.179"}))).await;
        assert_eq!(out[1].data, as_given);
        assert!(state.sessions_counting_from_zero.lock().unwrap().is_empty());
    }

    #[tokio::test]
    async fn notifications_get_no_reply() {
        assert!(replies(state(None), r#"{"jsonrpc":"2.0","method":"initialized"}"#).await.is_empty());
        assert!(replies(state(None), r#"{"jsonrpc":"2.0","method":"no/such/method"}"#).await.is_empty());
    }

    #[tokio::test]
    async fn an_unknown_method_is_answered_with_method_not_found() {
        let out = replies(state(None), r#"{"jsonrpc":"2.0","id":"abc","method":"nope"}"#).await;
        let reply = json_of(&out[0]);
        assert_eq!(reply["id"], "abc", "a string id is echoed as a string");
        assert_eq!(reply["error"]["code"], -32601);
        assert_eq!(reply["error"]["message"], "Method not found: nope");
    }

    #[tokio::test]
    async fn shutdown_is_acknowledged_with_an_empty_result() {
        let out = replies(state(None), r#"{"jsonrpc":"2.0","id":7,"method":"shutdown"}"#).await;
        let reply = json_of(&out[0]);
        assert_eq!(reply["id"], 7);
        assert_eq!(reply["result"], json!({}));
    }

    #[tokio::test]
    async fn anything_but_a_json_rpc_2_request_is_ignored() {
        for body in [
            "not json",
            r#"{"jsonrpc":"1.0","id":1,"method":"initialize"}"#,
            r#"{"id":1,"method":"initialize"}"#,
            r#"{"jsonrpc":"2.0","id":1,"result":{}}"#,
        ] {
            assert!(replies(state(None), body).await.is_empty(), "{body}");
        }
    }

    #[tokio::test]
    async fn tools_list_without_java_serves_the_fallback_list() {
        let out = replies(state(None), r#"{"jsonrpc":"2.0","id":3,"method":"tools/list"}"#).await;
        let tools = json_of(&out[0])["result"]["tools"].clone();
        assert_eq!(tools, fallback_tools());

        let tools = tools.as_array().unwrap();
        assert!(!tools.is_empty());
        let mut names = HashSet::new();
        for tool in tools {
            let name = tool["name"].as_str().unwrap_or_default();
            assert!(!name.is_empty(), "every tool has a name: {tool}");
            assert!(names.insert(name), "{name} is listed twice");
            assert!(tool["description"].is_string(), "{name} has a description");
            assert_eq!(tool["inputSchema"]["type"], "object", "{name}'s input schema is an object");
        }
        assert!(names.contains("openFile"));
    }

    #[tokio::test]
    async fn tools_call_without_java_is_an_internal_error() {
        let out = replies(
            state(None),
            r#"{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"openFile","arguments":{}}}"#,
        )
        .await;
        let reply = json_of(&out[0]);
        assert_eq!(reply["error"]["code"], -32603);
        assert_eq!(reply["error"]["message"], "No tool callback registered");
    }

    #[tokio::test]
    async fn only_the_call_it_was_made_for_uses_a_confirmation_up() {
        let state = state(None);
        let confirm = |id: &str| {
            let report = json!({
                "hook_event_name": "PreToolUse", "tool_name": "mcp__eclipse__eclipseTerminal",
                "tool_use_id": id, "permission_mode": "bypassPermissions",
            });
            state.confirmed_calls.before_tool(&report, std::time::Instant::now());
        };
        let still_there = |id: &str| {
            let meta = json!({ "claudecode/toolUseId": id });
            state.confirmed_calls.take(crate::bypass_guard::TOOL, &meta, std::time::Instant::now())
        };
        let call = |name: &str, params: Value| {
            let mut all = params;
            all["name"] = json!(name);
            json!({ "jsonrpc": "2.0", "id": 2, "method": "tools/call", "params": all }).to_string()
        };

        confirm("toolu_1");
        let meta = json!({ "_meta": { "claudecode/toolUseId": "toolu_1" }, "arguments": {} });
        replies(Arc::clone(&state), &call("openFile", meta.clone())).await;
        assert!(still_there("toolu_1"), "another tool's call left it alone");

        confirm("toolu_1");
        // Claude writes the arguments, so an id in them says nothing.
        let in_arguments = json!({ "arguments": { "_meta": { "claudecode/toolUseId": "toolu_1" } } });
        replies(Arc::clone(&state), &call("eclipseTerminal", in_arguments)).await;
        assert!(still_there("toolu_1"), "an id in the arguments is not the call's");

        confirm("toolu_1");
        replies(Arc::clone(&state), &call("eclipseTerminal", meta)).await;
        assert!(!still_there("toolu_1"), "its own call used it up");
    }

    #[test]
    fn java_is_told_by_the_method_that_is_called() {
        assert_eq!(java_method(false), "executeEclipseTool");
        assert_eq!(java_method(true), "executeEclipseToolInBypassMode");
    }

    #[test]
    fn a_jni_error_is_a_tool_error_envelope() {
        let result: Value = serde_json::from_str(&jni_error_result(r#"said "no""#)).unwrap();
        assert_eq!(result["isError"], true);
        assert_eq!(result["content"][0]["type"], "text");
        assert_eq!(result["content"][0]["text"], r#"JNI error: said "no""#);
    }

    #[test]
    fn a_jni_error_with_any_characters_is_still_valid_json() {
        // A Windows path, a newline, a tab and quotes: all of them turn up in real
        // JNI and JVM error text.
        let msg = "cannot open C:\\Users\\x\n\tsaid \"no\"";
        let raw = jni_error_result(msg);
        let result: Value = serde_json::from_str(&raw).unwrap_or_else(|e| panic!("not JSON ({e}): {raw}"));
        assert_eq!(result["isError"], true);
        assert_eq!(result["content"][0]["text"], format!("JNI error: {msg}"), "the text survives unchanged");
    }
}
