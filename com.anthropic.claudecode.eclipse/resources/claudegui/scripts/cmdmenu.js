/* cmdmenu.js — the command menu: one menu with two ways in (the / button, and typing /
   in the composer), its rows, its filter, and the list of slash commands a folder offers. */

/* ===================== What the CLI offers in a folder =====================
   The slash commands (built-in, skills, plug-in and the user's own), the models and the
   output styles are asked of a short-lived CLI that is sent `initialize` and nothing else
   (_commands, cli_ask.rs), per root folder. The answer is kept here and in localStorage,
   so a later opening, a later tab and a later run of Eclipse have the list at once and
   the fresh one replaces it quietly. */
const cliOffers = new Map();        // root -> the answer, with `at` = when it was fetched
const cliOffersAsked = new Map();   // root -> when the ask now in flight was sent
const OFFERS_REFRESH_MS = 30000;    // an open menu asks again no sooner than this
const OFFERS_WAIT_MS = 12000;       // an ask unanswered this long is given up on

function offersKey(root) { return 'claude.offers.' + (root || ''); }
/** What the tab's folder offers, as last heard; null when nothing has ever been heard. */
function offersFor(t) {
  const root = t ? rootPathOf(t) : '';
  let o = cliOffers.get(root);
  if (!o) {
    try {
      const raw = localStorage.getItem(offersKey(root));
      if (raw) { o = JSON.parse(raw); o.at = 0; cliOffers.set(root, o); }
    } catch (e) { o = null; }
  }
  return o || null;
}
/** What the settings in effect lock or limit for the tab's folder (settings_policy in
    cli_ask.rs), as last heard: `managed` keys, `remote_control_lock`, `remote_control_off`,
    `max_effort`. Empty until heard, which locks nothing. */
function settingsPolicyFor(t) {
  const o = offersFor(t || activeTab());
  return (o && o.settings_policy) || {};
}
/** Whether the organization's managed settings set `key`, which then wins over what a menu writes. */
function managedSetting(key, t) {
  return (settingsPolicyFor(t).managed || []).indexOf(key) >= 0;
}
const MANAGED_NOTE = "Set by your organization's managed settings";
/** Whether an ask for the tab's folder is in flight. */
function offersLoading(t) {
  const at = cliOffersAsked.get(t ? rootPathOf(t) : '');
  return !!at && Date.now() - at < OFFERS_WAIT_MS;
}
/** Asks for the tab's folder, unless an ask is in flight or the answer is fresh. */
function requestOffers(t, force) {
  if (!t || !window._commands) return;
  const root = rootPathOf(t), now = Date.now();
  const asked = cliOffersAsked.get(root);
  if (asked && now - asked < OFFERS_WAIT_MS) return;
  const o = cliOffers.get(root);
  if (!force && o && o.at && now - o.at < OFFERS_REFRESH_MS) return;
  cliOffersAsked.set(root, now);
  try { _commands(t.id, root); } catch (e) { cliOffersAsked.delete(root); return; }
  // It always ends: an ask that is never answered stops counting as one.
  setTimeout(() => {
    if (cliOffersAsked.get(root) !== now) return;
    cliOffersAsked.delete(root);
    offersChanged(root);
  }, OFFERS_WAIT_MS);
}
window.onCommands = function(tabId, root, json) {
  const askedAt = cliOffersAsked.get(root);
  cliOffersAsked.delete(root);
  let r = null; try { r = JSON.parse(json); } catch (e) {}
  if (r && r.ok && Array.isArray(r.commands)) {
    r.at = Date.now();
    cliOffers.set(root, r);
    try { localStorage.setItem(offersKey(root), JSON.stringify(r)); } catch (e) {}
    if (typeof flaggedSwitchHeard === 'function') flaggedSwitchHeard(askedAt);
  }
  offersChanged(root);
};
/** An answer came in, or an ask was given up on. A list on screen is only touched where
    it was showing the loader: rows somebody may be reaching for do not move. */
function offersChanged(root) {
  const t = activeTab();
  if (!t || rootPathOf(t) !== root) return;
  if (cmdMenu.loaderShown && cmdMenuIsOpen()) cmdMenuRender(true);
  // …and how far up the settings let the effort go.
  if (typeof applyEffortPolicy === 'function') applyEffortPolicy();
  // …and which permission modes the settings turn off.
  if (typeof applyModeLimits === 'function') { applyModeLimits(); enforceModeLimits(t); }
  // What each model can do came with the offers: Ultracode follows it.
  if (typeof ultracodeFollowsModel === 'function') ultracodeFollowsModel();
  // …and which models there are: the model chooser is built from them.
  if (typeof folderModelsHeard === 'function') folderModelsHeard();
  if (typeof slashDialogOffersChanged === 'function') slashDialogOffersChanged();
}

/** Whether a command of this name is the user's own (a skill, a plug-in's, a file of
    theirs), which then runs in place of anything of ours by the same name. */
function cliOwnsCommand(name) {
  const o = offersFor(activeTab());
  return !!(o && (o.commands || []).some(c => c && c.name === name && c.builtin === false));
}
/** Every slash command the tab can run, ours and the CLI's, one entry a name, by name. */
function allSlashCommands(t) {
  const out = new Map();
  SLASH_COMMANDS.forEach(c => out.set(c.cmd.slice(1), {
    name: c.cmd.slice(1), description: c.desc, argumentHint: c.hint || '', aliases: c.aliases || [] }));
  const o = offersFor(t);
  ((o && o.commands) || []).forEach(c => {
    if (!c || !c.name) return;
    const mine = out.get(c.name);
    if (mine && c.builtin !== false) {
      if (!mine.argumentHint) mine.argumentHint = c.argumentHint || '';
      if (!mine.aliases.length) mine.aliases = c.aliases || [];
      return;
    }
    out.set(c.name, { name: c.name, description: c.description || '',
                      argumentHint: c.argumentHint || '', aliases: c.aliases || [] });
  });
  return [...out.values()].sort((a, b) => a.name.localeCompare(b.name));
}

/* ===================== Fast mode =====================
   The CLI says whether it is on when a conversation's process starts and after every
   turn (window.onFastMode). While it is, a bolt sits on the composer's corner. */
window.onFastMode = function(tabId, json) {
  let r = null; try { r = JSON.parse(json); } catch (e) {}
  const t = tabs.find(x => x.id === tabId);
  if (!t || !r) return;
  t.fastMode = r.state === 'on';
  t.fastReason = r.disabledReason || '';
  refreshFastBolt();
};
function refreshFastBolt() {
  let bolt = document.getElementById('fast-bolt');
  const wrap = document.getElementById('input-wrap');
  if (!bolt && wrap) {
    bolt = document.createElement('span');
    bolt.id = 'fast-bolt';
    bolt.innerHTML = ICONS.BOLT;
    bolt.title = 'Fast mode is on';
    wrap.appendChild(bolt);
  }
  const t = activeTab();
  if (bolt) bolt.classList.toggle('on', !!(t && t.fastMode));
}
/** Why fast mode cannot be switched on for the tab, when the reason is a lock rather than
    a choice or a hiccup (`preference` and `network_error` are the user's own and a passing
    one): the provider has none, or the organization turned it off. '' when it can. */
function fastModeLock(t) {
  const o = offersFor(t);
  const reason = String((t && t.fastReason) || (o && o.fast_mode_disabled_reason) || '');
  if (reason === 'not_first_party') return "Fast mode isn't available with your login provider";
  if (/^org_/.test(reason)) return 'Fast mode has been disabled by your organization';
  return '';
}
/** Whether the tab's model can run in fast mode; yes when the CLI has not said. */
function modelSupportsFast(t) {
  const o = offersFor(t);
  const models = (o && o.models) || [];
  if (!models.length) return true;
  const m = models.find(x => x && (x.value === curModel || x.resolvedModel === curModel
                                   || (!curModel && x.value === 'default')));
  return m ? m.supportsFastMode !== false : true;
}

/* ===================== The rows ===================== */
const CMD_SECTIONS = ['Context', 'Model', 'Customize', 'Settings', 'Appearance', 'Support'];
const HELP_DOCS_URL = 'https://code.claude.com/docs/en/overview';

/** Whether this Eclipse has the Marketplace client. Asked once: it does not come and go. */
let marketplaceKnown = null;
function hasMarketplace() {
  if (marketplaceKnown === null) {
    try { marketplaceKnown = !!window._ide && _ide('hasMarketplace', '', '') === 'true'; } catch (e) { marketplaceKnown = false; }
  }
  return marketplaceKnown;
}
/** The menu's rows as they stand now. A row is an action, a switch (`toggle`, which
    leaves the menu open), or a part built in the page and moved in (`node`). */
function cmdMenuRows() {
  const t = activeTab();
  const ide = (what) => { try { return window._ide ? _ide(what) : ''; } catch (e) { return ''; } };
  const rows = [
    { id: 'attach', sec: 'Context', label: 'Attach file…', icon: 'UPLOAD',
      tip: 'Attach files from your computer', run: () => pickFilesFromComputer() },
    { id: 'mention', sec: 'Context', label: 'Mention file from this project…', icon: 'FILEICON',
      tip: 'Reference a project file with @mention', run: () => insertMentionTrigger('@') },
    { id: 'clear', sec: 'Context', label: 'Clear conversation', icon: 'NEWCHAT',
      tip: 'Start a new conversation', run: () => applySlash('/clear') },
    { id: 'rewind', sec: 'Context', label: 'Rewind', icon: 'REWIND', run: () => openRewindDialog() },
    { id: 'bookmarks', sec: 'Context', label: 'Bookmarks', icon: 'BOOKMARK', run: () => toggleBookmarksPanel() },
    { id: 'export', sec: 'Context', label: 'Export conversation', icon: 'EXPORT', run: () => openExportDialog() },

    { id: 'model', sec: 'Model', label: 'Switch model', icon: 'SPARK', tip: 'Change the AI model',
      curModel: true, trail: ICONS.CHEVRON, run: (e) => openModelChooser(e) },
    { id: 'effort', sec: 'Model', label: 'Effort', node: document.getElementById('row-effort') },
    { id: 'thinking', sec: 'Model', label: 'Thinking', icon: 'BRAIN', toggle: true, swId: 'think-check',
      on: () => thinkingOn, run: (e) => toggleThinking(e) },
    { id: 'ultracode', sec: 'Model', label: 'Ultracode', icon: 'BOLT', toggle: true,
      tip: 'Orchestrate background subagents more aggressively',
      show: () => ultracodeOffered(), disabled: () => !modelSupportsUltracode(t),
      on: () => ultracodeOn, run: (e) => toggleUltracode(e) },
    { id: 'flagswitch', sec: 'Model', label: 'Switch models when a message is flagged', icon: 'FLAG', toggle: true,
      tip: 'When safeguards flag a message, automatically switch to a different model to keep chatting. '
        + 'When off, your session will pause instead.',
      disabled: () => managedSetting('switchModelsOnFlag', t), why: () => MANAGED_NOTE,
      on: () => flaggedSwitchOn(t), run: () => setFlaggedSwitch(t, !flaggedSwitchOn(t)) },
    { id: 'account', sec: 'Model', label: 'Account & usage…', icon: 'USER',
      tip: 'View account info and usage', run: () => openAccount() },
    { id: 'fast', sec: 'Model', label: 'Toggle fast mode', icon: 'BOLT',
      tip: 'Toggle fast mode for faster responses (Opus only)',
      show: () => modelSupportsFast(t), disabled: () => !!fastModeLock(t), why: () => fastModeLock(t),
      run: () => sendSlashToCli('/fast') },

    { id: 'styles', sec: 'Customize', label: 'Output styles', icon: 'LINES', run: () => openOutputStyles() },
    { id: 'mcp', sec: 'Customize', label: 'MCP servers', icon: 'PLUG', run: () => openMcpServers() },
    { id: 'hooks', sec: 'Customize', label: 'Hooks', icon: 'HOOK', run: () => openHooksDialog() },
    { id: 'permissions', sec: 'Customize', label: 'Permissions', icon: 'SHIELD', run: () => openPermissionsDialog() },
    { id: 'status', sec: 'Customize', label: 'Status', icon: 'INFO', run: () => openStatusDialog() },
    { id: 'sandbox', sec: 'Customize', label: 'Sandbox', icon: 'CUBE', run: () => openSandboxDialog() },
    { id: 'slashcmds', sec: 'Customize', label: 'Slash commands', icon: 'CMD', run: () => openSlashCommandsDialog() },
    { id: 'memory', sec: 'Customize', label: 'Memory', icon: 'NOTE', run: () => openMemoryDialog('memory') },
    { id: 'instructions', sec: 'Customize', label: 'Instructions', icon: 'PENCIL',
      tip: 'Edit CLAUDE.md files', run: () => openMemoryDialog('instructions') },
    { id: 'marketplace', sec: 'Customize', label: 'Eclipse Marketplace', icon: 'BAG',
      show: () => hasMarketplace(), run: () => ide('marketplace') },
    { id: 'plugins', sec: 'Customize', label: 'Manage plugins', icon: 'ADDON', run: () => openPlugins() },
    // The tab's own conversation moves to the Terminal (tabs.js, openTabInTerminal). No row
    // for a tab under another folder: the Terminal runs in the workspace folder, where
    // that conversation is not to be found.
    { id: 'terminal', sec: 'Customize', label: 'Open Claude in Terminal', icon: 'TERMINAL',
      tip: (t && t.sessionId) ? 'Open this session in the Terminal' : 'Open a new Claude instance in the Terminal',
      show: () => !!window._openTerminalView && tabInWorkspaceFolder(t), run: () => openTabInTerminal(t) },
    // A git worktree for the tab's folder, opened as a folder of its own (clidialogs.js).
    { id: 'worktree', sec: 'Customize', label: 'Create Worktree', icon: 'BRANCH', run: () => openCreateWorktree() },
    { id: 'design', sec: 'Customize', label: 'Claude Design', icon: 'PALETTE',
      tip: 'Authorize design-system access with your claude.ai account',
      disabled: () => authPolicy.thirdParty, why: () => "Claude Design isn't available with your login provider",
      run: () => openDesignDialog() },
    { id: 'chrome', sec: 'Customize', label: 'Claude in Chrome', icon: 'GLOBE',
      show: () => !window._browserSupported || !!_browserSupported(), run: () => openChromeDialog() },

    { id: 'switchaccount', sec: 'Settings', label: 'Switch account', icon: 'SWAP',
      tip: 'Log in with a different account', show: () => !authPolicy.thirdParty, run: () => openSignInDialog(true) },
    { id: 'signout', sec: 'Settings', label: 'Sign out', icon: 'SIGNOUT',
      tip: 'Sign out of Claude on this computer', show: () => !authPolicy.thirdParty, run: () => openSignOutDialog() },
    { id: 'config', sec: 'Settings', label: 'General config…', icon: 'GEAR',
      show: () => !!window._ide, run: () => ide('prefs') },
    { id: 'focus', sec: 'Settings', label: 'Focus view', icon: 'FOCUS', toggle: true,
      tip: "Show only your prompts and Claude's responses", on: () => focusView, run: () => setFocusView(!focusView) },

    { id: 'updates', sec: 'Support', label: 'Check for updates', icon: 'UPDATE',
      tip: 'Look for a newer Claude Code CLI and a newer version of this plugin',
      badge: () => updateKnown() ? 'New' : '', run: () => openUpdatesDialog() },
    { id: 'changelog', sec: 'Support', label: 'Changelog', icon: 'CHANGELOG',
      tip: "What's new in this version, and in every one before it",
      badge: () => changelogUnseen() ? 'New' : '', run: () => openChangelogDialog() },
    { id: 'docs', sec: 'Support', label: 'View help docs', icon: 'HELP',
      run: () => { if (window._openExternal) _openExternal(HELP_DOCS_URL); } },

    { id: 'zoom', sec: 'Appearance', label: 'Zoom level', node: document.getElementById('row-zoom') },
  ];
  return rows.filter(r => (!r.show || r.show()) && (r.node !== null));
}

/* ===================== The menu ===================== */
/* typed: opened by typing / in the composer, which is then the filter (the box hides).
   query: what is being filtered by, without a leading slash. sel: the row the keyboard is
   on, as an index into the selectable rows, or -1. loaderShown: the last drawing had the
   loader row in it. */
const cmdMenu = { typed: false, query: '', slash: false, sel: -1, loaderShown: false };
const slashState = { open: false };   // the composer's key handler asks whether the typed menu is up

function cmdMenuEl() { return document.getElementById('actions-menu'); }
function cmdMenuIsOpen() { const m = cmdMenuEl(); return !!m && m.classList.contains('open'); }
function cmdMenuItems() { return [...document.querySelectorAll('#actions-rows .item')]; }

/** How well `q` matches: lower is better, -1 not at all. Loose on purpose, as the
    extension's is: a label is matched anywhere, by its letters in order, by an alias,
    and a longer query by what the row says it does. */
function cmdMatch(q, label, aliases, desc) {
  const l = String(label || '').toLowerCase().replace(/^\//, '');
  if (l === q) return 0;
  if (l.startsWith(q)) return 1;
  if (l.includes(q)) return 2;
  const al = (aliases || []).map(a => String(a).toLowerCase());
  if (al.some(a => a.startsWith(q))) return 3;
  if (al.some(a => a.includes(q))) return 4;
  let i = 0;
  for (const ch of l) { if (ch === q[i]) i++; if (i === q.length) break; }
  if (i === q.length && q.length > 1) return 5;
  if (q.length >= 3 && String(desc || '').toLowerCase().includes(q)) return 6;
  return -1;
}

function cmdRowEl(r) {
  if (r.node) return r.node;
  const it = document.createElement('div');
  it.className = 'item' + (r.cmd ? ' cmd' : '');
  it.dataset.id = r.id;
  const off = !!(r.disabled && r.disabled());
  if (off) it.classList.add('disabled');
  if (r.tip) it.title = r.tip;
  const why = off && r.why ? r.why() : '';
  if (why) it.title = why;
  if (r.cmd) {
    it.innerHTML = '<div class="txt"><span class="lbl"></span><span class="d"></span></div>';
    it.querySelector('.lbl').textContent = '/' + r.name;
    if (r.argumentHint) {
      const hint = document.createElement('span'); hint.className = 'hint';
      hint.textContent = r.argumentHint;
      it.querySelector('.lbl').appendChild(hint);
    }
    it.querySelector('.d').textContent = r.description || '';
    if (r.description) it.title = r.description;
  } else {
    it.innerHTML = '<span class="ic">' + (ICONS[r.icon] || '') + '</span><div class="txt"><span class="lbl"></span></div>';
    const lbl = it.querySelector('.lbl');
    lbl.textContent = r.label;
    if (why) {
      const note = document.createElement('span'); note.className = 'desc'; note.textContent = why;
      it.querySelector('.txt').appendChild(note);
    }
    const badge = r.badge ? r.badge() : '';
    if (badge) {
      const pill = document.createElement('span'); pill.className = 'cm-badge'; pill.textContent = badge;
      lbl.appendChild(pill);
    }
    if (r.curModel) {
      const cur = document.createElement('span');
      cur.id = 'cur-model'; cur.style.color = 'var(--fg-dim)';
      lbl.appendChild(cur);
    }
    if (r.toggle) {
      const sw = document.createElement('span');
      sw.className = 'sw' + (r.on() ? ' on' : '');
      if (r.swId) sw.id = r.swId;
      const trail = document.createElement('span'); trail.className = 'trail'; trail.appendChild(sw);
      it.appendChild(trail);
    } else if (r.trail) {
      const trail = document.createElement('span'); trail.className = 'trail'; trail.innerHTML = r.trail;
      it.appendChild(trail);
    }
  }
  // The press must not take the caret out of the composer or the filter box.
  it.onmousedown = (e) => e.preventDefault();
  it.onclick = (e) => cmdMenuActivate(r, e, false);
  it._row = r;
  return it;
}
function cmdHead(text) {
  const h = document.createElement('div'); h.className = 'head';
  h.innerHTML = '<span class="h"></span>'; h.firstChild.textContent = text;
  return h;
}
function cmdSep() { const s = document.createElement('div'); s.className = 'sep'; return s; }

/** Draws the menu for the query in hand. keep: an answer came in while the loader was up,
    so the row the keyboard is on and the scroll position are held where they were. */
function cmdMenuRender(keep) {
  const host = document.getElementById('actions-rows');
  const parts = document.getElementById('actions-parts');
  if (!host) return;
  const scroller = host.parentElement, scrollTop = scroller ? scroller.scrollTop : 0;
  const selId = keep && cmdMenu.sel >= 0 && cmdMenuItems()[cmdMenu.sel] ? cmdMenuItems()[cmdMenu.sel].dataset.id : null;
  // The two slider rows are moved, never rebuilt: park them before the list is emptied.
  ['row-effort', 'row-zoom'].forEach(id => { const n = document.getElementById(id); if (n && parts) parts.appendChild(n); });
  host.innerHTML = '';

  const t = activeTab();
  const q = cmdMenu.query.toLowerCase();
  const rows = cmdMenuRows();
  const groups = [];   // [title, [row…], loader?]
  cmdMenu.loaderShown = false;

  if (!q) {
    CMD_SECTIONS.forEach(sec => {
      const mine = rows.filter(r => r.sec === sec);
      if (mine.length) groups.push([sec, mine, false]);
    });
  } else {
    const cmds = allSlashCommands(t)
      .map(c => [cmdMatch(q, c.name, c.aliases, c.description), c])
      .filter(x => x[0] >= 0)
      .sort((a, b) => a[0] - b[0] || a[1].name.localeCompare(b[1].name))
      .map(x => Object.assign({ id: 'cmd:' + x[1].name, cmd: true }, x[1]));
    const loading = !offersFor(t) && offersLoading(t);
    const cmdGroup = (cmds.length || loading) ? ['Slash Commands', cmds, loading] : null;
    const secGroups = [];
    CMD_SECTIONS.forEach(sec => {
      const mine = rows.filter(r => r.sec === sec && !r.node && cmdMatch(q, r.label, null, r.tip) >= 0);
      if (mine.length) secGroups.push([sec, mine, false]);
    });
    // Typed after a slash, the commands come first; in the filter box they sit where the
    // extension lists them, after Customize.
    if (cmdGroup && cmdMenu.slash) groups.push(cmdGroup);
    secGroups.forEach(g => {
      groups.push(g);
      if (cmdGroup && !cmdMenu.slash && g[0] === 'Customize') groups.push(cmdGroup);
    });
    if (cmdGroup && !cmdMenu.slash && !groups.includes(cmdGroup)) {
      const at = groups.findIndex(g => CMD_SECTIONS.indexOf(g[0]) > CMD_SECTIONS.indexOf('Customize'));
      if (at < 0) groups.push(cmdGroup); else groups.splice(at, 0, cmdGroup);
    }
  }

  if (!groups.length) {
    host.appendChild(cmdHead('No matching commands'));
  }
  groups.forEach((g, gi) => {
    if (gi) host.appendChild(cmdSep());
    host.appendChild(cmdHead(g[0]));
    g[1].forEach(r => host.appendChild(cmdRowEl(r)));
    if (g[2]) {
      const row = document.createElement('div'); row.className = 'loading-row';
      row.innerHTML = '<span class="spin-ring"></span><span></span>';
      row.lastChild.textContent = 'Loading…';
      host.appendChild(row);
      cmdMenu.loaderShown = true;
    }
  });

  // What the parts moved back in show is theirs to keep right.
  if (typeof updateModelLabel === 'function') updateModelLabel();
  if (typeof updateThinkingCheck === 'function') updateThinkingCheck();

  const items = cmdMenuItems();
  if (keep) {
    cmdMenu.sel = selId ? items.findIndex(it => it.dataset.id === selId) : -1;
    if (scroller) scroller.scrollTop = scrollTop;
  } else {
    cmdMenu.sel = q && items.length ? 0 : -1;
    if (scroller) scroller.scrollTop = 0;
  }
  cmdMenuPaintSel(false);
}
function cmdMenuPaintSel(reveal) {
  cmdMenuItems().forEach((it, i) => {
    const on = i === cmdMenu.sel;
    it.classList.toggle('sel', on);
    if (on && reveal && it.scrollIntoView) it.scrollIntoView({ block: 'nearest' });
  });
}
function cmdMenuMove(by) {
  const n = cmdMenuItems().length;
  if (!n) return;
  cmdMenu.sel = cmdMenu.sel < 0 ? (by > 0 ? 0 : n - 1) : (cmdMenu.sel + by + n) % n;
  cmdMenuPaintSel(true);
}

/** A row was picked, by click or by key. viaTab: with the Tab key, which for a slash
    command only completes it in the composer so its arguments can be typed. */
function cmdMenuActivate(r, e, viaTab) {
  if (r.disabled && r.disabled()) return;   // greyed: the model cannot do this
  if (r.toggle) {
    r.run(e);
    const it = cmdMenuItems().find(x => x._row === r);
    const sw = it && it.querySelector('.sw');
    if (sw) sw.classList.toggle('on', !!r.on());
    return;
  }
  const typed = cmdMenu.typed;
  if (r.cmd && viaTab) {
    closeMenus();
    input.value = '/' + r.name + ' ';
    input.focus();
    input.dispatchEvent(new Event('input'));
    return;
  }
  if (r.cmd) { closeMenus(); applySlash('/' + r.name); return; }
  closeMenus();
  if (typed) {
    // The "/…" in the composer was the filter, not a message.
    input.value = ''; input.style.height = 'auto';
    const t = activeTab(); if (t) t.draft = '';
    input.dispatchEvent(new Event('input'));
  }
  r.run(e);
}

/** A key pressed while the menu is up, from the composer (typed) or the filter box.
    @returns {boolean} whether the menu took it */
function cmdMenuKey(e) {
  if (!cmdMenuIsOpen()) return false;
  if (e.key === 'ArrowDown') { e.preventDefault(); cmdMenuMove(1); return true; }
  if (e.key === 'ArrowUp') { e.preventDefault(); cmdMenuMove(-1); return true; }
  if (e.key === 'Enter' || e.key === 'Tab') {
    const it = cmdMenuItems()[cmdMenu.sel];
    // Nothing chosen: Tab is left alone; Enter is swallowed while only "/" is typed, so
    // a bare slash is never sent as a message.
    if (!it) { if (e.key === 'Enter' && cmdMenu.typed) { e.preventDefault(); return true; } return false; }
    e.preventDefault();
    cmdMenuActivate(it._row, e, e.key === 'Tab');
    return true;
  }
  if (e.key === 'Escape') { e.preventDefault(); closeMenus(); return true; }
  return false;
}

/* ---- the two ways in ---- */
/** The filter box's text changed, or the menu was just opened by its button. */
function filterActionsSlash(query) {
  const raw = String(query || '').trim();
  cmdMenu.typed = false;
  cmdMenu.slash = raw.startsWith('/');
  cmdMenu.query = raw.replace(/^\//, '');
  cmdMenuEl().classList.remove('typed');
  cmdMenuRender(false);
  requestOffers(activeTab());
}
function buildActionsSlash(query) { filterActionsSlash(query); }

/** The composer's text changed: a lone "/word" opens the menu filtered by the word. */
function updateSlashMenu() {
  const m = /^\/(\S*)$/.exec(input.value);
  if (!m || (typeof composerShowing === 'function' && !composerShowing())) { closeSlash(); return; }
  const menu = cmdMenuEl();
  if (!slashState.open) {
    closeMenus();
    menu.classList.add('typed', 'open');
    positionMenu(menu, document.getElementById('slash-btn'));
    slashState.open = true;
    requestOffers(activeTab());
  }
  cmdMenu.typed = true; cmdMenu.slash = true; cmdMenu.query = m[1];
  cmdMenuRender(false);
}
function handleSlashKey(e) { return cmdMenuKey(e); }
/** Closes the menu when it was opened by typing; the button's opening is closeMenus's. */
function closeSlash() {
  if (!slashState.open) return;
  slashState.open = false;
  cmdMenu.typed = false;
  cmdMenuEl().classList.remove('open', 'typed');
}

document.getElementById('actions-slash-filter').addEventListener('keydown', (e) => {
  if (e.key === 'Escape') return;   // ui.js closes whichever menu is open
  cmdMenuKey(e);
});

/** Once, when the page is ready: the first drawing, and the first ask. */
function cmdMenuInit() {
  cmdMenu.typed = false; cmdMenu.query = ''; cmdMenu.slash = false;
  cmdMenuRender(false);
  requestOffers(activeTab());
  refreshFastBolt();
  applyFocusView();
  // The bolt follows the tab in front; tabs change in too many places to hook each one.
  setInterval(refreshFastBolt, 700);
}

/* ===================== Focus view =====================
   Shows only your prompts and Claude's responses, as the extension's Focus view does. Each run
   of steps between two pieces of Claude's text (its tool calls and its thinking) folds into one
   line. While the run is going, that line says what it is doing ("Running Bash…", "Thinking…",
   "Waiting for permission…") with the calls made so far beside it; once it is over, how many
   calls there were and how many failed, or for thinking alone how long it took. A click opens
   the run, with a "Collapse" line under it. A run waiting on a permission card opens by itself,
   and a collapsed run whose command is running keeps its "Run in background". The view starts
   as the Preferences' "Enable focus view by default" says (window.onFocusViewDefault); the
   Command menu, the Toggle Focus View command and its key switch it until the view is closed. */
let focusView = false;
/* The turns to bring up to date on the next pass; every turn when focusAll is set. */
const focusDirty = new Set();
let focusAll = true;

function setFocusView(on) {
  focusView = !!on;
  focusAll = true;
  applyFocusView();
}
/** The Preferences' default, sent when the page has loaded and again whenever it is changed. */
window.onFocusViewDefault = (on) => setFocusView(on);
/** The Toggle Focus View command (ctrl+alt+f while the view is active). */
window.toggleFocusView = () => setFocusView(!focusView);

/** One of the steps a fold holds: a tool call, or Claude's thinking (its narration included). */
function isFoldStep(el) {
  return el.classList.contains('tool-line') || el.classList.contains('think') || el.classList.contains('narration');
}
/** One of the rows Focus view adds to a turn itself. */
function isFoldRow(el) {
  return el.classList.contains('tool-fold') || el.classList.contains('tool-fold-bg') || el.classList.contains('tool-fold-end');
}
/** Whether `el` is a step Focus view is keeping out of sight (chat.js's relinkTurn skips those). */
function isFoldHidden(el) {
  return focusView && el.classList.contains('fold-member') && !el.classList.contains('fold-open');
}

/** Whether `turn` is the one its tab is still writing: the last turn of a tab that is streaming. */
function turnIsLive(turn) {
  const t = tabs.find(x => x.pane && x.pane.contains(turn));
  if (!t || !t.streaming || t.cancelled) return false;
  const all = t.pane.querySelectorAll('.turn:not(.working-turn)');
  return all.length > 0 && all[all.length - 1] === turn;
}

function foldDotOf(line) {
  return line.querySelector(':scope > .dot');
}
/** What a run of steps amounts to: its calls (not its look-ups of which tools exist, ToolSearch,
 *  which the extension leaves out), how many failed, the latest one still going, and whether
 *  Claude is thinking in it now. */
function foldState(run, live) {
  const lines = run.filter(el => el.classList.contains('tool-line'));
  const counted = lines.filter(line => line.dataset.tname !== 'toolsearch');
  const calls = counted.length ? counted : lines;
  let failed = 0, pending = null;
  for (const line of calls) {
    const dot = foldDotOf(line);
    const red = !!dot && dot.classList.contains('red');
    const done = !!dot && (red || dot.classList.contains('done'));
    if (red) failed++;
    if (live && !done) pending = line;
  }
  const thinking = live && run.some(el => el.classList.contains('think') && el.classList.contains('live'));
  return { calls, failed, pending, thinking };
}
/** What a run says while it is going, or null once there is nothing going on in it. */
function foldRunningLabel(s) {
  if (s.pending) {
    if (s.pending.dataset.tname === 'askuserquestion') return 'Waiting for your answer…';
    if (s.pending.classList.contains('pending')) return 'Waiting for permission…';
    const name = s.pending.querySelector('.tname');
    return 'Running ' + (name ? name.textContent : 'tool') + '…';
  }
  return s.thinking ? 'Thinking…' : null;
}
function foldCountText(n) {
  return n + (n === 1 ? ' tool call' : ' tool calls');
}
/** How long the run's thinking took, added up, in milliseconds; null when no row says. */
function foldThinkingMs(run) {
  let total = null;
  for (const el of run) {
    if (!el.classList.contains('think')) continue;
    let ms = Number(el.dataset.thinkMs);
    if (!el.dataset.thinkMs || !isFinite(ms)) {
      const m = /Thought for (\d+)s/.exec((el.querySelector('.think-label') || {}).textContent || '');
      if (!m) continue;
      ms = Number(m[1]) * 1000;
    }
    total = (total || 0) + ms;
  }
  return total;
}
/* The new look says what a settled run did instead of counting its calls: "Read 2 files, ran a
   command", the extension's own words. Each kind: its verb, what one and several are called, and
   its rank, which decides which kinds keep their own words when there are more than four. */
const FOLD_KINDS = [
  { id: 'read',    did: 'read',     one: 'a file',     many: 'files',     rank: 3 },
  { id: 'search',  did: 'searched', one: 'code',                          rank: 5 },
  { id: 'web',     did: 'searched', one: 'the web',                       rank: 6 },
  { id: 'fetch',   did: 'fetched',  one: 'a page',     many: 'pages',     rank: 7 },
  { id: 'command', did: 'ran',      one: 'a command',  many: 'commands',  rank: 2 },
  { id: 'agent',   did: 'ran',      one: 'an agent',   many: 'agents',    rank: 4 },
  { id: 'ask',     did: 'asked',    one: 'a question', many: 'questions', rank: 9 },
  { id: 'plan',    did: 'proposed', one: 'a plan',                        rank: 8 },
  { id: 'other',   did: 'used',     one: 'a tool',     many: 'tools',     rank: Infinity },
  { id: 'edit',    did: 'edited',   one: 'a file',     many: 'files',     rank: 0 },
];
const FOLD_KIND_OF = {
  read: 'read', grep: 'search', glob: 'search', websearch: 'web', webfetch: 'fetch',
  bash: 'command', powershell: 'command', agent: 'agent', task: 'agent',
  askuserquestion: 'ask', exitplanmode: 'plan',
  edit: 'edit', write: 'edit', multiedit: 'edit', notebookedit: 'edit',
};
const FOLD_MAX_KINDS = 4;
/** "Read 2 files, searched code, ran a command": what the calls did, or '' for none. */
function foldSummary(calls) {
  const found = new Map();   // kind id -> { targets: Set, tools: Set }
  for (const line of calls) {
    const name = line.dataset.tname || '';
    const id = FOLD_KIND_OF[name] || 'other';
    const k = found.get(id) || { targets: new Set(), tools: new Set() };
    found.set(id, k);
    k.tools.add(name);
    if (id === 'ask') {
      const n = Number(line.dataset.qcount) || 1;
      for (let i = 0; i < n; i++) k.targets.add((line.dataset.tuid || name) + '#' + i);
    } else {
      k.targets.add((id === 'read' || id === 'edit') && line.dataset.target ? line.dataset.target : (line.dataset.tuid || k.targets.size));
    }
  }
  let kinds = FOLD_KINDS.filter(k => found.has(k.id));
  let extraTools = found.has('other') ? found.get('other').tools.size : 0;
  if (kinds.length > FOLD_MAX_KINDS) {
    // The best-ranked kinds keep their words; the rest are counted as tools used.
    const keep = new Set(kinds.filter(k => k.id !== 'other').sort((a, b) => a.rank - b.rank)
      .slice(0, FOLD_MAX_KINDS - 1).map(k => k.id));
    for (const k of kinds) if (k.id !== 'other' && !keep.has(k.id)) extraTools += found.get(k.id).tools.size;
    // In the kinds' own order, "used N tools" in its place among them.
    kinds = FOLD_KINDS.filter(k => keep.has(k.id) || k.id === 'other');
  }
  const parts = kinds.map(k => {
    const n = k.id === 'other' ? extraTools : found.get(k.id).targets.size;
    return k.did + ' ' + (n > 1 && k.many ? n.toLocaleString('en-US') + ' ' + k.many : k.one);
  });
  if (!parts.length) return '';
  parts[0] = parts[0].charAt(0).toUpperCase() + parts[0].slice(1);
  return parts.join(', ');
}

/** The lines a run's edits added and removed, from their diff cards (chat.js's buildToolDiff),
 *  or null when it edited nothing or ran an agent, whose edits it cannot see. */
function foldLineCounts(calls) {
  let added = 0, removed = 0, edits = 0;
  for (const line of calls) {
    const name = line.dataset.tname || '';
    if (name === 'agent' || name === 'task') return null;
    if (FOLD_KIND_OF[name] !== 'edit') continue;
    const card = line.querySelector('.code-block.edit');
    if (!card) continue;
    edits++;
    added += Number(card.dataset.adds) || 0;
    removed += Number(card.dataset.dels) || 0;
  }
  return edits && (added || removed) ? { added, removed } : null;
}
/** Shows a settled run's line counts in the new look, beside its words. */
function renderFoldLines(count, calls) {
  const lines = typeof lookIsNew === 'function' && lookIsNew() ? foldLineCounts(calls) : null;
  if (!lines) return;
  count.textContent = '';
  if (lines.added) { const a = document.createElement('span'); a.className = 'tf-ins'; a.textContent = '+' + lines.added; count.appendChild(a); }
  if (lines.removed) { const d = document.createElement('span'); d.className = 'tf-del'; d.textContent = '−' + lines.removed; count.appendChild(d); }
}

/** What a run says once it is over. */
function foldSettledLabel(run, s) {
  if (s.calls.length && typeof lookIsNew === 'function' && lookIsNew()) {
    const said = foldSummary(s.calls);
    if (said) return said + (s.failed ? ' · ' + s.failed + ' failed' : '');
  }
  if (s.calls.length) return foldCountText(s.calls.length) + (s.failed ? ' · ' + s.failed + ' failed' : '');
  const ms = foldThinkingMs(run);
  return ms === null ? 'Thinking' : 'Thought for ' + Math.max(1, Math.round(ms / 1000)) + 's';
}

function makeFoldRow(className, chevron) {
  const row = document.createElement('div');
  row.className = 'a-item ' + className;
  row.innerHTML = '<span class="dot"></span><span class="tf-label"></span><span class="tf-count"></span>'
    + (chevron ? '<span class="tf-chev">' + ICONS.CHEVRONDOWN + '</span>' : '');
  return row;
}
/** The "Run in background" line under a collapsed run, standing in for the button on the card
 *  of the command running in it: it presses that button, and says what that button says. */
function makeFoldBackgroundRow() {
  const row = document.createElement('div');
  row.className = 'a-item tool-fold-bg';
  const btn = document.createElement('span'); btn.className = 'live-bg'; btn.textContent = 'Run in background';
  btn.setAttribute('role', 'button'); btn.tabIndex = 0;
  const err = document.createElement('span'); err.className = 'live-err';
  const press = () => { if (row._source && row._source.isConnected) row._source.click(); };
  btn.onclick = press;
  btn.onkeydown = (e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); press(); } };
  row.appendChild(btn); row.appendChild(err);
  return row;
}

/** Brings one turn in line with the setting. */
function foldTurn(turn) {
  const kept = new Set();
  const runs = [];
  let run = null;
  for (const child of [...turn.children]) {
    if (isFoldRow(child)) continue;
    if (focusView && isFoldStep(child)) {
      if (!run) runs.push(run = []);
      run.push(child);
    } else {
      run = null;
      child.classList.remove('fold-member', 'fold-open');
    }
  }
  const live = focusView && runs.length > 0 && turnIsLive(turn);
  for (const steps of runs) {
    const first = steps[0], last = steps[steps.length - 1];
    // This run's own rows, where they were put last time: the header and its "Run in
    // background" line before the first step, "Collapse" after the last.
    let head = null, bg = null, end = null;
    for (let p = first.previousElementSibling; p && isFoldRow(p); p = p.previousElementSibling) {
      if (p.classList.contains('tool-fold-bg') && !bg) bg = p;
      else if (p.classList.contains('tool-fold') && !head) head = p;
    }
    const after = last.nextElementSibling;
    if (after && after.classList.contains('tool-fold-end')) end = after;
    if (!head) {
      head = makeFoldRow('tool-fold', true);
      head.onclick = () => { head._open = !head._open; focusDirty.add(turn); applyFocusView(); };
      turn.insertBefore(head, first);
    }
    kept.add(head);

    const s = foldState(steps, live);
    const running = foldRunningLabel(s);
    const forced = !!s.pending && s.pending.classList.contains('pending') && s.pending.dataset.tname !== 'askuserquestion';
    const open = !!head._open || forced;
    const dotClass = running !== null ? 'dot fold-progress' : s.failed ? 'dot red' : 'dot done';

    head.classList.toggle('open', open);
    head.setAttribute('aria-expanded', open ? 'true' : 'false');
    head.querySelector(':scope > .dot').className = dotClass;
    const label = head.querySelector('.tf-label'), count = head.querySelector('.tf-count');
    label.classList.toggle('tf-running', running !== null);
    label.textContent = running !== null ? running : foldSettledLabel(steps, s);
    count.textContent = running !== null && s.calls.length ? foldCountText(s.calls.length) : '';
    // The new look adds the lines its edits added and removed: "Edited a file +1 −1".
    if (running === null) renderFoldLines(count, s.calls);
    for (const step of steps) {
      step.classList.add('fold-member');
      step.classList.toggle('fold-open', open);
    }

    // "Run in background" for the command running in a run that is shut.
    const source = open ? null : steps.map(el => el.querySelector(':scope > .live-bar .live-bg')).find(Boolean);
    if (source) {
      if (!bg) { bg = makeFoldBackgroundRow(); head.after(bg); }
      bg._source = source;
      const btn = bg.querySelector('.live-bg');
      const busy = source.classList.contains('busy');
      btn.classList.toggle('busy', busy);
      if (busy) btn.setAttribute('aria-disabled', 'true'); else btn.removeAttribute('aria-disabled');
      const err = source.parentNode.querySelector('.live-err');
      bg.querySelector('.live-err').textContent = err ? err.textContent : '';
      kept.add(bg);
    }

    if (open) {
      if (!end) {
        end = makeFoldRow('tool-fold-end', true);
        end.querySelector('.tf-label').textContent = 'Collapse';
        end.onclick = () => { head._open = false; focusDirty.add(turn); applyFocusView(); };
        last.after(end);
      }
      end.querySelector(':scope > .dot').className = dotClass;
      kept.add(end);
    }
  }
  // Rows whose run has gone, or every row once Focus view is off.
  for (const child of [...turn.children]) if (isFoldRow(child) && !kept.has(child)) child.remove();
  relinkTurn(turn);
}

/** Brings the transcript in line with the setting: every turn after a switch, otherwise the
 *  turns that changed. Runs again whenever the transcript changes. */
function applyFocusView() {
  const app = document.getElementById('app');
  if (!app) return;
  app.classList.toggle('focus-view', focusView);
  focusObserver.disconnect();
  try {
    const turns = focusAll ? [...document.querySelectorAll('.turn')] : [...focusDirty];
    focusAll = false;
    focusDirty.clear();
    turns.forEach(turn => { if (turn.isConnected) foldTurn(turn); });
    // Lines that show now and did not before: Focus view switched off, or a line that
    // joined a run whose fold is open. In here, so the observer does not see it.
    measureRevealed(document.getElementById('messages'));
  } finally {
    const host = document.getElementById('messages');
    if (host) focusObserver.observe(host, { childList: true, subtree: true, attributes: true, attributeFilter: ['class'] });
  }
}
let focusTimer = null;
const focusObserver = new MutationObserver((records) => {
  if (!focusView) return;
  const before = focusDirty.size;
  // The working indicator redraws itself many times a second; it holds no steps, and
  // counting it would keep putting the pass off for as long as it is up.
  const foldable = (turn) => !turn.classList.contains('working-turn');
  for (const r of records) {
    const node = r.target.nodeType === 1 ? r.target : r.target.parentElement;
    const turn = node && node.closest('.turn');
    if (turn) { if (foldable(turn)) focusDirty.add(turn); continue; }
    // Outside any turn: a turn (or a pane full of them) came in.
    r.addedNodes.forEach(n => {
      if (n.nodeType !== 1) return;
      if (n.classList.contains('turn')) { if (foldable(n)) focusDirty.add(n); }
      else n.querySelectorAll('.turn').forEach(t => { if (foldable(t)) focusDirty.add(t); });
    });
  }
  if (focusDirty.size === before && focusTimer) return;   // nothing new: the pass already due does it
  clearTimeout(focusTimer);
  focusTimer = setTimeout(applyFocusView, 120);
});
