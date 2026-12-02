/* livetools.js — A running command's live output on its card, and "Run in background".

   The CLI announces a shell call it runs in the foreground with a task (system/task_started:
   task_type "local_bash", is_backgrounded false), which chat.rs passes on with the call's
   tool_use id. While that call runs, its output so far is asked for by the task's id
   (get_task_output, as the Agent map asks for a background shell's) and shown as the card's
   OUT row; the call's result then takes that row's place (renderToolOutput). "Run in
   background" sends the call to the background (background_tasks, by its tool_use id), after
   which the Agent map lists it with its output and Stop.

   Asked for only while it can be seen: the turn is running, the tab is in front, the line is
   on the page and its OUT row is not folded away. One question at a time; an answer that comes
   after the command has ended is dropped. Nothing here can start a CLI process: a tab that is
   not streaming is never asked about. */

const LIVE_POLL_MS = (typeof BG_OUTPUT_POLL_MS === 'number') ? BG_OUTPUT_POLL_MS : 1000;

function liveDebug(msg) {
  if (window.__ccDebug && window._debugLog) { try { _debugLog('[live-output] ' + msg); } catch (e) {} }
}

/** The tab's running commands, by their tool_use id. */
function liveCommands(t) {
  if (!t.liveCmds) t.liveCmds = new Map();
  return t.liveCmds;
}

/** The command line for `toolUseId` in `t`'s pane, matched by walking the nodes (ids come from
 *  the CLI and are never put into a selector). */
function liveLineOf(t, toolUseId) {
  let found = null;
  if (t && t.pane) t.pane.querySelectorAll('.tool-line[data-tuid]').forEach(el => {
    if (el.dataset.tuid === toolUseId) found = el;
  });
  return found;
}

/** chat.rs's task_started for a call: starts the live output when it is a foreground shell. */
function liveTaskStarted(t, info) {
  if (!t || !info || info.taskType !== 'local_bash' || info.isBackgrounded !== false || info.skipTranscript) return;
  const line = liveLineOf(t, info.parentId);
  if (!line) return;
  const entry = { toolUseId: info.parentId, taskId: info.taskId, line, row: null, bar: null,
                  timer: null, asking: false, ended: false, shown: '' };
  liveCommands(t).set(info.parentId, entry);
  addRunInBackground(t, entry);
  liveDebug('started ' + info.taskId);
  liveSchedule(t, entry, 0);
}

/** chat.rs's task_updated: a command sent to the background or ended stops being asked about. */
function liveTaskUpdated(t, info) {
  if (!t || !info || !info.taskId) return;
  for (const entry of liveCommands(t).values()) {
    if (entry.taskId !== info.taskId) continue;
    if (info.isBackgrounded === true || info.status) liveEnd(t, entry, !!info.isBackgrounded);
  }
}

/** The call's result arrived (before applyToolResult draws it): the live row gives way to it,
 *  an error's included, so the output is never shown twice. */
function liveResultArrived(t, toolUseId) {
  const entry = t && t.liveCmds && t.liveCmds.get(toolUseId);
  if (!entry) return;
  if (entry.row) entry.row.remove();
  liveEnd(t, entry, false);
}

/** Every command of `t` stops being asked about: the turn ended or was stopped, or the tab
 *  closed. Their rows stay as they were, for the result to replace. */
function liveStopAll(t) {
  if (!t || !t.liveCmds) return;
  for (const entry of [...t.liveCmds.values()]) liveEnd(t, entry, false, true);
}

function liveEnd(t, entry, backgrounded, keepRow) {
  if (entry.ended) return;
  entry.ended = true;
  clearTimeout(entry.timer);
  if (entry.bar) entry.bar.remove();
  // Sent to the background: the Agent map has its output now, so the row here is taken away.
  // At its end the result replaces it; a stopped turn leaves it as the last words seen.
  if (entry.row && !keepRow && (backgrounded || !entry.line.isConnected)) entry.row.remove();
  t.liveCmds.delete(entry.toolUseId);
  liveDebug('ended ' + entry.taskId + (backgrounded ? ' (background)' : ''));
}

/** Whether `entry`'s output is worth asking for now. */
function liveVisible(t, entry) {
  if (!t.streaming || t.cancelled || t !== activeTab() || !entry.line.isConnected) return false;
  if (document.visibilityState === 'hidden') return false;
  // Folded away by the reader: the row's own mode, or the whole line's cards hidden.
  if (entry.row && (entry.row.dataset.mode === 'collapsed' || entry.row.closest('.io-block.all-hidden'))) return false;
  return true;
}

function liveSchedule(t, entry, delay) {
  clearTimeout(entry.timer);
  entry.timer = setTimeout(() => liveAsk(t, entry), delay);
}

function liveAsk(t, entry) {
  if (entry.ended) return;
  if (!t.streaming || t.cancelled || !tabById(t.id)) { liveStopAll(t); return; }
  if (entry.asking || !liveVisible(t, entry) || typeof cliAsk !== 'function') {
    liveSchedule(t, entry, LIVE_POLL_MS);
    return;
  }
  entry.asking = true;
  cliAsk(t, 'get_task_output', { task_id: entry.taskId }).then((r) => {
    entry.asking = false;
    if (entry.ended) return;   // came after the end: dropped
    liveShow(t, entry, r);
    liveSchedule(t, entry, LIVE_POLL_MS);
  }, () => {
    entry.asking = false;
    if (!entry.ended) liveSchedule(t, entry, LIVE_POLL_MS);
  });
}

/** Writes the output so far into the call's OUT row, made the first time there is any. */
function liveShow(t, entry, r) {
  const text = bgOutputText(r && r.output, !!(r && r.truncated));
  if (!text || text === entry.shown) return;
  entry.shown = text;
  if (!entry.row || !entry.line.contains(entry.row)) {
    let block = entry.line._ioBlock;
    if (!block || !entry.line.contains(block)) {
      block = document.createElement('div'); block.className = 'io-block';
      entry.line.insertBefore(block, entry.bar);
      entry.line._ioBlock = block;
    }
    entry.row = appendIoRow(block, 'OUT', text, startModeFor('bash'));
    // An OUT row: the result's own replaces it (renderToolOutput).
    entry.row.classList.add('out', 'live');
    joinHiddenLine(entry.line, entry.row);
  } else {
    // More of the same output, written into the row already there: whatever the reader has
    // scrolled to or folded stays as it is.
    const pre = entry.row.querySelector('pre');
    const top = pre ? pre.scrollTop : 0;
    entry.row._setText(text);
    if (pre) pre.scrollTop = top;
  }
  settleCards(entry.line);
  if (t === activeTab()) autoScroll();
}

/** "Run in background" under the running command. */
function addRunInBackground(t, entry) {
  const bar = document.createElement('div'); bar.className = 'live-bar';
  const btn = document.createElement('span'); btn.className = 'live-bg'; btn.textContent = 'Run in background';
  btn.setAttribute('role', 'button'); btn.tabIndex = 0;
  const err = document.createElement('span'); err.className = 'live-err';
  const press = () => {
    if (entry.ended || btn.classList.contains('busy') || typeof cliAsk !== 'function') return;
    btn.classList.add('busy'); btn.setAttribute('aria-disabled', 'true'); err.textContent = '';
    const failed = () => {
      btn.classList.remove('busy'); btn.removeAttribute('aria-disabled');
      if (!entry.ended) err.textContent = 'Could not move this to the background.';
    };
    cliAsk(t, 'background_tasks', { tool_use_id: entry.toolUseId }).then((r) => {
      if (r && r.backgrounded === true) liveEnd(t, entry, true);
      else failed();
    }, failed);
  };
  btn.onclick = press;
  btn.onkeydown = (e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); press(); } };
  bar.appendChild(btn); bar.appendChild(err);
  entry.line.appendChild(bar);
  entry.bar = bar;
}
