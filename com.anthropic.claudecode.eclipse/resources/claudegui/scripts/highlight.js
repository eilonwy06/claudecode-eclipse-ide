/* highlight.js — Colours for the code blocks in Claude's replies (markdown.js, mdCodeBlock).

   A small scanner of our own: at each position it tries the language's rules in order (comments,
   strings, numbers, …), each a sticky regex that matches at that position or not at all, and
   otherwise takes one word or one character. Every rule moves forward, and none can backtrack
   badly (no nested repetition), so a block of any shape is coloured in time linear in its size.
   Only finished blocks are coloured, and only up to HL_MAX_CHARS: a longer one stays plain.

   The tokens use chat.css's classes — .kw keyword, .ty type, .st string, .cm comment, .fnc
   function, .nm number — whose colours tokens.css sets for the light and dark themes. Every piece
   of text is escaped (escapeHtml), so what comes out is safe for innerHTML; the text itself is
   unchanged, so Copy and Find read the code as it was written. */

const HL_MAX_CHARS = 50000;

function hlWords(s) { return new Set(s.split(/\s+/).filter(Boolean)); }

const HL_C_FAMILY_COMMENTS = [/\/\/[^\n]*/y, /\/\*[\s\S]*?(?:\*\/|$)/y];
const HL_DQ = /"(?:[^"\\\n]|\\.)*"?/y;
const HL_SQ = /'(?:[^'\\\n]|\\.)*'?/y;
const HL_CHAR = /'(?:[^'\\\n]|\\.){1,8}'/y;   // a closed one only: a Rust lifetime is not a string
const HL_NUMBER = /(?:0[xX][\da-fA-F_]+|0[bB][01_]+|\d[\d_]*(?:\.\d[\d_]*)?(?:[eE][+-]?\d+)?)[a-zA-Z]*/y;

/** Each language: its rules ([class, sticky regex], tried in order), its keywords, whether a
 *  capitalized word is a type, whether a word before "(" is a function, and its word pattern. */
const HL_LANGS = (() => {
  const java = {
    rules: [['cm', HL_C_FAMILY_COMMENTS[0]], ['cm', HL_C_FAMILY_COMMENTS[1]], ['st', /"""[\s\S]*?(?:"""|$)/y],
            ['st', HL_DQ], ['st', HL_CHAR], ['fnc', /@[A-Za-z_][\w.]*/y], ['nm', HL_NUMBER]],
    keywords: hlWords(`abstract assert boolean break byte case catch char class const continue default do double
      else enum extends final finally float for goto if implements import instanceof int interface long native new
      package private protected public return short static strictfp super switch synchronized this throw throws
      transient try void volatile while var record yield sealed permits non-sealed true false null`),
    types: true, calls: true,
  };
  const js = {
    rules: [['cm', HL_C_FAMILY_COMMENTS[0]], ['cm', HL_C_FAMILY_COMMENTS[1]], ['st', /`(?:[^`\\]|\\[\s\S])*`?/y],
            ['st', HL_DQ], ['st', HL_SQ], ['nm', HL_NUMBER]],
    keywords: hlWords(`async await break case catch class const continue debugger default delete do else export
      extends finally for from function get if import in instanceof let new of return set static super switch this
      throw try typeof var void while with yield true false null undefined NaN Infinity interface type enum
      implements private protected public readonly declare namespace abstract as keyof any unknown never`),
    types: true, calls: true,
  };
  const python = {
    rules: [['cm', /#[^\n]*/y], ['st', /[rRbBuUfF]{0,2}"""[\s\S]*?(?:"""|$)/y], ['st', /[rRbBuUfF]{0,2}'''[\s\S]*?(?:'''|$)/y],
            ['st', /[rRbBuUfF]{0,2}"(?:[^"\\\n]|\\.)*"?/y], ['st', /[rRbBuUfF]{0,2}'(?:[^'\\\n]|\\.)*'?/y],
            ['fnc', /@[A-Za-z_][\w.]*/y], ['nm', HL_NUMBER]],
    keywords: hlWords(`and as assert async await break class continue def del elif else except finally for from
      global if import in is lambda nonlocal not or pass raise return try while with yield match case True False
      None self`),
    types: true, calls: true,
  };
  const c = {
    rules: [['cm', HL_C_FAMILY_COMMENTS[0]], ['cm', HL_C_FAMILY_COMMENTS[1]], ['kw', /#[ \t]*[A-Za-z]+/y],
            ['st', HL_DQ], ['st', HL_CHAR], ['nm', HL_NUMBER]],
    keywords: hlWords(`auto bool break case catch char class const constexpr continue default delete do double
      else enum explicit extern false float for friend goto if inline int long mutable namespace new noexcept
      nullptr operator private protected public register return short signed sizeof static struct switch template
      this throw true try typedef typename union unsigned using virtual void volatile while override final NULL`),
    types: true, calls: true,
  };
  const rust = {
    rules: [['cm', HL_C_FAMILY_COMMENTS[0]], ['cm', HL_C_FAMILY_COMMENTS[1]], ['st', /b?"(?:[^"\\]|\\[\s\S])*"?/y],
            ['st', HL_CHAR], ['fnc', /[A-Za-z_]\w*!(?=[(\[{])/y], ['nm', HL_NUMBER]],
    keywords: hlWords(`as async await break const continue crate dyn else enum extern false fn for if impl in let
      loop match mod move mut pub ref return self Self static struct super trait true type unsafe use where while`),
    types: true, calls: true,
  };
  const shell = {
    rules: [['cm', /#[^\n]*/y], ['st', HL_DQ], ['st', /'[^']*'?/y], ['ty', /\$\{[^}\n]*\}?|\$[\w@*#?$!-]/y],
            ['nm', /\b\d+\b/y]],
    keywords: hlWords(`if then else elif fi for while until do done case esac in function return local export
      readonly declare select time break continue exit shift source alias unset`),
    types: false, calls: false,
  };
  const json = {
    rules: [['ty', /"(?:[^"\\\n]|\\.)*"(?=\s*:)/y], ['st', HL_DQ], ['nm', /-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?/y]],
    keywords: hlWords('true false null'),
    types: false, calls: false,
  };
  const xml = {
    rules: [['cm', /<!--[\s\S]*?(?:-->|$)/y], ['st', /<!\[CDATA\[[\s\S]*?(?:\]\]>|$)/y],
            ['kw', /<[!?\/]?[A-Za-z_][\w:.-]*/y], ['kw', /[\/?]?>/y],
            ['ty', /[A-Za-z_][\w:.-]*(?=\s*=\s*["'])/y], ['st', /"[^"]*"?/y], ['st', /'[^']*'?/y]],
    keywords: new Set(), types: false, calls: false,
  };
  const css = {
    rules: [['cm', HL_C_FAMILY_COMMENTS[1]], ['st', HL_DQ], ['st', HL_SQ], ['kw', /@[\w-]+/y],
            ['nm', /#[\da-fA-F]{3,8}\b/y], ['ty', /[\w-]+(?=\s*:[^:])/y], ['nm', /-?\d*\.?\d+(?:[a-z%]+)?/y]],
    keywords: hlWords('important inherit initial unset none auto'),
    types: false, calls: true, word: /[A-Za-z_][\w-]*/y,
  };
  const sql = {
    rules: [['cm', /--[^\n]*/y], ['cm', HL_C_FAMILY_COMMENTS[1]], ['st', /'(?:[^']|'')*'?/y], ['ty', /"[^"\n]*"?/y],
            ['nm', HL_NUMBER]],
    keywords: hlWords(`select from where and or not insert into values update set delete create table alter drop
      index view join inner left right outer full on as group by order having limit offset union all distinct
      case when then else end is null like in between exists primary key foreign references default unique check
      begin commit rollback transaction with returning asc desc count sum avg min max cast varchar int integer text
      boolean date timestamp true false`),
    types: false, calls: true, ignoreCase: true,
  };
  const langs = { java, kotlin: java, scala: java, groovy: java, js, javascript: js, jsx: js, ts: js, typescript: js,
    tsx: js, mjs: js, cjs: js, python, py: python, c, h: c, cpp: c, 'c++': c, cc: c, cxx: c, hpp: c, cs: c, csharp: c,
    rust, rs: rust, sh: shell, bash: shell, shell, zsh: shell, console: shell, json, jsonc: json, json5: json, xml,
    html: xml, xhtml: xml, svg: xml, pom: xml, css, scss: css, less: css, sql };
  return langs;
})();

/* A reply is drawn again as it streams, and a reopened conversation draws every reply: a block
   already coloured is taken from here instead of scanned again. Bounded by its total size; the
   oldest go first. */
const HL_CACHE_CHARS = 2000000;
const hlCache = new Map();
let hlCacheChars = 0;

/** `code` coloured for `lang` as escaped HTML, or null when the language is not one known here or
 *  the block is too long, for the caller to escape it plain. */
function highlightCode(lang, code) {
  const spec = HL_LANGS[String(lang || '').toLowerCase()];
  if (!spec || typeof code !== 'string' || code.length > HL_MAX_CHARS) return null;
  const key = String(lang).toLowerCase() + '\u0000' + code;
  const hit = hlCache.get(key);
  if (hit !== undefined) return hit;
  const html = hlScan(spec, code);
  hlCache.set(key, html);
  hlCacheChars += key.length + html.length;
  for (const [k, v] of hlCache) {
    if (hlCacheChars <= HL_CACHE_CHARS) break;
    hlCache.delete(k);
    hlCacheChars -= k.length + v.length;
  }
  return html;
}

function hlScan(spec, code) {
  const word = spec.word || /[A-Za-z_$][\w$]*/y;
  const out = [];
  let plain = '';
  const flush = () => { if (plain) { out.push(escapeHtml(plain)); plain = ''; } };
  const emit = (cls, text) => { flush(); out.push('<span class="' + cls + '">' + escapeHtml(text) + '</span>'); };
  let i = 0;
  const n = code.length;
  outer: while (i < n) {
    for (const [cls, re] of spec.rules) {
      re.lastIndex = i;
      const m = re.exec(code);
      if (m && m[0].length > 0) { emit(cls, m[0]); i += m[0].length; continue outer; }
    }
    word.lastIndex = i;
    const w = word.exec(code);
    if (w && w[0].length > 0) {
      const text = w[0];
      const key = spec.ignoreCase ? text.toLowerCase() : text;
      const after = code.slice(i + text.length, i + text.length + 64).match(/^\s*\(/);
      if (spec.keywords.has(key)) emit('kw', text);
      else if (spec.calls && after) emit('fnc', text);
      else if (spec.types && /^[A-Z][A-Za-z0-9]*[a-z][A-Za-z0-9]*$/.test(text)) emit('ty', text);
      else plain += text;
      i += text.length;
      continue;
    }
    plain += code[i];
    i += 1;
  }
  flush();
  return out.join('');
}
