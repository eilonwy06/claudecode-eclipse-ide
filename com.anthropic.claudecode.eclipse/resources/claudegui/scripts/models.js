/* models.js — Model chooser (dynamic /v1/models catalog), switch dividers, per-session
   prefs, thinking toggle, account window, actions-menu slash list builder. */

/* ---- model chooser (claude --model) ---- */
/* The account's models: Java pushes the curated /v1/models list (onAvailableModels). Until
   it does, or when it cannot be had, this built-in list stands in. */
let ACCOUNT_MODELS = [
  { id: '',           label: 'Default (recommended)', desc: 'Latest model · efficient for routine tasks' },
  { id: 'fable',      label: 'Fable',                 desc: 'Latest flagship model' },
  { id: 'opus',       label: 'Opus',                  desc: 'Most capable — best for complex tasks' },
  { id: 'sonnet',     label: 'Sonnet',                desc: 'Balanced capability and speed' },
  { id: 'sonnet[1m]', label: 'Sonnet (1M context)',   desc: '1M-token context · draws from usage credits' },
  { id: 'haiku',      label: 'Haiku',                 desc: 'Fastest for quick answers' }
];
/* The chooser's rows, which everything asking what models there are reads. Built by
   rebuildModels: the installed Claude Code's own list for the active tab's folder once it
   has given one, else the account's, with the plug-in's --model added either way. */
let MODELS = ACCOUNT_MODELS.map(m => Object.assign({}, m));
/* Java pushes the account's real, curated model list here. */
window.onAvailableModels = function(json) {
  let list;
  try { list = JSON.parse(json); } catch (e) { return; }
  if (!Array.isArray(list) || !list.length) return;
  ACCOUNT_MODELS = list;
  rebuildModels();
  // If the current selection vanished, fall back to Default (keep the tab in sync).
  // ALIASES ARE EXEMPT. This push is asynchronous (ClaudeGuiView#pushAvailableModels
  // fires it from the account fetch and again from the binary scan), so it routinely
  // lands AFTER a conversation has been restored from the sidecar. The sidecar stores
  // whatever the chooser held — often a bare alias ("opus"/"sonnet") — while the
  // account list can come back as full ids, and the old test then read the restored
  // alias as "vanished" and silently reset the conversation to Default.
  const ALIAS = /^(fable|opus|sonnet|haiku)(\[1m\])?$/;
  if (curModel && !MODELS.some(m => m.id === curModel)
      && !/^claude-/.test(curModel) && !ALIAS.test(curModel)) {
    curModel = ''; const t = activeTab(); if (t) t.model = '';
  }
  updateModelLabel();
  const menu = document.getElementById('model-menu');
  if (menu && menu.classList.contains('open')) renderModelList();
  if (typeof notifyStatusSelection === 'function') notifyStatusSelection();
};
let curModel = '';      // '' = Default
let customModel = '';
function initModelConfig() {
  try { const c = JSON.parse(window._modelConfig ? window._modelConfig() : '{}'); customModel = (c && c.customModel) || ''; } catch (e) {}
  // surface a --model from the plugin's preference args, selected by default
  if (customModel) curModel = customModel;
  rebuildModels();
  updateModelLabel();
}
/* Reliable async push of the configured --model (from prefs), sent by Java alongside
   the model list — a safety net in case the page-load _modelConfig() didn't land. The
   configured model IS the default here (matching the Claude Terminal), so adopt it for
   any tab that's still on the untouched account default. */
window.onCustomModel = function(id) {
  if (!id || customModel === id) return;
  customModel = id;
  rebuildModels();
  tabs.forEach(t => { if (t && !t.model) t.model = id; });
  if (!curModel) curModel = id;
  updateModelLabel();
  if (typeof notifyStatusSelection === 'function') notifyStatusSelection();
};
/* Builds MODELS. The installed Claude Code's list is the one VS Code's chooser shows: every
   model it offers, in its order, under its own names and descriptions — the aliases with
   the model each resolves to (resolvedModel), and older models by their full ids. It comes
   with what the folder offers (its `initialize` answer, kept per folder by cmdmenu.js), so
   it is the active tab's folder's, and rebuilt when that answer lands or the tab changes.
   Before it, the account's list stands in. Rows are copies, so applyCliModelLimits can
   rewrite them without touching the lists they came from. */
function rebuildModels() {
  const o = (typeof offersFor === 'function') ? offersFor(activeTab()) : null;
  const cli = (o && Array.isArray(o.models))
    ? o.models.filter(m => m && typeof m.value === 'string' && m.value) : [];
  MODELS = cli.length ? cli.map(cliModelRow) : ACCOUNT_MODELS.map(m => Object.assign({}, m));
  if (cli.length) keepOneMillionRow();
  // Models the settings rule out (availableModels, deniedModels) stay listed, unselectable,
  // after the ones that can be used: the CLI's own word on them.
  const ruledOut = (o && Array.isArray(o.unavailable_models))
    ? o.unavailable_models.filter(m => m && typeof m.value === 'string' && m.value) : [];
  ruledOut.forEach(m => {
    if (MODELS.some(x => x.id === m.value)) return;
    const row = cliModelRow(m);
    row.disabled = true;
    if (!m.description) row.desc = "Not available with your organization's settings";
    MODELS.push(row);
  });
  if (customModel && !MODELS.some(m => m.id === customModel))
    MODELS.splice(1, 0, { id: customModel, label: customModelLabel(customModel), desc: 'From your plugin settings' });
  applyCliModelLimits();
}
/* One of the CLI's models as a chooser row. `cli` marks it as the CLI's word on what it
   runs, which applyCliModelLimits leaves alone. An alias the account has a newer model for
   says so, as applyCliModelLimits says it of the account's list. */
function cliModelRow(m) {
  const id = m.value === 'default' ? '' : m.value;
  const row = { id: id, label: m.displayName || m.value, desc: m.description || '', cli: true,
                fullId: (id && typeof m.resolvedModel === 'string') ? m.resolvedModel : '' };
  const acct = (id && !/^claude-/.test(id)) ? ACCOUNT_MODELS.find(a => a.id === id) : null;
  if (acct && acct.fullId && row.fullId && normalizeModelId(acct.fullId) !== normalizeModelId(row.fullId)) {
    row.accountLatest = acct.fullId;
    row.desc = 'Newest ' + id.replace(/\[1m\]$/, '') + ' your Claude Code supports · update for '
             + prettyModelId(acct.fullId);
  }
  return row;
}
/* The CLI lists no 1M row for some accounts (a Pro one, 2026-10) while the account's list
   has one. That row is kept, after the CLI's Sonnet and under its name for the model the
   row runs, with the account row's description. */
function keepOneMillionRow() {
  if (MODELS.some(m => m.id === 'sonnet[1m]')) return;
  const acct = ACCOUNT_MODELS.find(a => a.id === 'sonnet[1m]');
  const i = MODELS.findIndex(m => m.id === 'sonnet');
  if (!acct || i < 0) return;
  const base = MODELS[i];
  MODELS.splice(i + 1, 0, { id: 'sonnet[1m]', label: base.label + ' (1M context)', desc: acct.desc,
                            fullId: base.fullId, cli: true });
}
function modelLabelFor(id) {
  // The account's list as well: a tab can hold a model the CLI's list has no row for.
  const m = MODELS.find(x => x.id === id) || ACCOUNT_MODELS.find(x => x.id === id);
  if (m) return m.label.replace(' (recommended)', '');
  // A resumed session may carry a full model id (e.g. claude-opus-4-8) with no
  // chooser entry — show it prettified rather than the raw id.
  if (id && /^claude-/.test(id)) return prettyModelId(id);
  return id || 'Default';
}
function prettyModelId(id) {
  const s = String(id).replace(/\[1m\]$/, '').replace(/^claude-/, '').replace(/-\d{8}$/, '');
  const p = s.split('-'); if (!p.length || !p[0]) return id;
  const fam = p[0].charAt(0).toUpperCase() + p[0].slice(1);
  return p.length > 1 ? fam + ' ' + p.slice(1).join('.') : fam;
}
/* The chooser's label for the model set in the plug-in's preferences. prettyModelId drops
   a [1m] suffix, which would leave a 1M-context model reading like the plain one, so it is
   said here the way the catalog's own 1M entry says it. */
function customModelLabel(id) {
  return prettyModelId(id) + (isOneMillion(id) ? ' (1M context)' : '');
}
/** The folder's offers were heard (cmdmenu.js#offersChanged), and with them the CLI's
 *  model list: the rows are built again, and what shows a model drawn again. */
function folderModelsHeard() {
  rebuildModels();
  updateModelLabel();
  const menu = document.getElementById('model-menu');
  if (menu && menu.classList.contains('open')) renderModelList();
  if (typeof notifyStatusSelection === 'function') notifyStatusSelection();
}
/** The model shown for the tab in front: the one picked, or the one answering in its place when
    the CLI said the picked one could not be used (system/model_fallback, stream.js). */
function shownModelLabel() {
  const t = activeTab();
  return modelLabelFor(t && t.fallbackModel ? t.fallbackModel : curModel);
}
/** Another model answers for `t` until a model is picked again. */
function showFallbackModel(t, model) {
  if (!t) return;
  t.fallbackModel = model;
  if (t === activeTab()) { updateModelLabel(); notifyStatusSelection(); }
}
function updateModelLabel() {
  const el = document.getElementById('cur-model');
  if (el) el.textContent = '(' + shownModelLabel() + ')';
  if (typeof renderLookModelChip === 'function') renderLookModelChip();
  if (typeof ultracodeFollowsModel === 'function') ultracodeFollowsModel();
}
function openModelChooser(e) {
  if (e) e.stopPropagation();
  closeMenus();
  renderModelList();
  // The CLI's model list comes with the folder's offers (rebuildModels); a stale or
  // missing answer is asked for again, and the rows are rebuilt when it lands.
  if (typeof requestOffers === 'function') requestOffers(activeTab());
  // The rows themselves: when they are the built-in list, Java fetches the account's again.
  try { if (window._refreshModels) _refreshModels(); } catch (e) {}
  const menu = document.getElementById('model-menu');
  const anchor = document.getElementById('slash-btn');
  menu.classList.add('open');
  positionMenu(menu, anchor);
  openMenuEl = menu; openAnchor = anchor;
}
/** Whether the composer is on screen. The chooser hangs off it, so there is nowhere to put
 *  one while a card stands in for the composer, and the card is waiting on an answer of
 *  its own. */
function composerShowing() {
  const composer = document.getElementById('composer');
  return !!composer && composer.offsetParent !== null;
}
/** The status bar's model and effort text (ClaudeStatusBar, an SWT canvas under the page)
 *  was clicked: the same chooser "Switch model" and /model open, shut again by a second
 *  click. Nothing while a card stands in for the composer. */
window.toggleModelChooser = function() {
  const menu = document.getElementById('model-menu');
  if (menu && menu.classList.contains('open')) { closeMenus(); return; }
  if (!composerShowing()) return;
  openModelChooser();
};
function renderModelList() {
  const list = document.getElementById('model-list');
  list.innerHTML = '';
  MODELS.forEach(m => {
    const it = document.createElement('div');
    it.className = 'item' + (m.disabled ? ' disabled' : '');
    it.innerHTML = '<div class="m-txt"><span class="m-title"></span><span class="m-desc"></span></div>'
      + (m.id === curModel && !m.disabled ? '<span class="check">' + ICONS.CHECK + '</span>' : '');
    it.querySelector('.m-title').textContent = m.label;
    it.querySelector('.m-desc').textContent = m.desc;
    if (!m.disabled) it.onclick = () => selectModel(m.id);
    list.appendChild(it);
  });
}
/** @param {string} id @param {{noDivider?: boolean}} [opts] /model prints its own
 *  confirmation line, so it suppresses the divider rather than saying it twice. */
function selectModel(id, opts) {
  const prev = curModel;
  // Default is the one model choice that can still cost the conversation its process,
  // and with it the Remote Control session on the user's other devices. Java decides
  // whether that is the case here and answers on onDefaultModelConfirmed — always, so
  // this path is the same whether or not anything was asked.
  if (!id && prev && !(opts && opts.confirmed) && window._confirmDefaultModel) {
    const t0 = activeTab();
    if (t0) {
      closeMenus();
      try { _confirmDefaultModel(t0.id); } catch (e) { selectModel('', { confirmed: true }); }
      return;
    }
  }
  const t = activeTab(); if (t) t.fallbackModel = '';
  curModel = id; updateModelLabel(); closeMenus();
  if (t) t.model = id;
  // Another model compacts at another point: read it again after the next turn, and drop an
  // autocompact offer made for the old one (autocompact.js).
  if (t && id !== prev && typeof compactPointMoved === 'function') {
    compactPointMoved(t); t.autoWindowOffer = undefined; renderAutoWindow();
  }
  // Mark the switch in the transcript (VSCode behavior) — only mid-conversation.
  if (t && id !== prev && !(opts && opts.noDivider) && !t.pane.querySelector('.welcome')) {
    addModelSwitchDivider(id);
  }
  // A gated model may make the current effort/thinking pair illegal — correct it
  // here rather than blocking the switch (the user asked for this model).
  enforceThinkingGate();
  persistTabPrefs(t); notifyStatusSelection(); pushLaunchSettings(t);
}
/* "〰 <text> 〰" divider element: "Switched to <model>", and the day a run of timestamped
   messages begins on (chat.js, regroupDays). */
function makeWavyDivider(text) {
  const turn = document.createElement('div'); turn.className = 'turn';
  const d = document.createElement('div'); d.className = 'switch-divider';
  d.innerHTML = '<span class="sw-line"></span><span class="sw-text"></span><span class="sw-line"></span>';
  d.querySelector('.sw-text').textContent = text;
  turn.appendChild(d);
  return turn;
}
function makeSwitchDivider(name) { return makeWavyDivider('Switched to ' + name); }
/* Inserted live when the model changes mid-conversation (concrete id via fullId). */
function addModelSwitchDivider(id) {
  const pane = activeTab() ? activeTab().pane : messagesEl;
  if (!pane) return;
  const entry = MODELS.find(m => m.id === id);
  const name = (entry && entry.fullId) ? entry.fullId
             : (/^claude-/.test(id) ? id : modelLabelFor(id));
  pane.appendChild(makeSwitchDivider(name));
  scrollBottom();
}

/* The switch to the default model may go ahead — either nothing was at stake or the
   user said so at the dialog. The tab may have been switched away from in between, in
   which case it takes the choice without the chooser moving. */
window.onDefaultModelConfirmed = function (tabId) {
  const t = tabById(tabId);
  if (!t) return;
  if (t === activeTab()) { selectModel('', { confirmed: true }); return; }
  t.model = '';
  persistTabPrefs(t);
};

/* Java tells us the actual model a conversation ran on (resolves "Default").
   A tab with no explicit selection adopts it so the model persists across
   tab switches instead of snapping back to "Default". */
window.onResolvedModel = function(tabId, id) {
  if (!id) return;
  const t = tabById(tabId);
  if (!t) return;
  warnIfDowngraded(t, id);                // check BEFORE the early-out below
  if (t.model) return;                    // only fill in an unset (Default) tab
  t.model = id;
  if (t) t.fallbackModel = '';
  if (t === activeTab()) { curModel = id; updateModelLabel(); notifyStatusSelection(); }
};

/* A launch setting the live process now has, which is not necessarily the one this
   view last asked for: the same conversation is open on the phone and on claude.ai,
   and a model, effort or mode picked there changes the process this tab is talking to.
   Applied to the tab WITHOUT sending anything back — the process is already in this
   state, and answering it would fight whoever made the change. */
window.onSettingsChanged = function (tabId, json) {
  let d = null;
  try { d = JSON.parse(json || '{}'); } catch (e) { d = null; }
  if (!d) return;
  const t = tabById(tabId);
  if (!t) return;
  if (d.permMode && typeof adoptModeForTab === 'function') adoptModeForTab(t, d.permMode);
  // The CLI's answer to "did Ultracode take effect" (chat.rs, ultracode_in_effect). It
  // says yes to the switch either way, and leaves it off when the model cannot run it or
  // the user has dynamic workflows disabled: the switch then comes back off, here and in
  // the process, so that neither it nor the status bar says what is not so.
  if (d.ultracode === false && t.ultracode) {
    // Remembered against the model it was refused on, so its row is greyed from here on
    // instead of going on and coming back off each time (modelSupportsUltracode).
    t.ultracodeRefusedFor = (t === activeTab() ? curModel : t.model) || '';
    setUltracode(t, false);
  }
  if (d.model) {
    // The CLI names the concrete model; show it as the entry the chooser has, so an
    // alias stays an alias instead of turning into a bare id.
    const entry = MODELS.find(m => m.id && (m.id === d.model
      || (isOneMillion(m.id) === isOneMillion(d.model)
          && normalizeModelId(m.fullId || m.id) === normalizeModelId(d.model))));
    const id = entry ? entry.id : d.model;
    if (t.model !== id) {
      t.model = id;
      if (t) t.fallbackModel = '';
      if (t === activeTab()) { curModel = id; updateModelLabel(); notifyStatusSelection(); }
      persistTabPrefs(t);
    }
  }
  if (d.effort && typeof EFFORTS !== 'undefined') {
    const idx = EFFORTS.indexOf(d.effort);
    if (idx >= 0 && idx !== t.effortIdx) {
      // force: the pair is the CLI's own and already consistent — the thinking gate
      // must not rewrite it on the way in.
      if (t === activeTab() && typeof setEffort === 'function') setEffort(idx, { force: true });
      else t.effortIdx = idx;
    }
  }
};

/* Strip the "claude-" prefix, any -YYYYMMDD suffix and a trailing [1m] so
   claude-opus-4-5 and claude-opus-4-5-20251101 compare equal, and so does a 1M-context
   run (the CLI reports "claude-sonnet-5-5[1m]") against the catalog's plain id. */
function normalizeModelId(id) {
  return String(id || '').replace(/\[1m\]$/, '').replace(/^claude-/, '').replace(/-\d{8}$/, '');
}
/* normalizeModelId drops [1m], and the catalog's "sonnet" and "sonnet[1m]" share one
   fullId, so matching on it alone cannot tell them apart: a 1M run would land on the
   plain entry listed first. Callers that pick an ENTRY compare this flag as well. */
function isOneMillion(id) { return /\[1m\]$/.test(String(id || '')); }

/* ---- what the INSTALLED binary can actually run ----
   {opus:'claude-opus-4-8', …}, read from the model ids compiled into claude.exe
   and pushed by Java. The account list (/v1/models) says what you're entitled to;
   this says what the binary in front of you will really do with an alias. Only the
   families the scanner looks for are represented, so absence is only meaningful
   for those. */
const CLI_SCANNED_FAMILIES = ['fable', 'opus', 'sonnet', 'haiku'];
let cliModels = null;      // newest per family — drives the alias labels
let cliModelIds = null;    // EVERY id in the binary — validates a pinned --model

window.onCliModels = function(json) {
  let d;
  try { d = JSON.parse(json); } catch (e) { return; }
  if (!d) return;
  // Tolerate the older flat {family: id} shape: this panel's JS reloads on its
  // own, so it can be newer than the Java build feeding it.
  const latest = d.latest || d;
  if (!latest || !Object.keys(latest).length) return;   // scan failed → leave the chooser alone
  cliModels = latest;
  if (Array.isArray(d.all)) {
    cliModelIds = {};
    d.all.forEach(id => { cliModelIds[id] = 1; cliModelIds[normalizeModelId(id)] = 1; });
  }
  rebuildModels();
  updateModelLabel();
  const menu = document.getElementById('model-menu');
  if (menu && menu.classList.contains('open')) renderModelList();
  if (typeof notifyStatusSelection === 'function') notifyStatusSelection();
};

/* Rewrites each alias entry to the model the CLI will REALLY run. Your account
   may offer Opus 5 while the installed binary tops out at Opus 4.8 — the CLI
   resolves "opus" itself and silently gives you 4.8, so listing "Opus 5" is a
   promise the binary can't keep. Relabelling makes the chooser honest up front
   instead of surprising you mid-conversation. */
function applyCliModelLimits() {
  if (!cliModels) return;
  MODELS.forEach(m => {
    if (!m.id) return;                            // Default — the CLI's own pick
    if (m.cli) return;                            // the CLI's own row: it runs what it says
    if (/^claude-/.test(m.id)) {                  // a concrete id (pinned --model)
      // Nothing to relabel: you named one exact model. But the CLI won't
      // substitute for a model it doesn't have — it just fails on send — so flag
      // it here instead of after you've written a message.
      if (!pinSupported(m.id)) {
        m.disabled = true;
        m.desc = 'Not supported by your installed Claude Code';
      }
      return;
    }
    const family = m.id.replace(/\[1m\]$/, '');
    if (CLI_SCANNED_FAMILIES.indexOf(family) < 0) return;   // not scanned for → can't judge
    const supported = cliModels[family];
    if (!supported) {
      // The binary has never heard of this family; selecting it would just fail.
      m.disabled = true;
      m.desc = 'Not supported by your installed Claude Code';
      return;
    }
    if (!m.fullId) { m.fullId = supported; return; }
    if (normalizeModelId(m.fullId) === normalizeModelId(supported)) return;   // in step
    // Behind the account: show the truth, and what updating would unlock.
    m.accountLatest = m.fullId;
    m.label = prettyModelId(supported) + (/\[1m\]$/.test(m.id) ? ' (1M context)' : '');
    m.desc = 'Newest ' + family + ' your Claude Code supports · update for '
           + prettyModelId(m.accountLatest);
    // fullId now matches what will actually run, so warnIfDowngraded stays quiet —
    // the label already tells the truth. It still fires when this scan is
    // unavailable, which is exactly when the surprise could still happen.
    m.fullId = supported;
  });
}

/** @returns {boolean} whether a concrete model id exists in the installed binary.
 *  Answers true whenever we can't actually tell — no id list yet, or a family the
 *  scanner doesn't look for — so an unknown never disables a working choice. */
function pinSupported(id) {
  if (!cliModelIds) return true;
  const family = String(id).replace(/^claude-/, '').split('-')[0];
  if (CLI_SCANNED_FAMILIES.indexOf(family) < 0) return true;
  return !!(cliModelIds[id] || cliModelIds[normalizeModelId(id)]);
}

/* SILENT DOWNGRADE GUARD.
   Model aliases ("opus"/"sonnet") are resolved by the CLI, not by us — so an
   installed CLI older than a model release does NOT error on `--model opus`, it
   quietly resolves the alias to the newest model IT knows. You pick Opus, you
   get an older Opus, and nothing anywhere says so. (This is what a 2.1.17 CLI
   did once Opus 5 / Sonnet 5 shipped.)

   The catalog gives us `fullId` — the concrete id the ACCOUNT's latest for that
   family is — and Java reports the concrete id the CLI ACTUALLY ran. When those
   disagree for an explicitly chosen alias, the binary is behind: say so once per
   tab, and point at the update banner. */
function warnIfDowngraded(t, resolvedId) {
  const picked = t.model || (t === activeTab() ? curModel : '');
  if (!picked) return;                       // "Default" — the CLI's choice is not a downgrade
  if (/^claude-/.test(picked)) return;       // an explicit concrete id ran as asked
  const entry = MODELS.find(m => m.id === picked);
  if (!entry || !entry.fullId) return;       // no catalog id to compare (offline fallback list)
  const want = normalizeModelId(entry.fullId);
  const got = normalizeModelId(resolvedId);
  if (!want || !got || want === got) return;
  if (!t.downgradeWarned) t.downgradeWarned = {};
  if (t.downgradeWarned[picked + '>' + got]) return;   // once per tab per mismatch
  t.downgradeWarned[picked + '>' + got] = true;
  const verInfo = (typeof cliVersion !== 'undefined' && cliVersion && cliVersion.installed)
    ? ' Your installed Claude Code is ' + cliVersion.installed
      + ((cliVersion.updateAvailable && cliVersion.latest)
          ? ' — update to ' + cliVersion.latest + ' to use ' + prettyModelId(entry.fullId) + '.'
          : '.')
    : '';
  addSystemTo(t, '⚠ You selected ' + entry.label + ', but this conversation is running '
    + prettyModelId(resolvedId) + '. Your Claude Code CLI resolves "' + picked
    + '" to the newest model it knows, which is older than ' + prettyModelId(entry.fullId) + '.' + verInfo);
}

/* Persist this conversation's composer settings (effort/model/thinking) so a
   resumed session restores them — the sidecar VSCode-equivalent. No-op until the
   tab has a session id (a fresh conversation persists on onSessionId). */
/** Persists a tab's effort/model/thinking/permission-mode to the per-session sidecar
 *  (needs t.sessionId). @param {Tab} t */
function persistTabPrefs(t) {
  if (!t || !t.sessionId) return;
  // Who saved what, under which session id, and from where. Debug mode only.
  // This trace is what identified issue #114: it showed applyTabSettings writing a
  // fresh tab's defaults over a conversation's stored settings BEFORE the restore
  // read them back, which no amount of reading the restore path revealed.
  try {
    if (window.__ccDebug && window._debugLog) {
      const st = new Error().stack || '';
      const caller = (st.split(String.fromCharCode(10))[2] || '').trim().slice(0, 90);
      _debugLog('[PREFS-SAVE] sid=' + String(t.sessionId).slice(0, 8)
        + ' effort=' + t.effortIdx + ' model=' + JSON.stringify(t.model || '')
        + ' think=' + (t.thinking ? 1 : 0) + ' perm=' + (t.permMode || DEFAULT_PERM_MODE)
        + ' <- ' + caller);
    }
  } catch (e) {}
  try { if (window._saveSessionPrefs) window._saveSessionPrefs(t.sessionId, String(t.effortIdx), t.model || '', t.thinking ? '1' : '0', t.permMode || DEFAULT_PERM_MODE,
      t.ultracode ? '1' : '0'); }
  catch (e) {}
}

/* Push the current model/effort/thinking selection to the Java status bar so it
   updates immediately (rather than waiting for the next response). */
function notifyStatusSelection() {
  try { if (window._statusSelection) window._statusSelection(shownModelLabel(), effort, thinkingOn ? '1' : '0', ultracodeOn ? '1' : '0'); }
  catch (e) {}
}

/* Hands the tab process its current model/effort/thinking/mode the moment one is
   picked, rather than at the next message. The permission mode has always been pushed
   this way. The rest now are too: the CLI tells the phone and claude.ai what its
   process is running, so a change still sitting in this view is one they never hear
   about — and the tab would carry it in silently on the next message.
   Active tab only: the values below mirror whichever tab is in front. */
function pushLaunchSettings(t) {
  if (!t || t !== activeTab() || !window._applySettings) return;
  try { _applySettings(t.id, t.permMode || permMode, effort, curModel, thinkingOn ? "1" : "0", ultracodeOn); }
  catch (e) {}
}

/* Turns thinking on for a conversation that is about to be reachable from elsewhere.
   Silent: the Remote Control line already says what changed. */
function forceThinkingOn(t) {
  if (!t || t.thinking === true) return;
  t.thinking = true;
  if (t === activeTab()) {
    thinkingOn = true;
    updateThinkingCheck();
    updateEffortGate();
    notifyStatusSelection();
    pushLaunchSettings(t);
  }
  if (typeof persistTabPrefs === "function") persistTabPrefs(t);
}

/* ---- thinking toggle (off => MAX_THINKING_TOKENS=0) ---- */
let thinkingOn = true;

/* THINKING/EFFORT COMPATIBILITY GATE.
   Claude 5 models reject high effort with thinking disabled — the API answers
   400 "output_config.effort 'xhigh' is not supported when thinking is disabled
   on this model" (verified on opus-5 through our own spawn path; opus-4-8 and
   older accept the same combination happily). Rather than let the user compose
   an illegal state and eat an error card after they've already sent, we block
   it in the controls: the offending choice is simply not selectable.

   Three things can change — model, effort, thinking — so the illegal state is
   reachable from three directions. Effort and thinking lock each other out;
   the MODEL switch instead auto-corrects (see enforceThinkingGate), because
   locking that too would strand the user with no way out. */
const EFFORT_REQUIRES_THINKING = ['xhigh', 'max'];

/** @returns {boolean} whether the given model id is a Claude 5 family model —
 *  the only family that enforces the effort/thinking pairing. Aliases resolve
 *  through the catalog's fullId (what the CLI will REALLY run), so picking
 *  "opus" on a binary that tops out at 4.8 correctly reports false. */
function isThinkingGatedModel(id) {
  const entry = MODELS.find(m => m.id === id);
  const concrete = (entry && entry.fullId) ? entry.fullId : id;
  // normalizeModelId gives "opus-5" / "opus-4-8" / "haiku-4-5". Only the MAJOR
  // version counts: match the version right after the family name, so opus-5 and
  // sonnet-5 gate while opus-4-5 and haiku-4-5 (major 4) do not.
  const m = /^[a-z]+-(\d+)/.exec(normalizeModelId(concrete));
  return !!m && parseInt(m[1], 10) >= 5;
}

/** @returns {boolean} whether thinking is currently MANDATORY (model is gated
 *  and effort is at a stop that requires it). While true the thinking toggle is
 *  locked on and the xhigh/max stops stay available. */
function thinkingRequired() {
  return thinkingLockedByRemote()
      || (isThinkingGatedModel(curModel)
          && EFFORT_REQUIRES_THINKING.indexOf(effort) >= 0);
}

/** @returns {boolean} whether Remote Control is holding thinking on for the tab in
 *  front. The same conversation is open on other devices, which have no thinking
 *  toggle of their own, so it stays on while it is reachable from them. */
function thinkingLockedByRemote() {
  const t = (typeof activeTab === "function") ? activeTab() : null;
  return !!(t && (t.remoteControlUrl || t.rcConnecting));
}

/** Display name for gate messages. Prefers the concrete id the CLI will really
 *  run ("Opus 5") over a bare alias label ("Opus"), since the whole point of the
 *  message is which model generation imposes the rule. */
function gateModelName(id) {
  const entry = MODELS.find(m => m.id === id);
  return (entry && entry.fullId) ? prettyModelId(entry.fullId) : modelLabelFor(id);
}

/** @returns {boolean} whether the xhigh/max effort stops are currently
 *  selectable. Reciprocal of thinkingRequired(): with thinking off on a gated
 *  model they'd produce a 400, so the slider stops short of them. */
function highEffortAllowed() {
  return thinkingOn || !isThinkingGatedModel(curModel);
}

/** The highest effort index the settings in effect allow (maxEffortLevel, which the CLI
 *  clamps every effort to), or the top stop when they set none. */
function policyMaxEffortIdx() {
  const i = EFFORTS.indexOf(settingsPolicyFor().max_effort);
  return i < 0 ? EFFORTS.length - 1 : i;
}

/** An effort the settings now rule out (a cap that arrived after it was picked) comes down to the cap. */
function applyEffortPolicy() {
  if (effortIdx > maxEffortIdx()) setEffort(maxEffortIdx());
  else updateEffortGate();
}

/** Highest selectable effort index for the current model/thinking combination. */
function maxEffortIdx() {
  let i = policyMaxEffortIdx();
  if (highEffortAllowed()) return i;
  while (i > 0 && EFFORT_REQUIRES_THINKING.indexOf(EFFORTS[i]) >= 0) i--;
  return i;
}

/* Re-applies the gate after ANY of model/effort/thinking changes. Refreshes the
   locked/dimmed affordances, and — when a model switch has created an illegal
   state — turns thinking back on rather than blocking the switch. */
function enforceThinkingGate(opts) {
  if (thinkingRequired() && !thinkingOn) {
    // Only reachable by switching TO a gated model while sitting at xhigh/max
    // with thinking off. Auto-correct: the deliberate action wins.
    thinkingOn = true;
    const t = activeTab(); if (t) t.thinking = true;
    // Remote Control announces itself in the transcript; only the effort/model gate
    // has to explain why thinking came back on.
    if (!thinkingLockedByRemote() && !(opts && opts.silent) && typeof addSystem === 'function') {
      addSystem('Thinking enabled — required at ' + EFFORT_LABELS[effortIdx]
        + ' effort on ' + gateModelName(curModel) + '.');
    }
  }
  updateThinkingCheck();
  updateEffortGate();
}

function updateThinkingCheck() {
  const chk = document.getElementById('think-check');
  if (chk) chk.classList.toggle('on', thinkingOn);   // a switch now (cmdmenu.js), where it was a check mark
  const row = chk ? chk.closest('.item') : null;
  if (!row) return;
  const locked = thinkingRequired();
  const byRemote = thinkingLockedByRemote();
  row.classList.toggle('locked', locked);
  row.title = byRemote
    ? 'Required while Remote Control is active'
    : (locked
      ? 'Required at ' + EFFORT_LABELS[effortIdx] + ' effort on ' + gateModelName(curModel)
      : '');
  // Explain the lock inline so it doesn't just look broken.
  let note = row.querySelector('.gate-note');
  if (locked && !note) {
    note = document.createElement('span');
    note.className = 'desc gate-note';
    row.querySelector('.txt').appendChild(note);
  }
  if (note) {
    note.textContent = byRemote ? 'Required while Remote Control is active'
      : (locked ? 'Required at this effort level on Claude 5 models' : '');
    note.style.display = locked ? '' : 'none';
  }
}

/* Dims the unreachable end of the effort sliders and explains why. The slider is
   a bare span (no native disabled state), so the block lives in effortFromX —
   this only makes the limit visible. */
function updateEffortGate() {
  const byThinking = !highEffortAllowed();
  const byPolicy = policyMaxEffortIdx() < EFFORTS.length - 1;
  const maxPct = (maxEffortIdx() / (EFFORTS.length - 1)) * 100;
  document.querySelectorAll('.eff-slider').forEach(sl => {
    sl.classList.toggle('capped', byThinking || byPolicy);
    sl.style.setProperty('--eff-cap', maxPct + '%');
    sl.title = byPolicy && policyMaxEffortIdx() <= maxEffortIdx()
      ? 'Limited to ' + EFFORT_LABELS[policyMaxEffortIdx()] + ' by your settings'
      : byThinking
        ? 'Turn Thinking on to use X-High or Max on ' + gateModelName(curModel)
        : 'Effort';
  });
}

function toggleThinking(e) {
  if (e) e.stopPropagation();
  // Locked on: at xhigh/max on a Claude 5 model, thinking cannot be disabled.
  if (thinkingOn && thinkingRequired()) return;
  thinkingOn = !thinkingOn;
  const t = activeTab(); if (t) t.thinking = thinkingOn;
  // Turning thinking OFF closes the xhigh/max stops — pull the slider back so
  // the state stays legal instead of silently going illegal.
  if (!thinkingOn && effortIdx > maxEffortIdx()) setEffort(maxEffortIdx());
  enforceThinkingGate();
  persistTabPrefs(t); notifyStatusSelection(); pushLaunchSettings(t);
}

/* ---- Ultracode toggle (per-conversation, mirrors Thinking above) ---- */
let ultracodeOn = false;

/** Whether the tab's model can run Ultracode. The CLI's own rule is a model with an
    "xhigh" effort stop (Haiku has none), and it lists each model's stops with what the
    folder offers. Yes when the CLI has not said: it is then asked once the switch is
    on, and the switch comes back off if the answer is no (onSettingsChanged). */
function modelSupportsUltracode(t) {
  // The tab in front is read off the chooser's own value: a pick is there before the tab has it.
  const model = (t && t !== activeTab() && t.model !== undefined) ? t.model : curModel;
  // A model the CLI does not list (an older one the account still offers) is only known
  // not to run it once the CLI has been asked: it said no for this one, in this tab.
  if (t && t.ultracodeRefusedFor !== undefined && t.ultracodeRefusedFor === model) return false;
  const o = (typeof offersFor === 'function') ? offersFor(t) : null;
  const models = (o && o.models) || [];
  if (!models.length) return true;
  const m = models.find(x => x && (x.value === model || x.resolvedModel === model
                                   || (!model && x.value === 'default')));
  if (!m) return true;
  return Array.isArray(m.supportedEffortLevels) && m.supportedEffortLevels.indexOf('xhigh') >= 0;
}

/* The first Claude Code that takes the `ultracode` setting: the release that introduced
   dynamic workflows, which Ultracode runs on. Found by asking the published versions
   themselves (2.1.154 applies it; see ULTRACODE_MIN_CLI's use below for older ones). */
const ULTRACODE_MIN_CLI = [2, 1, 154];
/** Whether the installed Claude Code knows Ultracode: 'yes', 'no', or 'unknown' while its
    version has not been read (cliversion.js). */
function cliUltracodeState() {
  const m = /(\d+)\.(\d+)\.(\d+)/.exec((typeof cliVersion !== 'undefined' && cliVersion && cliVersion.installed) || '');
  if (!m) return 'unknown';
  for (let i = 0; i < 3; i++) {
    const have = Number(m[i + 1]);
    if (have !== ULTRACODE_MIN_CLI[i]) return have > ULTRACODE_MIN_CLI[i] ? 'yes' : 'no';
  }
  return 'yes';
}
/** Whether the Ultracode switch is shown at all: only for a Claude Code known to have it.
    Unknown is not shown either, so that it cannot be switched on over a CLI that would
    take no notice; a tab's stored setting is kept meanwhile (ultracodeFollowsModel). */
function ultracodeOffered() { return cliUltracodeState() === 'yes'; }

/* The switches in the Modes and model menus (the command menu draws its own row, and asks
   ultracodeOffered and modelSupportsUltracode as it does). With a Claude Code from before
   Ultracode the row is not there. A model that cannot run it has the row greyed and the
   switch does nothing, rather than going on and coming back off. */
function updateUltracodeToggle() {
  const offered = ultracodeOffered();
  const can = modelSupportsUltracode(activeTab());
  document.querySelectorAll('.ultracode-sw').forEach(el => {
    el.classList.toggle('on', ultracodeOn);
    const row = el.closest('.item');
    if (!row) return;
    row.style.display = offered ? '' : 'none';
    row.classList.toggle('disabled', !can);
  });
}

/** Sets a tab's Ultracode, and tells whoever shows or runs it: the switches, the status
    bar and the tab's process. */
function setUltracode(t, on) {
  if (!t) return;
  t.ultracode = !!on;
  if (t === activeTab()) {
    ultracodeOn = !!on;
    updateUltracodeToggle();
    notifyStatusSelection();
    pushLaunchSettings(t);
  }
  persistTabPrefs(t);
}

function toggleUltracode(e) {
  if (e) e.stopPropagation();
  const t = activeTab();
  if (!t || !ultracodeOffered() || !modelSupportsUltracode(t)) return;
  setUltracode(t, !ultracodeOn);
}

/* A model was picked, or the CLI has now said what each model can do: Ultracode that was
   on does not stay on for a model that cannot run it. In the tab only: this also runs
   while a tab's stored settings are being painted, when nothing may be written back or
   pushed (applyTabSettings). The process hears of it with the next message, and until
   then has it off by itself, as it does for any model that cannot run it. */
function ultracodeFollowsModel() {
  const t = activeTab();
  // A Claude Code known to be from before Ultracode turns it off as an unfit model does.
  // One whose version is not read yet does not: the tab keeps what it had, and the
  // process is asked whether it took effect (onSettingsChanged).
  if (t && t.ultracode && (cliUltracodeState() === 'no' || !modelSupportsUltracode(t))) {
    t.ultracode = false; ultracodeOn = false;
    notifyStatusSelection();
  }
  updateUltracodeToggle();
}

/* ---- Account & usage window ----
   Who is signed in is read from the CLI's own account file (_accountInfo). The usage under
   it is the CLI's get_usage control request (cli_ask.rs), asked like any other dialog's
   data (clidialogs.js cliAsk): this window opens at once and the figures fill in when the
   answer comes. /usage opens it too. */
function awRow(k, v) {
  return (v !== undefined && v !== null && v !== '') ? '<div class="aw-row"><span class="k">' + escapeHtml(String(k)) + '</span><span class="v">' + escapeHtml(String(v)) + '</span></div>' : '';
}
/** 672 -> "672ms", 4300 -> "4s", 7969000 -> "2h 12m 49s". */
function awDuration(ms) {
  ms = Number(ms) || 0;
  if (ms < 1000) return Math.round(ms) + 'ms';
  const total = Math.round(ms / 1000);
  const h = Math.floor(total / 3600), m = Math.floor(total % 3600 / 60), s = total % 60;
  if (h) return h + 'h ' + m + 'm ' + s + 's';
  if (m) return m + 'm ' + s + 's';
  return s + 's';
}
/** 14100 -> "14.1k", 5700000 -> "5.7m", 210 -> "210". */
function awTokens(n) {
  n = Number(n) || 0;
  if (n >= 1e6) return (n / 1e6).toFixed(1) + 'm';
  if (n >= 1e3) return (n / 1e3).toFixed(1) + 'k';
  return String(n);
}
/** What one model used this session, as a line: tokens in each kind, then what it cost. */
function awModelDetail(u) {
  const parts = [awTokens(u.inputTokens) + ' input', awTokens(u.outputTokens) + ' output',
                 awTokens(u.cacheReadInputTokens) + ' cache read', awTokens(u.cacheCreationInputTokens) + ' cache write'];
  return parts.join(', ') + (typeof u.costUSD === 'number' ? ' ($' + u.costUSD.toFixed(2) + ')' : '');
}
/* The plan's rate-limit windows, as the CLI's own usage dialog names them. Each is
   {utilization: percent used 0-100, resets_at: an ISO 8601 time}; any may be null. */
const AW_LIMIT_WINDOWS = [
  ['five_hour', 'Current session'],
  ['seven_day', 'Current week (all models)'],
  ['seven_day_opus', 'Current week (Opus only)'],
  ['seven_day_sonnet', 'Current week (Sonnet only)'],
];
/** "34% used · resets in 2h" for one window, or '' when it has no figure. */
function awLimitText(w) {
  if (!w || typeof w.utilization !== 'number') return '';
  const at = w.resets_at ? Date.parse(w.resets_at) : NaN;
  return Math.round(w.utilization) + '% used' + (isNaN(at) ? '' : ' · resets ' + resetIn(at / 1000));
}
/** What the CLI said about usage, into the window's Usage section. `r` is its answer —
    {session, subscription_type, rate_limits_available, rate_limits, …} — or null with
    `error` saying why there is none. */
function fillAccountUsage(slot, r, error) {
  if (!slot || !slot.isConnected) return;   // closed, or opened again since
  const manage = '<a href="https://claude.ai/settings/usage">Manage usage on claude.ai</a>';
  if (!r) {
    const cloudNow = typeof authPolicy !== 'undefined' && authPolicy.thirdParty;
    slot.innerHTML = '<div class="aw-note">' + escapeHtml(error || 'Could not read usage.') + (cloudNow ? '' : ' ' + manage) + '</div>';
    return;
  }
  const cloud = typeof authPolicy !== 'undefined' && authPolicy.thirdParty;
  let h = cloud ? '' : awRow('Subscription', typeof r.subscription_type === 'string' ? r.subscription_type : '');
  // The plan's limits, where the CLI has them: a window is shown by its percentage used.
  const rl = r.rate_limits && typeof r.rate_limits === 'object' ? r.rate_limits : null;
  let limits = 0;
  const shown = (label, w) => { const t = awLimitText(w); if (t) { h += awRow(label, t); limits++; } };
  AW_LIMIT_WINDOWS.forEach(([key, label]) => shown(label, rl && rl[key]));
  // Per-model weekly buckets the server lists by name (the model-specific rows above are
  // the fixed ones), each with its own label.
  if (rl && Array.isArray(rl.model_scoped)) rl.model_scoped.forEach(m => shown('Current week (' + (m.display_name || 'model') + ' only)', m));
  const s = r.session || {};
  h += '<div class="aw-sub">Session</div>';
  if (typeof s.total_cost_usd === 'number') h += awRow('Total cost', '$' + s.total_cost_usd.toFixed(2));
  if (typeof s.total_api_duration_ms === 'number') h += awRow('Total duration (API)', awDuration(s.total_api_duration_ms));
  if (typeof s.total_duration_ms === 'number') h += awRow('Total duration (wall)', awDuration(s.total_duration_ms));
  if (typeof s.total_lines_added === 'number' || typeof s.total_lines_removed === 'number') {
    const n = (v, one) => (v || 0) + (v === 1 ? ' line ' : ' lines ') + one;
    h += awRow('Total code changes', n(s.total_lines_added, 'added') + ', ' + n(s.total_lines_removed, 'removed'));
  }
  const used = s.model_usage && typeof s.model_usage === 'object' ? s.model_usage : {};
  const models = Object.keys(used);
  if (models.length) {
    h += '<div class="aw-sub dim">Usage by model</div>';
    models.forEach(id => {
      h += '<div class="aw-model"><div class="n">' + escapeHtml(modelLabelFor(id)) + '</div>'
         + '<div class="d">' + escapeHtml(awModelDetail(used[id] || {})) + '</div></div>';
    });
  }
  if (limits) h += '<div class="aw-note">' + manage + '</div>';
  // No plan, so no plan limits: said where they would be, as the extension says it.
  if (cloud && !limits) h = '<div class="aw-note">' + escapeHtml("Plan limits aren't available for this login method.") + '</div>' + h;
  slot.innerHTML = h;
}
function openAccount() {
  closeMenus();
  let acc = {};
  try { acc = JSON.parse(window._accountInfo ? window._accountInfo() : '{}'); } catch (e) {}
  // A cloud provider's login has no account of Anthropic's: whatever file an earlier
  // sign-in left is not who is signed in.
  const cloud = typeof authPolicy !== 'undefined' && authPolicy.thirdParty;
  if (cloud) acc = {};
  const win = document.getElementById('account-win');
  let h = '<div class="aw-head"><span class="t">Account &amp; Usage</span><span class="x" onclick="closeAccount()">' + ICONS.X + '</span></div>';
  h += '<div class="aw-sec">Account</div>';
  h += awRow('Auth method', acc.authMethod);
  h += awRow('Email', acc.email);
  h += awRow('Organization', acc.organization);
  h += awRow('Plan', acc.plan);
  // No account file means no claude.ai sign-in: the login may still be a key or a token,
  // which the CLI's own status says (below), so the note waits for that answer.
  if (cloud) h += awRow('Auth method', cloudProviderName());
  else if (!acc.email) h += '<div id="aw-auth"><div class="aw-note">Loading…</div></div>';
  h += '<div class="aw-sec">Usage</div><div id="aw-usage"><div class="aw-note">Loading…</div></div>';
  win.innerHTML = h;
  document.getElementById('account-overlay').classList.add('open');
  // Closable by keyboard, not just the X. No hint is drawn — this window shows none and
  // gains none. Both routes, matching every other overlay: the in-page listener covers the
  // default scheme, and registerOverlayCancel lets Eclipse's own binding close it under
  // Emacs, where Esc is a multi-stroke prefix that never reaches the page.
  document.addEventListener('keydown', accountKey, true);
  registerOverlayCancel(closeAccount, false);   // not tab-owned — no visibility guard
  const slot = document.getElementById('aw-usage'), auth = document.getElementById('aw-auth'), t = activeTab();
  if (!t || typeof cliAsk !== 'function') {
    fillAccountAuth(auth, null);
    fillAccountUsage(slot, null, 'Usage is not available in this build.');
    return;
  }
  if (auth) cliAsk(t, 'get_status').then((d) => fillAccountAuth(auth, d), () => fillAccountAuth(auth, null));
  cliAsk(t, 'get_usage').then((r) => fillAccountUsage(slot, r, ''), (e) => fillAccountUsage(slot, null, e && e.message));
}
/** The login method of a login that has no claude.ai account file, from the CLI's own
    status: its Session section names where the credential comes from ("API key",
    "Auth token"). Either is an Anthropic Console login, as the CLI's own panel calls it. */
function accountAuthMethod(status) {
  const labels = [];
  ((status && status.sections) || []).forEach(sec => (sec.rows || []).forEach(r => labels.push(Array.isArray(r) ? r[0] : r.label)));
  return (labels.includes('API key') || labels.includes('Auth token')) ? 'Anthropic Console' : '';
}
function fillAccountAuth(slot, status) {
  if (!slot || !slot.isConnected) return;   // closed, or opened again since
  const method = accountAuthMethod(status);
  slot.innerHTML = method ? awRow('Auth method', method)
                          : '<div class="aw-note">Not signed in, or account info is unavailable.</div>';
}
function accountKey(e) {
  if (e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); closeAccount(); }
}
function closeAccount() {
  document.getElementById('account-overlay').classList.remove('open');
  document.removeEventListener('keydown', accountKey, true);
  unregisterOverlayCancel();
}


/* Initialise: model config FIRST (so the first tab's default model is the user's
   configured one), then the first tab + context chip + slash list. */

/* ---- the model chooser by keyboard ----
   Up and Down move over the models, Enter picks the one the keys are on; Escape is ui.js's,
   which closes whichever menu is open. Listened for on the document, before the composer
   sees the key: after "/model" the caret is still in the composer, and its own Enter sends. */
function modelMenuOpen() {
  const m = document.getElementById('model-menu');
  return !!m && m.classList.contains('open');
}
document.addEventListener('keydown', (e) => {
  if (!modelMenuOpen() || activeCardCancel) return;
  if (e.key !== 'ArrowDown' && e.key !== 'ArrowUp' && e.key !== 'Enter') return;
  const items = [...document.querySelectorAll('#model-list .item:not(.disabled)')];
  if (!items.length) return;
  let at = items.findIndex(i => i.classList.contains('sel'));
  if (e.key === 'Enter') {
    if (at < 0) return;
    e.preventDefault(); e.stopPropagation();
    items[at].click();
    return;
  }
  e.preventDefault(); e.stopPropagation();
  // The first press starts from the model in use.
  if (at < 0) at = items.findIndex(i => i.querySelector('.check'));
  at = at < 0 ? 0 : (at + (e.key === 'ArrowDown' ? 1 : -1) + items.length) % items.length;
  items.forEach((i, n) => i.classList.toggle('sel', n === at));
  if (items[at].scrollIntoView) items[at].scrollIntoView({ block: 'nearest' });
}, true);
