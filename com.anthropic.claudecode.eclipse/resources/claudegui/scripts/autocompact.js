/* ===================== "Autocompact now defaults to …" =====================
   The CLI's offer to compact sooner, as the extension shows it above the message box. The
   words, the sizes and whether to offer it at all are the CLI's: get_context_usage carries an
   `autoWindowAnnouncement` {title, body, modelName, keepLabel, hasSavedSize} when it has one.
   It is read after a turn while the compaction point is stale (a new tab, a model change, a
   compaction), offered once per conversation, and only while nothing is running. A button
   sends the CLI's own `/autocompact` with its choice, as a message; when the offer no longer
   matches what the CLI says now, nothing is sent and the banner says so. */

const AUTOCOMPACT_REFUSED = 'Nothing was saved. Use /autocompact to set a size.';

/** What an offer is about: the model and the window it was made for. */
function autoWindowKey(u) {
  return (u && u.model) + ' ' + ((u && u.loadRaise && u.loadRaise.fromWindow) || (u && u.rawMaxTokens));
}

/** After a turn: read the compaction point again if it is stale, and keep any offer. */
function readCompactPoint(t) {
  if (!t || t.compactPointFresh || t.cancelled || typeof cliAsk !== 'function') return;
  t.compactPointFresh = true;
  cliAsk(t, 'get_context_usage').then((u) => {
    const offer = u && u.autoWindowAnnouncement;
    if (offer && t.announcedFor === undefined) {
      t.announcedFor = autoWindowKey(u);
      t.autoWindowOffer = offer;
      t.autoWindowState = undefined;
      renderAutoWindow();
    }
  }, () => { t.compactPointFresh = false; });
}

/** The compaction point moves with the model and with every compaction. */
function compactPointMoved(t) { if (t) t.compactPointFresh = false; }

function renderAutoWindow() {
  const el = document.getElementById('autowindow-banner');
  if (!el) return;
  const t = activeTab();
  const offer = t && t.autoWindowOffer;
  const refused = t && t.autoWindowState === 'refused';
  if (!t || (!offer && !refused) || (t.streaming && !refused)) { el.hidden = true; return; }
  el.textContent = '';
  const icon = document.createElement('span'); icon.className = 'aw-ic'; icon.innerHTML = ICONS.INFO || '';
  const box = document.createElement('div'); box.className = 'aw-card';
  const x = document.createElement('span'); x.className = 'aw-x'; x.setAttribute('role', 'button');
  x.title = 'Close'; x.innerHTML = ICONS.X;
  x.onclick = () => closeAutoWindow(t);
  if (refused) {
    el.dataset.color = 'warning';
    const msg = document.createElement('span'); msg.className = 'aw-body'; msg.textContent = AUTOCOMPACT_REFUSED;
    box.appendChild(msg);
  } else {
    delete el.dataset.color;
    const title = document.createElement('span'); title.className = 'aw-title'; title.textContent = offer.title || '';
    const body = document.createElement('span'); body.className = 'aw-body'; body.textContent = offer.body || '';
    const acts = document.createElement('div'); acts.className = 'aw-actions';
    [['auto all', 'Apply (all models)'], ['auto model', 'Apply (' + (offer.modelName || '') + ' only)'], ['keep all', offer.keepLabel || '']]
      .forEach(([choice, label], i) => {
        const b = document.createElement('button'); b.type = 'button';
        b.className = 'aw-btn' + (i === 0 ? ' primary' : '');
        b.textContent = t.autoWindowState === choice ? 'Saving…' : label;
        b.disabled = t.autoWindowState !== undefined;
        b.onclick = () => answerAutoWindow(t, choice);
        acts.appendChild(b);
      });
    box.appendChild(title); box.appendChild(body); box.appendChild(acts);
  }
  el.appendChild(icon); el.appendChild(box); el.appendChild(x);
  el.hidden = false;
}

function closeAutoWindow(t) {
  t.autoWindowOffer = undefined;
  t.autoWindowState = undefined;
  renderAutoWindow();
  if (typeof input !== 'undefined' && input) input.focus();
}

/** A button: check the offer still stands, then send `/autocompact <choice>`. */
function answerAutoWindow(t, choice) {
  if (t.autoWindowState !== undefined) return;
  t.autoWindowState = choice;
  renderAutoWindow();
  const asked = t.autoWindowOffer;
  cliAsk(t, 'get_context_usage').then((u) => {
    const now = u && u.autoWindowAnnouncement;
    const stands = !t.streaming && u && t.announcedFor === autoWindowKey(u)
      && !(asked && asked.hasSavedSize && choice !== 'auto all'
           && !(now && now.hasSavedSize && now.keepLabel === asked.keepLabel));
    if (!stands) { t.autoWindowState = 'refused'; t.autoWindowOffer = undefined; renderAutoWindow(); return; }
    t.autoWindowOffer = undefined;
    t.autoWindowState = undefined;
    renderAutoWindow();
    if (t === activeTab()) sendSlashToCli('/autocompact ' + choice);
  }, () => { t.autoWindowState = 'refused'; t.autoWindowOffer = undefined; renderAutoWindow(); });
}
