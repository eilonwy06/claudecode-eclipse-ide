/* ui.js — Menu open/close/positioning, zoom/ctx-menu blockers, tab-strip scrollbar,
   composer input/send elements + basic listeners. */

/* ---- front-end-only interactions ---- */
let openMenuEl = null, openAnchor = null;   // openAnchor = the trigger element the menu is glued to
let menusClosed = 0;   // times closeMenus() has run — how the click listener below tells a menu opened mid-gesture
function closeMenus() {
  menusClosed++;
  // history-panel is the one .menu that also needs the Java-side cancel-key context
  // (see registerOverlayCancel in history.js) — every OTHER close path for it funnels
  // through here (click-outside, opening a different menu, …), so this is the one
  // place that can defer to closeHistoryPanel's own unregister when it was open.
  //
  // Removes closeHistoryPanel's entry BY IDENTITY rather than unregistering the top of
  // carddock.js's cancel stack: a later overlay (e.g. an in-transcript image's lightbox,
  // registered during the click's target phase) can already be on top by the time this
  // listener runs in the bubble phase, with history's own entry stranded underneath it —
  // a bare unregister here would pop that NEWER overlay instead and tell Java the wrong
  // thing closed, while leaving history's dead entry buried in the stack to consume a
  // future dismiss-key press for nothing. Passing the fn explicitly finds and removes
  // history's entry specifically, wherever it currently sits.
  const hist = document.getElementById('history-panel');
  const histWasOpen = hist && hist.classList.contains('open');
  document.querySelectorAll('.menu.open').forEach(m => m.classList.remove('open'));
  document.querySelectorAll('.tbtn.active-tmp').forEach(b=>b.classList.remove('active-tmp'));
  // per-message badges are pinned visible while their menu is up — unpin them
  document.querySelectorAll('.msg-actions.open').forEach(w => w.classList.remove('open'));
  openMenuEl = null; openAnchor = null;
  // The command menu opened by typing / is not tracked by openMenuEl; it goes with the rest.
  if (typeof slashState !== 'undefined' && slashState.open) { slashState.open = false; cmdMenu.typed = false; }
  document.getElementById('actions-menu').classList.remove('typed');
  if (histWasOpen) unregisterOverlayCancel(closeHistoryPanel);
}

/* Position a menu relative to its trigger button, so it stays glued to that element
   (in X and Y) when the view is resized — its reference is the element behind it.
   Below-group opens under the button; everything else opens above. Right-group aligns
   its right edge to the button; everything else aligns its left edge. Then clamped. */
function positionMenu(menu, anchor) {
  if (!menu || !anchor) return;
  // Sized to the actual visible composer BOX (#input-wrap, the bordered element itself) —
  // NOT #composer, which is a full-width outer container with its own 14px padding that
  // #input-wrap sits inset within (and caps at max-width:700px besides), so #composer's
  // rect is a different, larger box than what's actually on screen as "the composer".
  // Inset by 10px on each side (matching #input-wrap/#composer-bar's own 10px horizontal
  // padding, not an arbitrary gap) so this menu's border doesn't sit right on top of it.
  // max-height is set from the actual space above the composer, not a fixed/viewport-wide
  // guess. Anchored via `bottom`, NOT a `top` computed from offsetHeight: a `top` frozen at
  // open time goes stale the moment content height changes afterward (e.g. #actions-menu's
  // own filter box narrowing the Slash Commands list) — the box would then shrink from a
  // fixed top edge, leaving its bottom drifting away from the composer instead of staying
  // glued to it. `bottom` has no such problem: with `top`/`height` both left auto, the box
  // just grows/shrinks upward from that fixed anchor on its own, no repositioning needed.
  if (menu.id === 'actions-menu' || menu.id === 'model-menu') {
    const c = document.getElementById('input-wrap').getBoundingClientRect();
    const appBottom = document.getElementById('app').getBoundingClientRect().bottom;
    menu.style.width = (c.width - 20) + 'px';
    // Clamped like every other menu below, so a left edge can never run it off the right side.
    const mw = menu.offsetWidth;
    menu.style.left = Math.max(8, Math.min(c.left + 10, window.innerWidth - mw - 8)) + 'px';
    // One height for both: the room above the composer, capped at 400px — on a tall window
    // the space-based cap alone let a menu stretch to fill nearly the whole height, which
    // reads as sprawling rather than a normal dropdown. Past it the menu's .menu-scroll
    // child scrolls (panels.css); the filter box and the effort row stay where they are.
    const spaceAbove = c.top - 16;
    menu.style.maxHeight = Math.min(spaceAbove, 400) + 'px';
    menu.style.bottom = (appBottom - c.top + 6) + 'px';
    return;
  }
  const r = anchor.getBoundingClientRect();
  const mw = menu.offsetWidth, mh = menu.offsetHeight;
  const below = (menu.id === 'history-panel' || menu.id === 'msg-menu');
  const right = (menu.id === 'modes-menu' || menu.id === 'history-panel' || menu.id === 'msg-menu');
  let left = right ? (r.right - mw) : r.left;
  let top  = below ? (r.bottom + 6) : (r.top - mh - 6);
  left = Math.max(8, Math.min(left, window.innerWidth - mw - 8));
  top  = Math.max(8, Math.min(top, Math.max(8, window.innerHeight - mh - 8)));
  menu.style.left = left + 'px'; menu.style.top = top + 'px';
}

function toggleMenu(id, anchor) {
  const menu = document.getElementById(id);
  const wasOpen = menu.classList.contains('open');
  closeMenus();
  if (wasOpen) return;
  // Reset any leftover filter text from last time this menu was open, and rebuild the
  // (unfiltered) list to match — otherwise reopening shows whatever narrowed subset was
  // left on screen when it was last closed.
  let focusFilter = null;
  if (id === 'actions-menu') {
    const filterInput = document.getElementById('actions-slash-filter');
    if (filterInput) filterInput.value = '';
    if (typeof filterActionsSlash === 'function') filterActionsSlash('');
    if (typeof updateMenuVersionFooter === 'function') updateMenuVersionFooter();
    focusFilter = filterInput;
  }
  // The preference can change while Eclipse is running (ClaudePreferencePage applies it
  // live), so re-check on every open rather than only once at page load.
  if (id === 'modes-menu' && typeof applyBypassModeVisibility === 'function') applyBypassModeVisibility();
  if (id === 'modes-menu' && typeof applyModeLimits === 'function') applyModeLimits();
  menu.classList.add('open');
  positionMenu(menu, anchor);
  openMenuEl = menu; openAnchor = anchor;
  if (focusFilter) focusFilter.focus();   // interactable immediately, no click needed first
}

/* Drops a menu from the page's top-right corner rather than gluing it to an in-page
   button — for a trigger that lives OUTSIDE the webview entirely (a native Eclipse
   toolbar Action has no DOM element of its own to hand positionMenu/getBoundingClientRect).
   The Eclipse view toolbar sits directly above the browser viewport with its actions
   right-aligned, so pinning to the page's own top edge (see the `top` calculation
   below) is the closest approximation to "under those buttons" available without Java
   pushing the toolbar's actual screen coordinates across the bridge — not true
   anchoring, just a fixed spot that reads as coming from up there.
   No openAnchor is set (there's nothing to re-anchor to) — clampOpenMenu re-runs THIS
   instead, keyed off the data-fixed-top marker set below. */
function positionMenuFixed(menu, rightGap) {
  if (!menu) return;
  const mw = menu.offsetWidth;
  const gap = rightGap != null ? rightGap : 8;
  const left = Math.max(8, window.innerWidth - mw - gap);
  // The very top edge of the page, NOT the top of #toolbar or any other in-page row.
  // The button that opens this is in Eclipse's own view toolbar, ABOVE the entire
  // webview, so the panel should read as hanging straight off it. Anchoring to a row
  // inside the page instead started the panel below whichever chrome rows happened to
  // be visible (#supertab-row, #cwd-row) — moving it for reasons that have nothing to
  // do with where its button is. As an overlay it just covers those rows, and
  // #update-banner along with them, which is why the banner needs no special case here.
  // The reset in tokens.css zeroes the body margin, so #app (this menu's offset parent)
  // starts at the viewport's own origin and 0 really is the top edge.
  // Remembered so clampOpenMenu can re-run this on resize rather than falling into its
  // generic anchorless clamp, whose 8px minimum would nudge the panel back down.
  menu.dataset.fixedTop = String(gap);
  menu.style.left = left + 'px'; menu.style.top = '0px';
}

// Disable the browser right-click context menu (no "Inspect element" in the plugin).
document.addEventListener('contextmenu', (e) => e.preventDefault());

// Block page zoom — the WebView2 zooms on Ctrl+wheel and Ctrl+[+/-/0], which must not
// happen in the panel. wheel is passive by default, so register non-passive to preventDefault.
window.addEventListener('wheel', (e) => { if (e.ctrlKey) e.preventDefault(); }, { passive: false });
window.addEventListener('keydown', (e) => {
  if ((e.ctrlKey || e.metaKey) && ['+', '-', '=', '0'].includes(e.key)) e.preventDefault();
}, true);

/* Links (markdown output, cards, the account panel) must NEVER navigate this page:
   the webview IS the conversation, and there's no back button to return to it.
   Hand every http(s) link to Java, which opens it in the system browser. Capture
   phase + closest() so it fires before anything else and works when the click lands
   on a child node; auxclick covers middle-click. `target` is ignored on purpose so
   target="_blank" anchors route the same way. */
function openLinkExternally(e) {
  const a = e.target.closest && e.target.closest('a[href]');
  if (!a) return;
  const href = a.getAttribute('href') || '';
  e.preventDefault();   // not stopPropagation: menus still need to see the click and close
  if (/^https?:\/\//i.test(href) && window._openExternal) _openExternal(href);
  else if (href.length > 1 && href[0] === '#') {   // a heading, footnote or table-of-contents link: within the same message
    const root = a.closest('.a-body');
    const id = decodeURIComponent(href.slice(1));
    const target = root && Array.from(root.querySelectorAll('[id]')).find(el => el.id === id);
    if (target) target.scrollIntoView({ block: 'start' });
  }
}
document.addEventListener('click', openLinkExternally, true);
document.addEventListener('auxclick', (e) => { if (e.button === 1) openLinkExternally(e); }, true);

/* Where the pointer gesture in progress STARTED. A click event's target is the nearest
   common ancestor of its mousedown and its mouseup, so a drag that begins inside an open
   menu and ends outside it reports a target OUTSIDE the menu — indistinguishable, to the
   close-on-click-outside rule below, from a real click outside. That is what closed the
   whole history panel when you pressed inside its rename field and drag-selected past the
   field's edge before releasing.
   Capture phase, so it is recorded before anything can stopPropagation() it — the history
   rename input does exactly that on mousedown (see startHistoryRename). */
let gestureStartTarget = null, gestureStartClosed = 0;
document.addEventListener('mousedown', (e) => { gestureStartTarget = e.target; gestureStartClosed = menusClosed; }, true);

document.addEventListener('click', (e) => {
  // Consumed here, so a later click carrying no mousedown of its own (a keyboard-activated
  // button, say) can't inherit this gesture's origin and suppress a close it should do.
  const startedAt = gestureStartTarget;
  gestureStartTarget = null;
  // A gesture that STARTED inside the open menu is not a click outside it, however far the
  // pointer travelled before release. A press that starts outside still closes as always,
  // so genuine click-outside-to-dismiss is untouched.
  const startedInsideMenu = openMenuEl && startedAt && openMenuEl.contains(startedAt);
  // Nor is it a click outside a menu this same gesture OPENED. A command picked from a
  // list can open one part-way through the gesture (/model the chooser, /resume the history
  // panel): on mousedown from the inline "/" menu, in the row's own click from the actions
  // menu. The click that ends the gesture is outside the new menu by construction, and shut
  // it the moment it appeared. Every opener runs closeMenus() first, so a menu that is open
  // now, with closeMenus() having run since the press, is one this gesture put there.
  // e.detail is 0 for a click with no press of its own, which has no gesture to speak of
  // and must not borrow the last one's count.
  const openedByThisGesture = openMenuEl && e.detail > 0 && menusClosed !== gestureStartClosed;
  // #history-btn is gone (moved to the native toolbar, see openHistoryFromToolbar in
  // history.js) — its trigger is now outside the page entirely, so there's no in-page
  // button click for this listener to exempt; nothing else changes here.
  if (openMenuEl && !startedInsideMenu && !openedByThisGesture && !openMenuEl.contains(e.target) &&
      !e.target.closest('#plus-btn,#slash-btn,#modes-btn')) closeMenus();
  // The slash menu isn't tracked by openMenuEl — close it on any click outside it,
  // the input, or the slash button.
  if (slashState.open && !e.target.closest('#actions-menu,#input,#slash-btn')) closeSlash();
});

// Escape closes whichever .menu is open (history panel, modes/actions/plus menus, …) —
// these only had click-outside to dismiss them before, unlike every CARD/dialog in the
// app (cards.js, advisor.js, rewind.js, models.js, images.js, tabs.js), which each
// already handle Escape themselves via their own document-level capture-phase listener.
// No target/field check needed: none of the inputs living inside these menus (e.g.
// #hist-search) have their own Escape handling to preserve, so closing the menu out
// from under a focused search box is exactly the wanted behavior, not a conflict.
//
// Bails when activeCardCancel (carddock.js) is set — a card/overlay is up. This is
// NOT just about listener ordering: e.preventDefault() (what every card's own Escape
// handler calls) does not stop propagation or other listeners, only stopPropagation
// does, and no card ever calls that. So without this check, Escape meant to dismiss a
// card that happened to appear while a menu was ALSO left open (the two systems don't
// coordinate — a background tab's approval card can appear at any time, regardless of
// what the foreground tab has open) would incorrectly close the menu too, alongside
// whatever the card's own handler does.
document.addEventListener('keydown', (e) => {
  if (e.key === 'Escape' && openMenuEl && !activeCardCancel) { e.preventDefault(); closeMenus(); }
});

// Re-pin the open menu/panel so it stays on-screen — snaps its right edge near the
// viewport edge, only sliding left (and letting the far side clip) once the viewport
// is narrower than the menu itself. Used on resize AND after async content changes
// the menu's width (e.g. history "Loading…" → the real list).
function clampOpenMenu() {
  if (!openMenuEl || !openMenuEl.classList.contains('open')) return;
  // Re-anchor to the trigger element so the menu tracks it (X and Y) as the view resizes.
  if (openAnchor && document.body.contains(openAnchor)) { positionMenu(openMenuEl, openAnchor); return; }
  // Placed by positionMenuFixed (a native-toolbar trigger, so no in-page anchor exists):
  // re-run it, which re-right-aligns for the new width AND keeps the panel on the top
  // edge — the generic clamp below would push it down to its 8px minimum instead.
  if (openMenuEl.dataset.fixedTop !== undefined) {
    positionMenuFixed(openMenuEl, parseFloat(openMenuEl.dataset.fixedTop));
    return;
  }
  // Anchorless popups (e.g. the inline / autocomplete): just keep them on-screen.
  const m = openMenuEl, mw = m.offsetWidth, mh = m.offsetHeight;
  const left = Math.max(8, Math.min(parseFloat(m.style.left) || 0, window.innerWidth - mw - 8));
  const top = Math.max(8, Math.min(parseFloat(m.style.top) || 0, Math.max(8, window.innerHeight - mh - 8)));
  m.style.left = left + 'px';
  m.style.top = top + 'px';
}
window.addEventListener('resize', clampOpenMenu);

/* Tab strips: vertical mouse-wheel scrolls horizontally, and the scrollbar thumb is
   shown only while hovering or actively scrolling (then auto-hides). Applied to both
   rows — the root row scrolls the same way and shares the same CSS. */
['tabs', 'supertabs'].forEach(function (stripId) {
  const tabsEl = document.getElementById(stripId);
  if (!tabsEl) return;
  let sbTimer = null;
  function flashScrollbar() {
    tabsEl.classList.add('sb-show');
    clearTimeout(sbTimer);
    sbTimer = setTimeout(() => { if (!tabsEl.matches(':hover')) tabsEl.classList.remove('sb-show'); }, 900);
  }
  tabsEl.addEventListener('mouseenter', () => { clearTimeout(sbTimer); tabsEl.classList.add('sb-show'); });
  tabsEl.addEventListener('mouseleave', () => { clearTimeout(sbTimer); tabsEl.classList.remove('sb-show'); });
  tabsEl.addEventListener('wheel', (e) => {
    if (e.deltaY === 0) return;
    tabsEl.scrollLeft += e.deltaY;   // translate vertical wheel to horizontal scroll
    e.preventDefault();
    flashScrollbar();
  }, { passive: false });
  tabsEl.addEventListener('scroll', flashScrollbar);
});

/* textarea auto-grow + focus border + send/stop + Enter-to-send */
const input = document.getElementById('input');
const wrap = document.getElementById('input-wrap');
const send = document.getElementById('send');

input.addEventListener('focus', () => wrap.classList.remove('blur'));
input.addEventListener('blur',  () => wrap.classList.add('blur'));
/* Runs `fn`, which measures a textarea by letting it collapse to its natural height, with the
   box around it held at its current height. The collapse would otherwise reach the transcript
   above: its view grows for that moment, the browser pulls the scroll position up to fit, and
   when the box is back at the height it had (a draft already past its cap) nothing tells the
   view to follow, which leaves it short of the bottom. */
function measuringTextarea(el, fn) {
  const box = el.parentElement;
  box.style.minHeight = box.offsetHeight + 'px';
  try { fn(); } finally { box.style.minHeight = ''; }
}
input.addEventListener('input', () => {
  if (!recallingPrompt) { const t = activeTab(); if (t) t.histIdx = -1; }   // typing leaves the Up/Down cycle
  measuringTextarea(input, () => {
    input.style.height = 'auto';
    input.style.height = Math.min(input.scrollHeight, 160) + 'px';
  });
  const hasImgs = typeof hasPendingImages === 'function' && hasPendingImages();
  send.classList.toggle('disabled', input.value.trim() === '' && !hasImgs && !activeStreaming());
  updateSlashMenu();
  if (typeof updateMentionMenu === 'function') updateMentionMenu();
});
/* macOS: an arrow key the caret can't act on inserts U+1D (ASCII GROUP SEPARATOR)
   into the composer, which renders as a box. On the Mac the SWT Browser is WebKit
   under Cocoa: a key WebKit reports as unhandled falls back to AppKit's insertText:
   with the raw NSEvent character, and the arrows carry a control character rather
   than nothing. It only shows at the boundaries (Right at the end of the text, Left
   at the start) because anywhere else the caret really moves and the key is consumed.
   Windows goes through WebView2 and Linux through WebKitGTK, where the arrows carry
   no character at all, so this is inert on both -- the guard is keyed to the arrow
   keydown that precedes the insert, not to the platform.

   Gated on that preceding arrow keydown rather than filtering the range outright, so
   a PASTE containing a control character is left alone everywhere. beforeinput is
   cancelable, so the character never lands -- no insert-then-delete, no flicker, no
   caret to restore. Verified against a real macOS repro: keydown(ArrowRight) ->
   textInput -> beforeinput{inputType:"insertText",data:"\u001d"} -> input. */
let arrowGuard = false;

input.addEventListener('beforeinput', (e) => {
  if (!arrowGuard) return;
  arrowGuard = false;   // one insert per arrow press; never spans keys
  if (e.inputType !== 'insertText' || !e.data) return;
  // C0/C1 controls only. Printable text an arrow key could legitimately produce
  // (it shouldn't produce any) is deliberately left untouched.
  if (/^[\u0000-\u001F\u007F-\u009F]+$/.test(e.data)) e.preventDefault();
});

/* A key bound to one of Eclipse's org.eclipse.ui.edit.* commands (issue #97): on GTK,
   the dispatcher consuming the keystroke (doit=false) doesn't stop WebKit from ALSO
   inserting it as text once the key carries a plain, unmodified character -- an Emacs
   Ctrl+X H both selects all AND types "h" into the composer.

   The natural fix would be to arm a guard before running the command and have it
   preventDefault() the stray beforeinput. That does NOT work: browser.execute() on
   WebKitGTK queues the injected script behind the page's own pending key processing,
   so the arm call lands in the page strictly AFTER the stray keydown/beforeinput for
   that same keystroke has already run and inserted the character (confirmed against a
   live GTK build -- the arm log line comes after the insert's beforeinput line, not
   before). There is no preventing an insert that already happened by the time we're
   able to say anything about it.

   So this undoes it instead. Every single-character insertText beforeinput on the
   composer is recorded (character + position); when the command's own arm call
   arrives afterward carrying the SAME character, the just-inserted character at that
   recorded position is deleted. Both the record and the arm are one-shot and scoped
   to the exact character, so ordinary typing (no arm ever follows it) and an edit
   command that inserts nothing (e.g. Delete, which never arms -- see
   activateEditHandler) are both untouched. execCommand('delete') is used rather than
   setRangeText so the removal stays on the textarea's native undo stack, same as
   ccDeleteSelection.

   Arming (and therefore undoing) is refused unless the composer already has focus.
   selectAll works on the transcript too when the composer isn't focused (see
   ccSelectAll/ccField), and a stray GTK insert can only ever land in whatever field
   the keystroke's own focus was in -- so an edit op that ran against the transcript
   never gets a beforeinput on #input to record, and there is nothing here to undo. */
let ccLastInsert = null;   // { code, at, pos, replaced } -- pos is the caret position right
                           // after the insert; replaced is whatever selection the insert
                           // overwrote (usually "", but not when the stray keystroke lands
                           // while a chord's own selectAll has something selected already --
                           // see below).
input.addEventListener('beforeinput', (e) => {
  if (e.inputType === 'insertText' && e.data && e.data.length === 1) {
    ccLastInsert = {
      code: e.data.codePointAt(0), at: Date.now(),
      pos: input.selectionStart + 1,
      replaced: input.value.slice(input.selectionStart, input.selectionEnd),
    };
  }
});
window.__ccArmKeyGuard = (code) => {
  if (document.activeElement !== input) return;
  const ins = ccLastInsert;
  ccLastInsert = null;   // one-shot regardless of match
  if (!ins || ins.code !== code || Date.now() - ins.at > 500) return;
  const pos = Math.min(ins.pos, input.value.length);
  input.focus();
  input.setSelectionRange(pos - 1, pos);
  // Undoing this insert means putting back whatever it overwrote -- usually nothing, but
  // a chord repeated right after its own selectAll (Ctrl+X H, Ctrl+X H) has that command's
  // selection still live when the second H's stray insert lands, and REPLACES it. Deleting
  // the "h" alone would not bring the replaced text back; insertText with the saved
  // replacement does, and re-selecting it after matches what the user actually had before
  // op.run() (queued right after this call) reads the selection for copy/cut.
  let ok;
  if (ins.replaced) {
    ok = document.execCommand('insertText', false, ins.replaced);
    if (ok) input.setSelectionRange(pos - 1, pos - 1 + ins.replaced.length);
  } else {
    ok = document.execCommand('delete');
  }
  if (!ok) {
    input.setRangeText(ins.replaced, pos - 1, pos, 'start');
    input.setSelectionRange(pos - 1, pos - 1 + ins.replaced.length);
    input.dispatchEvent(new Event('input', { bubbles: true }));
  }
};

/* Up/Down in the composer cycle through the prompts sent in this conversation, newest
   first, like a shell. The prompts are read back from the active tab's own bubbles
   (addUserMessage keeps each one's raw text), so a conversation reopened from history
   cycles too. t.histIdx is how far back we are (-1 = not cycling); the draft being typed
   is parked in t.histDraft and comes back when Down passes the newest prompt. */
let recallingPrompt = false;
function sentPrompts(t) {
  return Array.from(t.pane.querySelectorAll('.user-msg')).map(b => b._rawText).filter(Boolean);
}
function setComposerText(text) {
  recallingPrompt = true;   // the input event this raises must not end the cycle
  input.value = text;
  input.dispatchEvent(new Event('input', { bubbles: true }));
  recallingPrompt = false;
  closeSlash();   // a recalled "/compact" must not open the menu and claim the next arrow
  if (typeof closeMention === 'function') closeMention();
  input.setSelectionRange(input.value.length, input.value.length);
}
/* Returns true when the key was a recall step (and so is consumed). The caret rules keep
   plain editing intact: Up only starts a cycle from the very start of the text, and
   inside a multi-line prompt Up/Down still move between its lines first. */
function handlePromptRecall(e) {
  if (e.shiftKey || e.ctrlKey || e.altKey || e.metaKey) return false;
  if (e.key !== 'ArrowUp' && e.key !== 'ArrowDown') return false;
  const t = activeTab(); if (!t) return false;
  if (input.selectionStart !== input.selectionEnd) return false;
  const pos = input.selectionStart, cycling = t.histIdx >= 0;
  const prompts = sentPrompts(t);
  if (e.key === 'ArrowUp') {
    if (cycling ? input.value.slice(0, pos).includes('\n') : pos !== 0) return false;
    if ((cycling ? t.histIdx : -1) + 1 >= prompts.length) return false;
    if (!cycling) { t.histDraft = input.value; t.histIdx = -1; }
    t.histIdx++;
    setComposerText(prompts[prompts.length - 1 - t.histIdx]);
    return true;
  }
  if (!cycling || input.value.slice(pos).includes('\n')) return false;
  t.histIdx--;
  setComposerText(t.histIdx < 0 ? (t.histDraft || '') : prompts[prompts.length - 1 - t.histIdx]);
  return true;
}

input.addEventListener('keydown', (e) => {
  // Set before the slash menu gets a look in: it claims Up/Down but never the
  // horizontal arrows, so a guard set here is always the one this keypress needs.
  arrowGuard = (e.key === 'ArrowLeft' || e.key === 'ArrowRight'
             || e.key === 'ArrowUp'   || e.key === 'ArrowDown');
  if (typeof mentionState !== 'undefined' && mentionState.open && handleMentionKey(e)) return;
  if (slashState.open && handleSlashKey(e)) return;
  if (handlePromptRecall(e)) { e.preventDefault(); return; }
  // Enter always sends: mid-stream it QUEUES the message (VSCode behavior —
  // claude answers queued messages in succession over the persistent process).
  if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); doSend(); }
  // Not when this same press has just closed a card (carddock.js escPress): the composer
  // keeps the focus under a card, so the card's Esc reached it too and stopped the turn.
  else if (e.key === 'Escape' && activeStreaming() && !escPress.dismissed) { e.preventDefault(); doCancel(); }
});

send.addEventListener('click', () => { if (activeStreaming()) doCancel(); else doSend(); });

/* Sets streaming state for the render-target tab (rtab); the composer only
   changes if that tab is the active one. */
function setStreaming(v) {
  const t = rtab || activeTab();
  if (t) t.streaming = v;
  if (!v && t) t.queuedSends = 0;   // a turn over takes what was waiting for it (stream.js, noteQueuedSend)
  // Turn over → the gerund goes with it. The callers all hide it themselves; doing
  // it here too means no future turn-ending path can forget to.
  if (!v && typeof stopWorkingFor === 'function') stopWorkingFor(t);
  syncComposer();
  if (typeof renderAutoWindow === 'function') renderAutoWindow();  // the autocompact offer waits for the turn
  if (typeof updateCachePill === 'function') updateCachePill();   // a turn under way is using the cache
  // What was waiting for the turn to end (/copy typed while Claude was replying).
  if (!v && t && t.afterTurn) {
    const waiting = t.afterTurn; t.afterTurn = null;
    waiting.forEach(run => { try { run(); } catch (e) {} });
  }
}

// Was navigator.clipboard-only (silently did nothing wherever that API isn't available)
// and, separately, never actually called from anywhere — see chat.js's copyToClipboard
// for the tool IN/OUT and diff copy buttons, which this now delegates to for the same
// native-clipboard-bridge-first behavior, kept here as the entry point for any future
// copy affordance on a plain markdown code fence (.code-block from renderMarkdown).
function copyBlock(el) {
  const block = el.closest('.code-block');
  if (!block) return;
  const text = block.querySelector('pre').innerText;
  copyToClipboard(el, text);
}

const messagesEl = document.getElementById('messages');

