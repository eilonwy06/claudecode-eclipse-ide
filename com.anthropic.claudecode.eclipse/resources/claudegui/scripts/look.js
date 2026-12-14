/* look.js — The classic or the new layout of the view ("New Look" in the Claude Code view
   preferences; Automatic is the classic one). The new look is one attribute on <body>, data-look="new": its rules live in
   styles/look.css under body[data-look="new"], and the elements only it shows are in the page
   all the time, hidden otherwise, so switching looks while the view is open costs nothing.

   What CSS cannot do is done here: the update banner moves down to the message box, and the
   moon peeks over whichever box is at the bottom while the conversation is empty or a question
   card is waiting. The tab strip keeps the conversation's title, "+12 −3" and Bookmarks. */

/** Where each moved element sits in the classic look, so it can go back exactly there. */
const LOOK_HOME = {};

function lookIsNew() { return document.body.dataset.look === 'new'; }

/** Java's "Look" preference: 'new' or 'classic'. Also sent when the preference changes. */
window.onLook = function(look) {
  const isNew = look === 'new';
  if (isNew) document.body.dataset.look = 'new'; else delete document.body.dataset.look;
  moveLookControls(isNew);
  updateLookMascot();
  measureLookHead();
  if (typeof syncComposer === 'function') syncComposer();   // the message box's placeholder
  if (typeof lookFilterPlaceholder === 'function') lookFilterPlaceholder();
  // The "+12 −3" button is the New Look's: counted once it is on (changes.js).
  if (isNew && typeof requestChanges === 'function') requestChanges();
  lookRepin();   // your messages' cards are laid out differently in the two looks
  // Focus view's fold lines are worded differently in the two looks (cmdmenu.js).
  if (typeof applyFocusView === 'function' && typeof focusView !== 'undefined' && focusView) {
    focusAll = true; applyFocusView();
  }
};

function moveLookControls(isNew) {
  // The Claude Code update banner sits just over the message box in the new look, with the
  // view's other banners, instead of under the tab strip.
  const banner = document.getElementById('update-banner');
  const composer = document.getElementById('composer');
  const inputWrap = document.getElementById('input-wrap');
  if (banner && composer && inputWrap) {
    if (!LOOK_HOME['update-banner']) LOOK_HOME['update-banner'] = { parent: banner.parentNode, next: banner.nextSibling };
    const home = LOOK_HOME['update-banner'];
    if (isNew) { if (banner.parentNode !== composer) composer.insertBefore(banner, inputWrap); }
    else if (banner.parentNode !== home.parent) home.parent.insertBefore(banner, home.next);
  }
}

/* ---- the working line: how long the turn has run, and the thinking's tokens ---- */

/** Adds the seconds since the turn began and, while Claude thinks, "thinking · N tokens" to the
 *  working line of the tab in front ("13s Herding... thinking · 12 tokens"). Once a second. */
function tickLookWorking() {
  measureLookHead();
  const t = typeof activeTab === 'function' ? activeTab() : null;
  if (t) { if (t.streaming) { if (!t.lookTurnStart) t.lookTurnStart = Date.now(); } else t.lookTurnStart = 0; }
  if (!lookIsNew() || !t || !t.pane) return;
  const line = t.pane.querySelector('.working-turn .working');
  if (!line) return;
  let secs = line.querySelector('.nl-secs'), meta = line.querySelector('.nl-meta');
  if (!secs) {
    secs = document.createElement('span'); secs.className = 'nl-secs';
    const sb = line.querySelector('.sb'); line.insertBefore(secs, sb ? sb.nextSibling : line.firstChild);
  }
  if (!meta) { meta = document.createElement('span'); meta.className = 'nl-meta'; line.appendChild(meta); }
  const s = t.lookTurnStart ? Math.floor((Date.now() - t.lookTurnStart) / 1000) : 0;
  secs.textContent = s > 0 ? s + 's' : '';
  const thinking = typeof thinkingNow === 'function' && thinkingNow();
  const tokens = typeof lastTokens === 'number' && lastTokens > 0 && typeof thinkTokensText === 'function'
    ? ' · ' + thinkTokensText(lastTokens) : '';
  meta.textContent = thinking ? 'thinking' + tokens : '';
}
setInterval(tickLookWorking, 1000);

/** Where the tab strip ends, for the Agent map card that opens just under it (look.css).
 *  Rows above it come and go (the root directories row), so it is measured, not assumed. */
function measureLookHead() {
  const head = document.getElementById('toolbar');
  if (!head || !lookIsNew()) return;
  const app = document.getElementById('app');
  const top = app ? app.getBoundingClientRect().top : 0;
  const v = Math.round(head.getBoundingClientRect().bottom - top) + 'px';
  if (document.body.style.getPropertyValue('--nl-head-bottom') !== v) document.body.style.setProperty('--nl-head-bottom', v);
}
window.addEventListener('resize', () => measureLookHead());

/* ---- the peeking moon ---- */

/** The moon's top rows only (the crescent and its face), so it reads as peeking over an edge:
 *  ICONS.MASCOT's own grid and colours, cut off just under its smile. */
const LOOK_MASCOT_SVG = ICONS.MASCOT.replace(/^<svg[^>]*>/,
  '<svg width="38" height="29" viewBox="0 0 25 19" preserveAspectRatio="xMidYMax slice" shape-rendering="crispEdges" aria-hidden="true">');
const LOOK_MASCOT_RIGHT = 40;   // px from the box's right edge

/** Shows the moon on top of the question card in front, or of the message box while the
 *  conversation is empty; hides it otherwise and always in the classic look. */
function updateLookMascot() {
  const m = document.getElementById('nl-mascot');
  if (!m) return;
  if (!m.firstChild) m.innerHTML = LOOK_MASCOT_SVG;
  let box = null;
  if (lookIsNew()) {
    const card = document.getElementById('bottom-card');
    if (card && card.style.display === 'block' && card.firstElementChild) box = card.firstElementChild;
    else if (document.body.classList.contains('on-welcome')) box = topLookBanner() || document.getElementById('input-wrap');
  }
  if (!box) { m.hidden = true; return; }
  const r = box.getBoundingClientRect();
  if (!r.width) { m.hidden = true; return; }
  m.hidden = false;
  m.style.left = Math.round(r.right - LOOK_MASCOT_RIGHT - m.offsetWidth) + 'px';
  m.style.top = Math.round(r.top - m.offsetHeight) + 'px';
}

/** The highest banner showing over the message box (update, browser, autocompact, usage), so
 *  the moon peeks over the banner, as Clawd does, and never sits on its text or its ×. The
 *  Terminal tip is a line of text, not a banner, and is not one of them. */
function topLookBanner() {
  let top = null;
  ['update-banner', 'browser-banner', 'autowindow-banner', 'usage-warn'].forEach(id => {
    const el = document.getElementById(id);
    if (!el || el.hidden || !el.offsetHeight || el.parentNode !== document.getElementById('composer')) return;
    if (!top || el.getBoundingClientRect().top < top.getBoundingClientRect().top) top = el;
  });
  return top;
}

window.addEventListener('resize', () => updateLookMascot());
(function watchLookBoxes() {
  if (typeof ResizeObserver !== 'function') return;
  const ro = new ResizeObserver(() => updateLookMascot());
  ['bottom-card', 'composer'].forEach(id => { const el = document.getElementById(id); if (el) ro.observe(el); });
})();

/* ---- a message sent while Claude works: Remove from queue, Edit, Send now ----
   Rust sends each such message under a uuid of its own and passes on what the CLI says of it
   ({kind:'queuedMessage', uuid, state}: sent, queued, started, completed, cancelled). The row
   is marked by noteQueuedSend (stream.js) and gets its uuid here. Remove and Edit take it back
   from the CLI's queue (cancel_async_message); Edit puts its words back in the message box.
   Send now stops the turn under way and starts this message (interrupt with send_now). */

const QUEUED_BUSY = { remove: 'Removing…', edit: 'Moving…', send: 'Sending…' };

function queuedTurnOf(t, uuid) {
  if (!t || !t.pane) return null;
  return [...t.pane.querySelectorAll('.turn.queued-msg')].find(el => el.dataset.quuid === uuid) || null;
}

function onQueuedMessage(t, info) {
  if (!t || !t.pane || !info || !info.uuid) return;
  if (info.state === 'sent') {
    const free = [...t.pane.querySelectorAll('.turn.queued-msg')].filter(el => !el.dataset.quuid);
    const turn = free[free.length - 1];
    if (turn) { turn.dataset.quuid = info.uuid; addQueuedActions(t, turn); }
    return;
  }
  const turn = queuedTurnOf(t, info.uuid);
  if (!turn) return;
  if (info.state === 'started' || info.state === 'completed') { unqueueTurn(turn); return; }
  if (info.state === 'cancelled' || info.state === 'failed') {
    if (turn.dataset.takenBack) dropQueuedTurn(t, turn); else unqueueTurn(turn);
  }
}

function unqueueTurn(turn) {
  turn.classList.remove('queued-msg');
  const acts = turn.querySelector('.nl-qactions'); if (acts) acts.remove();
  const box = turn.querySelector(':scope > .user-msg'); if (box) delete box.dataset.qbusy;
}

/** A message taken back from the queue leaves the conversation. */
function dropQueuedTurn(t, turn) {
  if (!turn.isConnected) return;
  turn.remove();
  t.queuedSends = Math.max(0, (t.queuedSends || 0) - 1);
}

function addQueuedActions(t, turn) {
  const box = turn.querySelector(':scope > .user-msg');
  if (!box || box.querySelector('.nl-qactions')) return;
  const acts = document.createElement('span'); acts.className = 'nl-qactions';
  const make = (cls, icon, label, run) => {
    const b = document.createElement('span'); b.className = 'nl-qact ' + cls; b.innerHTML = icon;
    b.title = label; b.setAttribute('role', 'button'); b.setAttribute('aria-label', label); b.tabIndex = 0;
    const go = (e) => { e.stopPropagation(); if (!box.dataset.qbusy) run(); };
    b.onclick = go;
    b.onkeydown = (e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); go(e); } };
    acts.appendChild(b);
  };
  make('remove', ICONS.TRASH, 'Remove from queue', () => takeBackQueued(t, turn, 'remove'));
  make('edit', ICONS.PENCIL, 'Edit', () => takeBackQueued(t, turn, 'edit'));
  make('send', ICONS.SEND, 'Send now. Claude may stop what it’s doing.', () => sendQueuedNow(t, turn));
  box.appendChild(acts);
}

/** Remove from queue and Edit: the CLI gives the message back; Edit puts its words in the box. */
function takeBackQueued(t, turn, how) {
  const box = turn.querySelector(':scope > .user-msg');
  const uuid = turn.dataset.quuid;
  if (!box || !uuid) return;
  box.dataset.qbusy = QUEUED_BUSY[how];
  const body = box.querySelector('.body');
  const words = body ? body.textContent : '';
  const failed = () => { if (turn.isConnected) delete box.dataset.qbusy; };
  cliAsk(t, 'cancel_async_message', { message_uuid: uuid }).then((r) => {
    if (!r || r.cancelled !== true) { failed(); return; }
    turn.dataset.takenBack = '1';
    if (how === 'edit' && t === activeTab()) {
      const input = document.getElementById('input');
      if (input) {
        input.value = input.value ? words + '\n' + input.value : words;
        input.dispatchEvent(new Event('input', { bubbles: true }));
        input.focus();
      }
    }
    dropQueuedTurn(t, turn);
  }, failed);
}

/** Send now: the turn under way stops and this message starts. */
function sendQueuedNow(t, turn) {
  const box = turn.querySelector(':scope > .user-msg');
  const uuid = turn.dataset.quuid;
  if (!box || !uuid) return;
  box.dataset.qbusy = QUEUED_BUSY.send;
  cliAsk(t, 'interrupt', { send_now: true, message_uuid: uuid }).then((r) => {
    if (!r || !r.send_now || r.send_now === 'nothing_waiting') { if (turn.isConnected) delete box.dataset.qbusy; }
  }, () => { if (turn.isConnected) delete box.dataset.qbusy; });
}

/* ---- a finished tool's result in a few words, at the right end of its line ----
   The extension's words: Read "20 lines", Grep "1 line of output" / "No matches found",
   Glob "Found 3 files" / "No files found", and an edit's "+1 −1". Shown in the new look only
   (look.css); the classic look keeps its own summary line under an edit. */
function lookToolSummary(line, text, isError) {
  if (!line || isError) return;
  if (line.dataset.mcp === '1') { lookMcpResult(line, text); return; }
  const name = line.dataset.tname || '';
  const lines = String(text || '').replace(/\s+$/, '').split('\n').filter(l => l.trim() !== '');
  let words = null, adds = 0, dels = 0;
  if (name === 'read') {
    const n = lines.length;
    words = n + ' line' + (n === 1 ? '' : 's');
  } else if (name === 'grep') {
    const n = lines.length === 1 && /^No (matches|files) found/.test(lines[0]) ? 0 : lines.length;
    words = n === 0 ? 'No matches found' : n === 1 ? '1 line of output' : n + ' lines of output';
  } else if (name === 'glob') {
    const n = lines.length === 1 && lines[0] === 'No files found' ? 0 : lines.length;
    words = n === 0 ? 'No files found' : n === 1 ? 'Found 1 file' : 'Found ' + n + ' files';
  } else if (name === 'agent' || name === 'task') {
    words = 'Finished';
  } else if (FOLD_KIND_OF && FOLD_KIND_OF[name] === 'edit') {
    const card = line.querySelector('.code-block.edit');
    if (!card) return;
    adds = Number(card.dataset.adds) || 0; dels = Number(card.dataset.dels) || 0;
    if (!adds && !dels) return;
  } else {
    return;
  }
  let sum = line.querySelector(':scope > .nl-sum');
  if (!sum) { sum = document.createElement('span'); sum.className = 'nl-sum'; line.appendChild(sum); }
  sum.textContent = '';
  if (words !== null) sum.textContent = words;
  else {
    if (adds) { const a = document.createElement('span'); a.className = 'nl-ins'; a.textContent = '+' + adds; sum.appendChild(a); }
    if (dels) { const d = document.createElement('span'); d.className = 'nl-del'; d.textContent = '−' + dels; sum.appendChild(d); }
  }
  sum.classList.toggle('nl-link', name === 'grep' || name === 'glob');
  line.classList.add('nl-has-sum');
}

/* ---- Grep and Glob's result count is a link to their output, as the extension draws it ---- */
document.addEventListener('click', (e) => {
  const sum = e.target && e.target.closest ? e.target.closest('.tool-line > .nl-sum.nl-link') : null;
  if (!sum || !lookIsNew()) return;
  const out = sum.parentElement.querySelector('.io-item[data-kind="output"], .io-item');
  if (out) { e.stopPropagation(); out.click(); }
});

/* ---- your message's time: always in view, or only on the message pointed at ---- */
/** Java's "Show the time in the New Look" preference: 'hover' or 'always'. The new look keeps
 *  the same room for the time either way (look.css), so only whether it is drawn changes. */
window.onTimeDisplay = function(mode) {
  document.body.dataset.time = mode === 'always' ? 'always' : 'hover';
  lookRepin();   // a pinned card's text keeps clear of a time that is always there
};

/* ---- your message's card: three lines, "Show more" under them when there is more ---- */
const LOOK_CLAMP_LINES = 3;
function lookLineHeight(body) { return parseFloat(getComputedStyle(body).lineHeight) || 19.5; }
/** Marks the cards whose whole text fits in three lines, so they have no "Show more": asked
 *  again when the view's width, its font or the look changes. All are read before any is written. */
function lookSyncClamp(boxes) {
  if (!lookIsNew()) return;
  const fits = boxes.map(box => {
    const body = box.querySelector(':scope > .body.clampable');
    if (!body || !body.getClientRects().length) return null;
    return body.scrollHeight <= LOOK_CLAMP_LINES * lookLineHeight(body) + 2;
  });
  boxes.forEach((box, i) => { if (fits[i] !== null) box.classList.toggle('nl-fits', fits[i]); });
}
/** A click on the card's text opens it and folds it again, as its buttons do; one that ends a
 *  selection, or is on something with a click of its own, does not. */
function lookCardClicked(e) {
  if (!lookIsNew()) return;
  const box = e.currentTarget, turn = box.parentElement;
  if (e.target.closest('button, a, .msg-actions, .msg-images, .nl-pin-chev, .nl-qactions')) return;
  const sel = window.getSelection();
  if (sel && !sel.isCollapsed && box.contains(sel.anchorNode)) return;
  if (turn && turn._pin) { if (turn._pin.tall) lookPinOpen(turn, !box.classList.contains('nl-pin-open')); return; }
  if (box.querySelector(':scope > .clamp-toggle') && !box.classList.contains('nl-fits')) box.classList.toggle('expanded');
}

/* ---- the prompt pinned at the top ----
   A tall card is pinned as a strip of two lines with a ⌄ that opens it. Its turn keeps the
   height it has in the conversation and only its last bit stays in view, with the strip drawn
   there, so nothing under it moves when it is pinned or let go. A card that is not tall is
   pinned just as it is: there is nothing to open, so it has no ⌄. */
const LOOK_PIN_GAP = 10;        // between the top of the conversation and the card
const LOOK_TALL_LINES = 4;      // a card with this many lines' worth in it is tall, and so is any with a "Show more"
function lookPinMeasure(turn) {
  const box = turn.querySelector(':scope > .user-msg'), body = box.querySelector(':scope > .body');
  const cs = getComputedStyle(box), px = (k) => parseFloat(cs[k]) || 0;
  const edges = px('paddingTop') + px('paddingBottom') + px('borderTopWidth') + px('borderBottomWidth');
  const lh = body ? lookLineHeight(body) : 19.5, inside = box.offsetHeight - edges;
  const cut = !!box.querySelector(':scope > .clamp-toggle') && !box.classList.contains('nl-fits');
  const tall = !!body && !turn.classList.contains('queued-msg') && (cut || inside >= LOOK_TALL_LINES * lh - 1);
  // The exact height, not offsetHeight's whole pixels: half a pixel off would move what is below.
  const height = parseFloat(getComputedStyle(turn).height), strip = tall ? edges + 2 * lh : height;
  return { tall, height, strip, oneLine: inside < 1.5 * lh, top: LOOK_PIN_GAP - (height - strip) };
}
/** CSS px to what getBoundingClientRect reports, which the view's zoom scales. */
function lookScale(turn) { return turn.offsetHeight ? turn.getBoundingClientRect().height / turn.offsetHeight : 1; }
/** Whether the conversation has been scrolled far enough for this card to be the pinned one. A
 *  pinned turn no longer says where it belongs, so that is read from the one after it. */
function lookPinReached(turn, containerTop) {
  const k = lookScale(turn), pin = turn._pin;
  if (!pin) return turn.getBoundingClientRect().top <= containerTop + lookPinMeasure(turn).top * k + 1;
  const after = turn.nextElementSibling;
  if (!after || after !== pin.after) return turn.getBoundingClientRect().top <= containerTop + LOOK_PIN_GAP * k + 1;
  return after.getBoundingClientRect().top - pin.below * k <= containerTop + pin.top * k + 1;
}
function lookPin(turn) {
  const box = turn.querySelector(':scope > .user-msg'), pin = lookPinMeasure(turn), after = turn.nextElementSibling;
  pin.after = after;
  pin.below = after ? (after.getBoundingClientRect().top - turn.getBoundingClientRect().top) / lookScale(turn) : 0;
  turn._pin = pin;
  const time = turn.querySelector(':scope > .msg-ts-row > .msg-ts');
  turn.style.setProperty('--nl-time', (time ? Math.ceil(time.offsetWidth) : 0) + 'px');
  turn.style.setProperty('--nl-pin-top', pin.top + 'px');
  turn.style.setProperty('--nl-pin-height', pin.height + 'px');
  turn.classList.toggle('nl-tall', pin.tall);
  turn.classList.toggle('nl-one-line', pin.oneLine);
  if (!pin.tall || box.querySelector(':scope > .nl-pin-chev')) return;
  const chev = document.createElement('span');
  chev.className = 'nl-pin-chev'; chev.title = 'Show more'; chev.setAttribute('role', 'button'); chev.tabIndex = 0;
  chev.innerHTML = ICONS.CHEVRONDOWN;
  chev.onclick = (e) => { e.stopPropagation(); lookPinOpen(turn, true); };
  chev.onkeydown = (e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); chev.onclick(e); } };
  const less = document.createElement('button');
  less.type = 'button'; less.className = 'nl-pin-less';
  less.innerHTML = 'Show less<span class="nl-chev">' + ICONS.CHEVRONDOWN + '</span>';
  less.onclick = (e) => { e.stopPropagation(); lookPinOpen(turn, false); };
  box.appendChild(chev); box.appendChild(less);
}
function lookPinOpen(turn, open) {
  const box = turn.querySelector(':scope > .user-msg');
  box.classList.toggle('nl-pin-open', open); box.scrollTop = 0;
  updatePinnedPrompt();
}
function lookUnpin(turn) {
  delete turn._pin;
  turn.classList.remove('nl-tall', 'nl-one-line');
  turn.removeAttribute('style');
  const box = turn.querySelector(':scope > .user-msg');
  box.classList.remove('nl-pin-open'); box.scrollTop = 0;
}
/** Your next message pushes the pinned one out at the top rather than sliding under it. */
function lookPushOut(turn, next, containerTop) {
  let push = 0;
  const box = turn.querySelector(':scope > .user-msg');
  if (next && turn._pin && !box.classList.contains('nl-pin-open')) {   // opened, it stays until it is folded
    const k = lookScale(turn);
    const room = next.getBoundingClientRect().top / k - containerTop / k - LOOK_PIN_GAP;
    push = Math.min(0, Math.round(room - LOOK_PIN_GAP - box.offsetHeight));
  }
  turn.style.transform = push ? 'translateY(' + push + 'px)' : '';
}
/** Measures everything again: the width, the font, the look or the time's display changed. */
function lookRepin() {
  if (typeof activeTab !== 'function') return;
  const t = activeTab(); if (!t || !t.pane) return;
  t.pane.querySelectorAll(':scope > .turn.pinned-prompt').forEach(turn => {
    turn.classList.remove('pinned-prompt'); if (turn._pin) lookUnpin(turn);
  });
  t.pane._lookWidth = messagesEl.clientWidth;
  lookSyncClamp([...t.pane.querySelectorAll(':scope > .turn > .user-msg')]);
  updatePinnedPrompt();
}
/** The view got wider or narrower, or a tab drawn at another width came to the front. */
function lookWidthChanged() {
  const t = typeof activeTab === 'function' && activeTab();
  if (lookIsNew() && t && t.pane && t.pane._lookWidth !== messagesEl.clientWidth) lookRepin();
}

/* ---- Claude's newest reply keeps its time, Copy and Bookmark in view; the others show theirs
   when pointed at. A message of yours under it ends that. ---- */
let lookNewestQueued = null;
/** Asked once per batch: a conversation being opened seals all its replies in one go, in parts
 *  that are not on the page yet. */
function lookNewestReply(pane, reply) {
  (lookNewestQueued = lookNewestQueued || []).push({ pane, reply });
  if (lookNewestQueued.length > 1) return;
  setTimeout(() => {
    const panes = new Set(lookNewestQueued.map(q => q.pane || (q.reply && q.reply.closest('.pane'))).filter(Boolean));
    lookNewestQueued = null;
    panes.forEach(p => {
      const all = p.querySelectorAll('.a-item.reply, .turn > .user-msg'), last = all[all.length - 1];
      p.querySelectorAll('.a-item.reply.nl-newest').forEach(el => { if (el !== last) el.classList.remove('nl-newest'); });
      if (last && last.classList.contains('reply')) last.classList.add('nl-newest');
    });
  }, 0);
}

/* ---- the mode picker's header: "Shift Tab to switch" ---- */
(function addModesHint() {
  const head = document.querySelector('#modes-menu > .head');
  if (!head || head.querySelector('.nl-modes-hint')) return;
  const hint = document.createElement('span'); hint.className = 'nl-modes-hint';
  hint.innerHTML = '<kbd>Shift</kbd> <kbd>Tab</kbd> to switch';
  head.appendChild(hint);
})();

/* ---- the command menu's filter: the extension's words in the new look ---- */
function lookFilterPlaceholder() {
  const f = document.getElementById('actions-slash-filter');
  if (!f) return;
  if (!f.dataset.classicPlaceholder) f.dataset.classicPlaceholder = f.placeholder;
  f.placeholder = lookIsNew() ? 'Filter commands…' : f.dataset.classicPlaceholder;
}

/* ---- an MCP tool's line and result, as the extension draws them ----
   "Eclipse MCP · run as" with a "Request ›" at the right that shows what was asked, and a
   result that is a JSON object shown as rows of name and value (a list of records as a
   table), each value on one line. Built beside the classic parts and shown in the new look only. */

/** "runAs" -> "run as", "eclipse_dialog" -> "eclipse dialog". */
function lookToolWords(name) {
  const p = String(name || '').split('__');
  return p[p.length - 1].replace(/_/g, ' ').replace(/([a-z0-9])([A-Z])/g, '$1 $2').toLowerCase().trim();
}

function lookMcpLine(line, server, name) {
  if (!line || line.querySelector(':scope > .nl-mcp-name')) return;
  line.dataset.mcp = '1';
  const label = document.createElement('span'); label.className = 'nl-mcp-name';
  const srv = document.createElement('b'); srv.textContent = server;
  const mid = document.createElement('span'); mid.className = 'nl-mcp-mid'; mid.textContent = ' MCP · ';
  const tool = document.createElement('b'); tool.textContent = lookToolWords(name);
  label.append(srv, mid, tool);
  const first = line.querySelector(':scope > .tmcp') || line.querySelector(':scope > .tname');
  if (first) first.before(label); else line.appendChild(label);
  const req = document.createElement('span'); req.className = 'nl-req'; req.setAttribute('role', 'button'); req.tabIndex = 0;
  req.innerHTML = 'Request <span class="nl-req-chev">' + ICONS.CHEVRON + '</span>';
  const flip = (e) => { e.stopPropagation(); line.classList.toggle('nl-req-open'); };
  req.onclick = flip;
  req.onkeydown = (e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); flip(e); } };
  line.appendChild(req);
}

const LOOK_KV_ROWS = 6;     // rows shown before "Show more"

function lookKvValue(v) {
  if (v === null) return 'null';
  if (typeof v === 'object') { try { return JSON.stringify(v); } catch (e) { return String(v); } }
  return String(v);
}
function lookIsRecordList(v) {
  return Array.isArray(v) && v.length > 0 && v.every(x => x && typeof x === 'object' && !Array.isArray(x));
}

/** The result of an MCP call as rows and tables, or null when it is not a JSON object. */
function lookKvTable(text) {
  let data;
  try { data = JSON.parse(String(text || '').trim()); } catch (e) { return null; }
  if (!data || typeof data !== 'object' || Array.isArray(data)) return null;
  const keys = Object.keys(data);
  if (!keys.length) return null;
  const box = document.createElement('div'); box.className = 'nl-kv';
  let rows = 0;
  // Lists of records first, each as a table under its name; then the other values as rows.
  keys.filter(k => lookIsRecordList(data[k])).forEach(k => {
    const cap = document.createElement('div'); cap.className = 'nl-kv-cap'; cap.textContent = k; box.appendChild(cap);
    const cols = [...new Set(data[k].flatMap(r => Object.keys(r)))].slice(0, 4);
    const tbl = document.createElement('table'); tbl.className = 'nl-kv-tbl';
    const hr = tbl.insertRow(); cols.forEach(c => { const th = document.createElement('th'); th.textContent = c; hr.appendChild(th); });
    data[k].forEach(r => {
      const tr = tbl.insertRow(); rows++;
      if (rows > LOOK_KV_ROWS) tr.className = 'nl-kv-more';
      cols.forEach(c => { const td = tr.insertCell(); const s = document.createElement('span'); s.textContent = r[c] === undefined ? '' : lookKvValue(r[c]); td.appendChild(s); });
    });
    box.appendChild(tbl);
  });
  const grid = document.createElement('div'); grid.className = 'nl-kv-grid';
  keys.filter(k => !lookIsRecordList(data[k])).forEach(k => {
    rows++;
    const kEl = document.createElement('span'); kEl.className = 'nl-kv-k'; kEl.textContent = k;
    const vEl = document.createElement('span'); vEl.className = 'nl-kv-v'; vEl.textContent = lookKvValue(data[k]); vEl.title = vEl.textContent.slice(0, 2000);
    if (rows > LOOK_KV_ROWS) { kEl.classList.add('nl-kv-more'); vEl.classList.add('nl-kv-more'); }
    grid.append(kEl, vEl);
  });
  if (grid.childNodes.length) box.appendChild(grid);
  if (rows > LOOK_KV_ROWS) {
    const more = document.createElement('span'); more.className = 'nl-kv-toggle'; more.setAttribute('role', 'button'); more.tabIndex = 0;
    const say = () => { more.innerHTML = (box.classList.contains('open') ? 'Show less ' : 'Show more ') + ICONS.CHEVRONDOWN; };
    const flip = (e) => { e.stopPropagation(); box.classList.toggle('open'); say(); };
    more.onclick = flip;
    more.onkeydown = (e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); flip(e); } };
    say();
    box.appendChild(more);
  }
  return box;
}

/** Puts an MCP call's result in rows beside its plain text (shown in the new look only). */
function lookMcpResult(line, text) {
  if (!line || line.dataset.mcp !== '1') return;
  const out = line.querySelector('.io-item[data-kind="output"]');
  if (!out || out.querySelector('.nl-kv')) return;
  const kv = lookKvTable(text);
  if (!kv) return;
  out.appendChild(kv);
  out.classList.add('nl-has-kv');
}
