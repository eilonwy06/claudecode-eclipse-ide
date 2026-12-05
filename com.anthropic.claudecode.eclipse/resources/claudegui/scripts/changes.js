/* ===================== What this conversation has changed =====================
   The "+12 −3" button in the toolbar, as the extension's panel header has it: how many lines
   the conversation has added and removed across the files in its folder, counted by Java
   (SessionChanges.java) from the first copy the CLI kept of each file against what is on disk
   now. Hidden while nothing differs. A click opens the Claude Changes view with every file's
   diff. The count is asked for when a tab comes to the front, when a tool call ends and when a
   turn ends; Java also counts again when files in the workspace change. */

const CHANGES_NOTE = 'Leaves out files changed only by shell commands, and may miss others.';
let changesTimer = null;
/** The button's narrow-view face: a rounded square with a ± in it, like the Session changes view's icon. */
const CHANGES_ICON = '<svg width="16" height="16" viewBox="0 0 16 16" fill="none" stroke="currentColor"'
  + ' stroke-width="1.2" stroke-linecap="round" aria-hidden="true"><rect x="2.5" y="2.5" width="11" height="11" rx="2"/>'
  + '<path d="M6.2 6.4h3.6M8 4.6v3.6M6.2 11h3.6"/></svg>';

/** 850 -> "850", 1234 -> "1.2k", 18500 -> "19k" — the extension's own rounding. */
function changesCount(n) {
  return n >= 1000 ? Number((n / 1000).toFixed(n < 1e4 ? 1 : 0)) + 'k' : String(n);
}
function changesPlural(n, word) { return n + ' ' + word + (n === 1 ? '' : 's'); }

/** Asks Java to count the tab's changes again (a moment later, so a run of calls asks once).
 *  Only for the tab in front: the button shows that tab's count, Java follows the session it
 *  was last asked about, and a tab coming to the front asks for itself. */
function requestChanges(t) {
  t = t || activeTab();
  if (t !== activeTab()) return;
  // The button is the New Look's (look.css hides it otherwise), so nothing is counted for it then.
  if (typeof lookIsNew === 'function' && !lookIsNew()) return;
  clearTimeout(changesTimer);
  changesTimer = setTimeout(() => {
    if (!t || !t.sessionId || !window._sessionChanges) { renderChanges(); return; }
    try { window._sessionChanges(t.sessionId, rootPathOf(t)); } catch (e) {}
  }, 300);
}

/** Java's count for a session: {files, added, removed}. */
window.onSessionChanges = (sessionId, json) => {
  let c = null;
  try { c = JSON.parse(json); } catch (e) { return; }
  tabs.forEach(t => { if (t.sessionId === sessionId) t.changes = c; });
  renderChanges();
};

function renderChanges() {
  const btn = document.getElementById('changes-btn');
  if (!btn) return;
  const t = activeTab();
  const c = t && t.sessionId ? t.changes : null;
  if (!c || !c.files) { btn.hidden = true; return; }
  const files = changesPlural(c.files, 'file');
  const said = ['Review changes: ' + files,
    c.added > 0 ? c.added.toLocaleString('en-US') + ' ' + (c.added === 1 ? 'line' : 'lines') + ' added' : '',
    c.removed > 0 ? c.removed.toLocaleString('en-US') + ' ' + (c.removed === 1 ? 'line' : 'lines') + ' removed' : '']
    .filter(Boolean).join(', ');
  btn.title = said + '. ' + CHANGES_NOTE;
  btn.setAttribute('aria-label', said);
  btn.textContent = '';
  // Narrow views show the icon in place of the numbers, and the narrowest neither (layout.css).
  const icon = document.createElement('span'); icon.className = 'cb-icon'; icon.innerHTML = CHANGES_ICON;
  const stats = document.createElement('span'); stats.className = 'cb-stats';
  if (!c.added && !c.removed) stats.appendChild(document.createTextNode(files));
  if (c.added > 0) {
    const s = document.createElement('span'); s.className = 'cb-ins'; s.textContent = '+' + changesCount(c.added);
    stats.appendChild(s);
  }
  if (c.removed > 0) {
    const s = document.createElement('span'); s.className = 'cb-del'; s.textContent = '−' + changesCount(c.removed);
    stats.appendChild(s);
  }
  btn.appendChild(icon);
  btn.appendChild(stats);
  btn.hidden = false;
}

/** Opens the Claude Changes view on this conversation. */
function openChanges() {
  const t = activeTab();
  if (!t || !t.sessionId || !window._openSessionChanges) return;
  try { window._openSessionChanges(t.sessionId, rootPathOf(t), t.titled ? (t.title || '') : ''); } catch (e) {}
}
