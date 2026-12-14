/* stream.js — Java->JS streaming callbacks (window.on*), withTab guard, onCompact handling
   + the "Compacted chat" collapsible, theme push. */

/* Java → JS streaming callbacks. Each carries the TAB ID its process belongs to;
   loadRender(tab) points the render globals at that tab so concurrent streams from
   different tabs never clobber each other. */
/* onStreamStart also fires when a QUEUED turn begins (after the previous turn's
   onStreamEnd) — restore the working indicator so the succession is visible. */
/* Drop any streaming callback for a tab whose turn was cancelled: chatCancel is
   async, so late deltas from the stopped process keep arriving — swallow them all
   until the user starts a new turn (doSend clears the flag). This is what makes Stop
   truly stop the front-end (joebiden18). */
/** @param {string} tabId @param {(t: Tab) => void} fn */
function withTab(tabId, fn) { const t = tabById(tabId); if (!t || t.cancelled) return; loadRender(t); fn(t); }
window.onStreamStart   = (tabId) => withTab(tabId, (t) => { setStreaming(true); ensureWorking(); clearRetryStatus(t); });
window.onThinking      = (tabId, text) => withTab(tabId, (t) => { dropResumeNote(t); clearRetryStatus(t); appendThinking(text); });
window.onThinkingBlock = (tabId, kind) => withTab(tabId, () => {
  if (kind === 'narration') markNarration();
  else if (kind === 'start') endThinkingBlock();
});
window.onStreamText    = (tabId, text) => withTab(tabId, (t) => { dropResumeNote(t); clearRetryStatus(t); appendAssistant(text); });
/* Turn over → the CLI has written this turn's user line, so the bubble sent a
   moment ago can finally learn which transcript line it owns (its hover actions
   stay hidden until then). */
const streamEnded = (tabId) => withTab(tabId, (t) => { t.compacting = false; clearRetryStatus(t); liveStopAll(t); hideWorking(); endAssistant(); setStreaming(false); backfillMessageIds(t); if (typeof refreshReplies === 'function') refreshReplies(t); refreshTabTitle(t);
  if (typeof requestChanges === 'function') requestChanges(t);      // the "+12 −3" button (changes.js)
  if (typeof readCompactPoint === 'function') readCompactPoint(t);  // an autocompact offer (autocompact.js)
});
/* A turn that Stop ended reports its end like any other, and by then everything of it is being
   dropped (withTab). A message queued behind it is not: the CLI runs it as the next turn once the
   stopped one is over, so that is where the guard comes off, and the turn that follows is shown. */
window.onStreamEnd = (tabId) => {
  const t = tabById(tabId);
  if (t && t.cancelled && t.queuedAfterStop) { t.cancelled = false; t.queuedAfterStop = false; return; }
  streamEnded(tabId);
};
window.onToolStart     = (tabId, n) => withTab(tabId, (t) => { dropResumeNote(t); clearRetryStatus(t); addToolLine(n); });
window.onToolEnd       = (tabId, j) => withTab(tabId, (t) => {
  // A running command's live output gives way to its result (livetools.js).
  try { const r = JSON.parse(j); if (r && r.id) liveResultArrived(t, r.id); } catch (e) {}
  applyToolResult(j); startTurnAfterQueuedSend(t);
  if (typeof requestChanges === 'function' && t === activeTab()) requestChanges(t);
});
/* A running subagent's own current step (chat.rs never gives its OWN tool calls a
   top-level onToolStart — that would interleave a bogus line into the main
   transcript) — agents.js reads this to show what a running Agent is doing right now. */
window.onAgentActivity = (tabId, j) => withTab(tabId, (t) => {
  if (typeof applyAgentActivity === 'function') applyAgentActivity(j, t);
});
window.onSystemMessage = () => {};   /* backend system/init noise — ignored */
/* A note from the plugin itself, not the CLI (e.g. the FreeBSD setup guide sent to
   Claude after an fdescfs failure). Display only, in the tab it concerns. */
window.onNotice        = (tabId, m) => withTab(tabId, (t) => addSystemTo(t, 'ⓘ ' + m));
window.onError         = (tabId, m) => withTab(tabId, (t) => { hideWorking(); endAssistant(); setStreaming(false); addSystem('⚠ ' + augmentError(m)); if (typeof refreshReplies === 'function') refreshReplies(t); });
window.onStatusUpdate  = () => {};
window.onSessionId     = (tabId, id) => { const t = tabById(tabId); if (t && id) { t.sessionId = id; persistTabPrefs(t); if (typeof requestChanges === 'function' && t === activeTab()) requestChanges(t); } };

/* Compaction lifecycle from the CLI (manual /compact or auto-compact), phases:
   compacting → (failed | boundary → summary). While compacting the working gerund
   is pinned to "Compacting…"; a boundary drops the collapsible "Compacted chat ·
   <trigger> · Nk tokens freed" line, whose body fills in when the summary echo
   arrives. A failure needs nothing extra — the CLI answers the turn with the
   error text ("Not enough messages to compact."), which renders as a normal
   gray-dot line (joebiden reference). */
/**
 * @typedef {Object} CompactEvent
 * @property {"compacting"|"failed"|"boundary"|"summary"} phase
 * @property {string} [error]      failed only ("Not enough messages to compact.")
 * @property {"manual"|"auto"} [trigger]  boundary only
 * @property {number} [preTokens]  boundary only — context tokens before compaction
 * @property {number} [postTokens] boundary only — tokens after (freed = pre − post)
 * @property {string} [text]       summary only — the markdown summary body
 */
/** @type {(tabId: string, json: string) => void} json is a serialized {@link CompactEvent} */
window.onCompact = (tabId, json) => withTab(tabId, (t) => {
  let info = {}; try { info = JSON.parse(json) || {}; } catch (e) { return; }
  if (info.phase === 'compacting') {
    t.compacting = true;
    if (workingEl) {
      // Morph whatever gerund is up into the pinned "Compacting" and stop cycling.
      if (gerundCycleTimer) { clearTimeout(gerundCycleTimer); gerundCycleTimer = null; }
      if (gerundTypeTimer) { clearTimeout(gerundTypeTimer); gerundTypeTimer = null; }
      const el = workingEl.querySelector('.gerund');
      const prev = workingGerund; workingGerund = 'Compacting';
      if (el) morphGerund(prev, 'Compacting', el, null);
    } else ensureWorking();   // showWorking pins itself via t.compacting
  } else if (info.phase === 'failed') {
    t.compacting = false;
    compactionOver(t);
  } else if (info.phase === 'boundary') {
    noteCacheCompacted(t);
    if (typeof compactPointMoved === 'function') compactPointMoved(t);
    const freed = Math.max(0, (info.preTokens || 0) - (info.postTokens || 0));
    // An automatic compaction comes in the middle of a turn. What Claude writes after it
    // belongs under its line, as a reload shows it — not in the turn above, which is
    // about to be folded away with everything else up there.
    endAssistant();
    const answered = info.trigger === 'manual' ? compactBubbleTurn(t.pane) : null;
    // What the user has sent and Claude has not been given yet is not from before the
    // compaction: it is answered after it. It stays in view, under the compaction's line.
    const waiting = sentForAfterCompaction(t, answered);
    foldBeforeCompaction(t.pane, answered, waiting);
    t._compEl = addCompacted(t.pane, info.trigger, freed, '');
    waiting.forEach(turn => t.pane.appendChild(turn));
    scrollBottom();
    // The boundary is the compaction's end: the summary that follows only fills the line in,
    // and need not come for the word to be let go of.
    t.compacting = false;
    compactionOver(t);
  } else if (info.phase === 'summary') {
    t.compacting = false;
    if (t._compEl) t._compEl.querySelector('.comp-body').innerHTML = renderMarkdown(info.text || '');
    compactionOver(t);
  }
});
/* A line the CLI said to the user in its own voice mid-conversation (a hook that blocked a turn,
   the safeguards stopping a reply, ...): {kind, text}. Not onNotice, which is the plugin's own. */
window.onCliNotice = (tabId, json) => withTab(tabId, (t) => {
  let n = {}; try { n = JSON.parse(json) || {}; } catch (e) { return; }
  // A hand-back for an Agent call it is the CLI's own wording of: it takes the place of the line
  // made from the agent's end event, when that is already up.
  if (n.kind === 'handback' && n.toolUseId) setHandback(t, n.toolUseId, n.text);
  // A request the CLI will send again: the working line counts down to it (working.js).
  else if (n.kind === 'retry') showRetryStatus(t, n);
  // Another model answering: the CLI's words, a warning when the one picked could not be used,
  // and then the model shown is the one answering (models.js).
  else if (n.kind === 'fallback') {
    addNotice(t, n.warning ? 'warning' : 'fallback', n.text, '');
    if (n.warning && n.model) showFallbackModel(t, n.model);
  }
  else addNotice(t, n.kind, n.text, n.body || '');
});
/* The working indicator lets go of "Compacting" once compaction is over. A moment later,
   not at once: a manual /compact ends its turn right behind this, and the indicator with
   it, so there is nothing to let go of and no other word should flash by on the way out.
   An automatic one is in the middle of a turn that goes on, and so does the indicator. */
const COMPACTION_OVER_MS = 400;
function compactionOver(t) {
  clearTimeout(t._compOverTimer);   // the boundary and its summary ask one after the other
  t._compOverTimer = setTimeout(() => {
    if (t.cancelled || !t.streaming || t.compacting) return;
    loadRender(t);
    unpinCompactingGerund(t);
  }, COMPACTION_OVER_MS);
}

/* The "Compacted chat · manual · 25k tokens freed ⌄" collapsible (joebiden):
   italic muted head, chevron flips when the summary body is expanded. */
const CHEV_DOWN = '<svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M6 9l6 6 6-6"/></svg>';
/** @param {number} n @returns {string} "22k" / "812" */
function fmtTokens(n) { return n >= 1000 ? Math.round(n / 1000) + 'k' : String(n); }
/**
 * Renders the "Compacted chat · <trigger> · Nk tokens freed" collapsible.
 * @param {HTMLElement} pane        the tab's transcript pane
 * @param {"manual"|"auto"} trigger
 * @param {number} freed            tokens freed (0 hides the "freed" segment)
 * @param {string} summaryText      markdown body; "" = filled later via t._compEl
 * @returns {HTMLElement|null}      the .compacted element (null without a pane)
 */
function addCompacted(pane, trigger, freed, summaryText) {
  if (!pane) return null;
  const turn = document.createElement('div'); turn.className = 'turn';
  const el = document.createElement('div'); el.className = 'compacted';
  const head = document.createElement('div'); head.className = 'comp-head';
  let label = 'Compacted chat · ' + (trigger || 'manual');
  if (freed > 0) label += ' · ' + fmtTokens(freed) + ' tokens freed';
  head.innerHTML = '<span class="comp-lbl"></span><span class="chev">' + CHEV_DOWN + '</span>';
  head.querySelector('.comp-lbl').textContent = label;
  head.onclick = () => el.classList.toggle('open');
  // a-body class: the global `* { margin:0; padding:0 }` reset strips list
  // indentation, and only .a-body's rules restore it — without this, ol/ul
  // bullets in the summary hang at the pane's left edge.
  const body = document.createElement('div'); body.className = 'comp-body a-body';
  if (summaryText) body.innerHTML = renderMarkdown(summaryText);
  el.appendChild(head); el.appendChild(body);
  turn.appendChild(el); pane.appendChild(turn);
  return el;
}

/* ---- The messages from before a compaction ----
   Once a conversation is compacted, Claude no longer has what was said above the
   compaction, only its summary. Those messages are put under one "Messages before
   compaction" line at the top of the conversation, closed until it is clicked — or,
   with the preference "Hide messages from before a compaction" (on unless turned off),
   not shown at all, line included.

   They are marked where they stand, never moved: a .pre-compact class on each of the
   pane's children above the last compaction, and chat.css to say whether they show.
   find.js, the pinned prompt and the turn in progress all go by the pane's own
   children, and so stay right; find.js passes over what has no box, as it does a closed
   thinking block. */
const PRE_COMPACT_LABEL = 'Messages before compaction';
/**
 * Folds away everything in `pane` above `before` — every child there is when `before`
 * is null — and closes the section. Called when a compaction finishes and when a
 * compacted conversation is rebuilt from history, before the compaction's own line (and
 * its /compact bubble) are drawn.
 * @param {HTMLElement} pane
 * @param {Element|null} before  the first child that is NOT part of it
 * @param {Element[]} [except]   children above `before` that are not part of it either
 *   (sentForAfterCompaction)
 */
function foldBeforeCompaction(pane, before, except) {
  if (!pane) return;
  const head = pane.querySelector(':scope > .pre-compact-head');
  for (let el = pane.firstElementChild; el && el !== before; el = el.nextElementSibling) {
    if (el === head || el.classList.contains('working-turn')) continue;
    if (except && except.indexOf(el) >= 0) continue;
    el.classList.add('pre-compact');
  }
  if (!ensurePreCompactHead(pane, false)) return;   // nothing above the compaction: nothing to put a line over
  setPreCompactOpen(pane, false);
}
/**
 * Sees that a pane has its "Messages before compaction" line, first of its children,
 * when it has anything for one: a message marked as from before a compaction — or,
 * with `anyway`, a part of the conversation that was not read and is fetched when the
 * line is opened (history.js, fetchEarlierPart). Opens and closes nothing.
 * @returns {HTMLElement|null} the line, null when the pane has none and needs none
 */
function ensurePreCompactHead(pane, anyway) {
  let head = pane.querySelector(':scope > .pre-compact-head');
  if (!head) {
    if (!anyway && !pane.querySelector(':scope > .pre-compact')) return null;
    head = makePreCompactHead(pane);
  }
  if (pane.firstElementChild !== head) pane.insertBefore(head, pane.firstElementChild);
  return head;
}
/* The "Messages before compaction ⌄" line. A turn like any other, so it takes the first
   turn's place and margin; the look is the "Compacted chat" line's (chat.css names both). */
function makePreCompactHead(pane) {
  const turn = document.createElement('div'); turn.className = 'turn pre-compact-head';
  const el = document.createElement('div'); el.className = 'pre-compact-fold';
  const head = document.createElement('div'); head.className = 'comp-head';
  head.innerHTML = '<span class="comp-lbl"></span><span class="chev">' + CHEV_DOWN + '</span>';
  head.querySelector('.comp-lbl').textContent = PRE_COMPACT_LABEL;
  head.onclick = () => setPreCompactOpen(pane, !pane.classList.contains('pre-open'));
  el.appendChild(head); turn.appendChild(el);
  return turn;
}
/** Opens or closes a pane's "Messages before compaction" section. Opened, the part of
 *  the conversation that was not read when it was reopened is fetched, if there is one. */
function setPreCompactOpen(pane, open) {
  if (!pane) return;
  pane.classList.toggle('pre-open', !!open);
  const fold = pane.querySelector(':scope > .pre-compact-head > .pre-compact-fold');
  if (fold) fold.classList.toggle('open', !!open);
  if (open && typeof fetchEarlierPart === 'function') fetchEarlierPart(tabs.find(t => t.pane === pane));
  if (open) measureRevealed(pane);   // what was drawn under it while it was closed is cut to size now
  updatePinnedPrompt();   // the prompts that just came or went are candidates for it
}
/* The turns of the messages the user has sent that a compaction now finishing does NOT
   take with it: the ones Claude is given after it. A prompt that set an automatic
   compaction off is one (the CLI compacts first and answers it then), and so is anything
   sent while a turn was running that is still waiting its turn. The transcript tells them
   apart, and a reload draws them under the compaction's line, where they are put here.

   A message is one of them when the transcript does not hold its line yet, or holds it
   after this compaction's own — the list of the conversation's messages says how many
   compactions precede each (session.rs, message_ids), and the tab counts its own
   (`t.compactions`). A bubble still without a line that stands above one that has its
   line is not waiting to be written: it is one the transcript never took, and stays
   where it is. `answered` is the /compact this compaction answers, which keeps its place.
   None when the transcript cannot be read, or lists no message at all. */
function sentForAfterCompaction(t, answered) {
  t.compactions = (t.compactions || 0) + 1;
  const list = typeof backfillMessageIds === 'function' ? backfillMessageIds(t) : null;
  if (!list || !list.length) return [];   // nothing to tell them apart by
  const precede = {};
  list.forEach(m => { if (m && m.id) precede[m.id] = Number(m.compactions) || 0; });
  const turns = [];
  let lineBelow = false;   // a bubble further down has its line
  const boxes = [].slice.call(t.pane.querySelectorAll(':scope > .turn > .user-msg'));
  for (let i = boxes.length - 1; i >= 0; i--) {
    const turn = boxes[i].parentNode, mid = boxes[i].dataset.mid;
    if (turn === answered || turn.classList.contains('pre-compact')) continue;
    if (mid) { lineBelow = true; if ((precede[mid] || 0) >= t.compactions) turns.unshift(turn); }
    else if (!lineBelow) turns.unshift(turn);
  }
  return turns;
}
/* The turn of the /compact the user sent and the compaction now finishing answers, so
   it stays out of the fold with the line that follows it. Looked for from the end, and
   no further back than the last "Compacted chat" line: a /compact above that one was
   answered by it. None when the compaction came from elsewhere (another device). */
function compactBubbleTurn(pane) {
  for (let el = pane.lastElementChild; el; el = el.previousElementSibling) {
    if (el.querySelector(':scope > .compacted')) return null;
    const box = el.querySelector(':scope > .user-msg');
    if (box && /^\/compact(\s|$)/.test(String(box._rawText || '').trim())) return el;
  }
  return null;
}
/* The preference "Hide messages from before a compaction", pushed by Java at load and
   on every change. On until Java says otherwise, as the preference is, so a tab rebuilt
   before the first push never shows what is about to be hidden. */
document.documentElement.classList.add('hide-pre-compact');
function hidingBeforeCompaction() { return document.documentElement.classList.contains('hide-pre-compact'); }
window.onHideBeforeCompaction = function(hide) {
  document.documentElement.classList.toggle('hide-pre-compact', !!hide);
  // A section left open has its unread part fetched now that it shows.
  if (!hide && typeof fetchEarlierPart === 'function') {
    tabs.forEach(t => { if (t.pane.classList.contains('pre-open')) fetchEarlierPart(t); });
  }
  if (!hide && activeTab()) measureRevealed(activeTab().pane);   // an open section shows again
  updatePinnedPrompt();
  if (typeof renderBookmarks === 'function') renderBookmarks();   // its list leaves the hidden replies out
};

/* Light/dark theming (issue #78). Java pushes the ambient Eclipse theme via
   onTheme('light'|'dark') on load, on refocus, and on the workbench theme change;
   the <html> class toggles the :root.light token overrides. Dark is the default.

   tabBg/tabBgActive (optional): the REAL editor-area tab-folder colors, sampled
   directly off Eclipse's own CTabFolder widget (ClaudeGuiView.findEditorAreaTabColors)
   rather than guessed at in tokens.css — a hardcoded value can't be right for every
   OS/GTK theme. Set as inline styles on :root, which win over both :root and
   :root.light in the cascade without touching any selector; omitted (both undefined)
   when Java couldn't sample them, leaving tokens.css's own values as the fallback. */
window.onTheme = (mode, tabBg, tabBgActive) => {
  document.documentElement.classList.toggle('light', mode === 'light');
  const root = document.documentElement.style;
  if (tabBg) root.setProperty('--tab-bg', tabBg); else root.removeProperty('--tab-bg');
  if (tabBgActive) root.setProperty('--tab-bg-active', tabBgActive); else root.removeProperty('--tab-bg-active');
};

/* The Claude Code View Font and Claude Code View Monospace Font (General > Appearance >
   Colors and Fonts), pushed by ClaudeGuiView.pushFonts() as {name, height, defName,
   defHeight} or null. Every font size in the stylesheets is var(--view-font-size, 13px) or
   var(--mono-font-size, 12px), less or more a few px, and every font list is
   var(--view-font-family, …) or var(--mono-font-family, …) around the one the view had
   before, so a font left at its default sets nothing and the view stays as it was. A
   changed size scales from that default (10pt is 13px, 12pt is 15.6px), so a size the user
   picks moves every text size in step; a changed family is put in front of a generic one. */
const VIEW_FONT_BASE_PX = 13, MONO_FONT_BASE_PX = 12;
function applyViewFont(kind, f, basePx, generic) {
  const root = document.documentElement.style;
  const sizeVar = '--' + kind + '-font-size', familyVar = '--' + kind + '-font-family';
  if (!f || !f.name || !(f.height > 0) || !(f.defHeight > 0)) {
    root.removeProperty(sizeVar); root.removeProperty(familyVar);
    return 'default';
  }
  const sameFamily = String(f.name).toLowerCase() === String(f.defName || '').toLowerCase();
  if (sameFamily) root.removeProperty(familyVar);
  else root.setProperty(familyVar, '"' + String(f.name).replace(/[\\"]/g, '\\$&').replace(/[\r\n]/g, ' ') + '", ' + generic);
  const px = Math.round(basePx * f.height / f.defHeight * 100) / 100;
  if (f.height === f.defHeight) root.removeProperty(sizeVar); else root.setProperty(sizeVar, px + 'px');
  return (sameFamily ? 'default family' : f.name) + ', ' + (f.height === f.defHeight ? 'default size' : px + 'px');
}
window.onFonts = (view, mono) => {
  const v = applyViewFont('view', view, VIEW_FONT_BASE_PX, 'sans-serif');
  const m = applyViewFont('mono', mono, MONO_FONT_BASE_PX, 'monospace');
  if (typeof lookIsNew === 'function' && lookIsNew()) lookRepin();   // the message cards' lines are another height now
  try { if (window.__ccDebug && window._debugLog) window._debugLog('[FONT] view: ' + v + ' | monospace: ' + m); } catch (e) {}
};

/* Which of a question's options an answer names, and what is left over (an "Other" answer).
   A single-select answer is one label. A multi-select one is the ticked labels joined by ", ",
   then perhaps the typed text, so labels are taken off the front one at a time, the longest that
   fits first — a label may itself hold a comma — and whatever no label matches is the Other text. */
function pickedFromAnswer(q, answer) {
  const labels = (q.options || []).map(o => (o && o.label) || '');
  const text = String(answer == null ? '' : answer);
  if (!q.multiSelect) {
    const at = labels.indexOf(text);
    return at >= 0 ? { picked: [at], other: '' } : { picked: [], other: text };
  }
  const picked = [];
  let rest = text;
  while (rest) {
    let best = -1;
    labels.forEach((l, i) => {
      if (picked.indexOf(i) >= 0 || !l || !rest.startsWith(l)) return;
      if (rest.length !== l.length && !rest.startsWith(', ', l.length)) return;
      if (best < 0 || l.length > labels[best].length) best = i;
    });
    if (best < 0) break;
    picked.push(best);
    rest = rest.slice(labels[best].length + (rest.length > labels[best].length ? 2 : 0));
  }
  return { picked, other: rest };
}
/* The output of an AskUserQuestion call, as the call's own tool output: under its "Questions" line,
   every question with all its options, the chosen ones marked, in a card (start mode from the Preferences) headed "Answered · N
   questions" that folds the list away. `answers` is the answer text by question text, as the CLI
   records it. `outcome` is 'declined' (dismissed) or 'timeout' for questions nobody answered: the
   same box headed "Declined" / "Timed out", every option left unselected (the call's own dot is
   red then). Drawn live from the card's own state and again when a conversation is reopened.
   Returns false when there is no line to put it under. */
function renderQuestionsOutput(line, questions, answers, outcome) {
  if (!line || !questions || !questions.length) return false;
  const stale = line.querySelector(':scope > .q-overview'); if (stale) stale.remove();
  const unanswered = outcome === 'declined' || outcome === 'timeout';
  const box = newCard(document.createElement('div'), startModeFor('askuserquestion'));   // a card like the other outputs: the Preferences' start mode, the line's arrow
  box.className = 'q-overview' + (unanswered ? ' unanswered' : '');
  const head = document.createElement('div'); head.className = 'qo-head';
  const sub = document.createElement('div'); sub.className = 'qo-sub';
  sub.appendChild(document.createTextNode((outcome === 'declined' ? 'Declined' : outcome === 'timeout' ? 'Timed out' : 'Answered') + ' \u00b7 ' + questions.length + (questions.length === 1 ? ' question' : ' questions')));
  const chev = document.createElement('span'); chev.className = 'chev'; chev.innerHTML = ICONS.CHEVRON;
  sub.appendChild(chev); head.appendChild(sub);
  // The header folds the list to it and opens it again, as any card's own controls change that card alone.
  head.onclick = () => userSetCardMode(box, box.dataset.mode === 'collapsed' ? (box._openMode || 'preview') : 'collapsed');
  box.appendChild(head);
  const body = document.createElement('div'); body.className = 'qo-body';
  questions.forEach(q => {
    body.appendChild(Object.assign(document.createElement('div'), { className: 'qo-q', textContent: q.question || '' }));
    const got = pickedFromAnswer(q, answers && answers[q.question]);
    const row = (label, desc, on) => {
      const r = document.createElement('div'); r.className = 'qo-opt' + (on ? ' sel' : '');
      r.appendChild(Object.assign(document.createElement('div'), { className: q.multiSelect ? 'qo-check' : 'qo-radio' }));
      const t = document.createElement('div'); t.className = 'qo-text';
      t.appendChild(Object.assign(document.createElement('div'), { className: 'qo-label', textContent: label }));
      if (desc) t.appendChild(Object.assign(document.createElement('div'), { className: 'qo-desc', textContent: desc }));
      r.appendChild(t); body.appendChild(r);
    };
    (q.options || []).forEach((o, oi) => row((o && o.label) || '', o && o.description, got.picked.indexOf(oi) >= 0));
    // An "Other" answer is not one of the options, so it is the extra row, with what was typed.
    if (got.other) row('Other', got.other, true);
  });
  box.appendChild(body);
  line.appendChild(box);
  ensureCardChevron(line);   // the line was settled before it had a card: the arrow that hides and shows it
  syncLineChevron(line);
  return true;
}
/* The "Questions" line of the call that asked a set of questions: where their output goes. */
function lastAskingLine(turn) {
  if (!turn) return null;
  const lines = [].slice.call(turn.querySelectorAll(':scope > .tool-line')).filter(l => l.dataset.tname === 'askuserquestion');
  return lines.length ? lines[lines.length - 1] : null;
}
/* After the user answers a card, end the current assistant turn so Claude's
   follow-up response streams into a NEW turn BELOW the answer card — not into the
   turn that was open above it (which would push the answer card to the bottom). */
/* After a question is answered, dismissed or timed out: Claude's reply goes on in the SAME turn,
   under the call's output, so the rail runs on through it. (The output is inside the call's line,
   not a turn of its own, so nothing needs a new turn below it.) */
function resumeAfterQuestions() {
  finalizeThink();
  curBody = null; curText = '';
  showWorking();
}
function startFreshTurn() {
  finalizeThink();
  curTurn = null; curBody = null; curText = '';
  showWorking();
}
/* A message sent while Claude is working. Its bubble is drawn at once, at the end of the
   pane, but Claude does not read it until the tool it is running is done: the CLI hands it
   over right after that tool's result (in 70 of the 80 queued messages in the transcripts
   examined, the line it follows is a tool_result). What Claude writes before that belongs
   above the bubble, and what it writes after, below it. So the send is remembered, and the
   next tool result starts a new turn under the bubble, for the rest to stream into —
   without that, the turn that was open above the bubble keeps taking everything and the
   bubble stays stuck at the bottom. A turn that ends first takes the message as the next
   turn, which opens below the bubble by itself. */
function noteQueuedSend(t) {
  if (!t) return;
  t.queuedSends = (t.queuedSends || 0) + 1;
  // The message just added waits for the turn to end: the new look marks it "Queued" (look.css).
  const msgs = t.pane ? t.pane.querySelectorAll('.turn > .user-msg') : [];
  const last = msgs.length ? msgs[msgs.length - 1].parentElement : null;
  if (last) last.classList.add('queued-msg');
}
function startTurnAfterQueuedSend(t) {
  if (!t || !t.queuedSends) return;
  t.queuedSends = 0;
  if (t.pane) t.pane.querySelectorAll('.turn.queued-msg').forEach(el => el.classList.remove('queued-msg'));
  startFreshTurn();
}

