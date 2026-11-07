/**
 * Works out which part of the editor text a validation issue is about.
 *
 * The server sends a line and column for every issue, but for issues that come straight from
 * HAPI the position is often poor (line 1, or a far-away column). The issue's FHIRPath-like
 * location ("Questionnaire.item[2].linkId") is more reliable, so we walk the JSON text along
 * that path ourselves and fall back to the server's position only when that fails.
 *
 * Exposes a single global: IssueLocator.resolveIssuePosition(issue, text, model).
 */
const IssueLocator = (function () {
  /** Locations the server uses for problems that are not tied to an element path. */
  const NON_PATH_LOCATIONS = {
    JSON: true,
    "FHIR parse": true,
    resourceType: true,
    "JSON.parse": true,
  };

  /** Character offset in the text → 1-based { line, column }, as Monaco expects. */
  function offsetToLineCol(text, offset) {
    let line = 1;
    let col = 1;
    for (let i = 0; i < offset && i < text.length; i++) {
      if (text.charCodeAt(i) === 10) {
        line++;
        col = 1;
      } else {
        col++;
      }
    }
    return { line: line, column: col };
  }

  /**
   * HAPI location strings often include filters / FHIRPath noise that are not JSON keys:
   * - extension[0][url='…']  → keep extension[0]
   * - .value.ofType(boolean) → drop ofType(…)
   */
  function normalizeFhirLocation(location) {
    if (!location || typeof location !== "string") return location;
    return location
      .replace(/\[[^\]]*url\s*=\s*['"][^'"]*['"][^\]]*]/gi, "")
      .replace(/\.ofType\s*\([^)]*\)/gi, "");
  }

  /** "Questionnaire.item[2]" → [{ name: "Questionnaire", index: null }, { name: "item", index: 2 }] */
  function parseFhirLocation(location) {
    if (!location || typeof location !== "string") return null;
    if (NON_PATH_LOCATIONS[location]) return null;
    location = normalizeFhirLocation(location);
    const segments = [];
    const re = /([A-Za-z_][A-Za-z0-9_]*)(?:\[(\d+)\])?/g;
    let m;
    while ((m = re.exec(location)) !== null) {
      segments.push({
        name: m[1],
        index: m[2] != null ? parseInt(m[2], 10) : null,
      });
    }
    return segments.length ? segments : null;
  }

  /** Primitive elements store extensions under "_name" in JSON. */
  function findProp(props, name) {
    let prop = props.find(function (p) {
      return p.key === name;
    });
    if (prop) return prop;
    if (name && name.charAt(0) !== "_") {
      prop = props.find(function (p) {
        return p.key === "_" + name;
      });
    }
    // FHIRPath "value" / "value[x]" → JSON valueBoolean, valueString, …
    if (!prop && name === "value") {
      prop = props.find(function (p) {
        return p.key === "value" || p.key.indexOf("value") === 0;
      });
    }
    return prop || null;
  }

  /** Editor range covering the text from offset start to offset end (one character if end is omitted). */
  function rangeAtOffset(text, start, end) {
    const s = offsetToLineCol(text, start);
    const e = offsetToLineCol(text, end != null ? end : start + 1);
    return {
      line: s.line,
      column: s.column,
      endLine: e.line,
      endColumn: e.column,
    };
  }

  /**
   * When HAPI only says "Questionnaire", try to pinpoint extension / meta.profile
   * from the issue message text.
   */
  function resolveFromMessage(text, issue) {
    const msg = issue && issue.message ? issue.message : "";
    if (!msg) return null;

    // Wrong-context / extension issues: "The extension http://… is not allowed…"
    let m = msg.match(/The extension\s+(https?:\/\/\S+?)\s+is not allowed/i);
    if (!m) {
      m = msg.match(/Extension\s+'(https?:\/\/[^']+)'/i);
    }
    if (m) {
      const url = m[1].replace(/[.,;:)\]\s]+$/, "");
      const hit = findExtensionByUrl(text, url);
      if (hit) return hit;
    }

    // Profile issues — extract canonical from message (http(s), urn:, file:, whitespace, …)
    // e.g. "… in profile 'http://…/Patient|4.0.1', but found type…"
    // e.g. "Invalid profile. Failed to retrieve profile with url=urn:uuid:…"
    // e.g. "Profile reference 'file:///tmp/…' has not been checked…"
    m = msg.match(/in profile\s+'([^'|]+)(?:\|[^']*)?'/i);
    if (!m) {
      m = msg.match(/Failed to retrieve profile with url=\s*(.+?)\s*$/i);
    }
    if (!m) {
      m = msg.match(/profile with url=\s*(.+?)\s*$/i);
    }
    if (!m) {
      m = msg.match(/Profile reference\s+'([^']+)'/i);
    }
    if (m) {
      const url = m[1].replace(/[.,;:)\]\s]+$/g, "").trim();
      if (url) {
        const hit = findProfileUrl(text, url);
        if (hit) return hit;
      }
    }
    return null;
  }

  /** The "url" key of the root-level extension with that URL, else the "extension" key itself. */
  function findExtensionByUrl(text, url) {
    const nodeStart = skipWs(text, 0);
    if (text[nodeStart] !== "{") return null;
    const root = skipObject(text, nodeStart);
    if (root.end < 0) return null;
    const extProp = findProp(root.props, "extension");
    if (!extProp) return null;
    const arr = skipArray(text, extProp.valueStart);
    if (arr.end < 0) return null;
    for (let i = 0; i < arr.elements.length; i++) {
      const el = arr.elements[i];
      const elStart = skipWs(text, el.start);
      if (text[elStart] !== "{") continue;
      const obj = skipObject(text, elStart);
      if (obj.end < 0) continue;
      const urlProp = findProp(obj.props, "url");
      if (!urlProp) continue;
      const tok = readString(text, skipWs(text, urlProp.valueStart));
      if (tok && tok.value === url) {
        return rangeAtOffset(text, urlProp.keyStart, urlProp.keyEnd);
      }
    }
    // Fall back to the extension array key if URL not found
    return rangeAtOffset(text, extProp.keyStart, extProp.keyEnd);
  }

  /** The meta.profile entry for that canonical URL, else the nearest of "profile" / "meta". */
  function findProfileUrl(text, url) {
    const nodeStart = skipWs(text, 0);
    if (text[nodeStart] !== "{") return null;
    const root = skipObject(text, nodeStart);
    if (root.end < 0) return null;
    const metaProp = findProp(root.props, "meta");
    if (!metaProp) return null;
    const metaStart = skipWs(text, metaProp.valueStart);
    if (text[metaStart] !== "{") return null;
    const meta = skipObject(text, metaStart);
    if (meta.end < 0) return null;
    const profileProp = findProp(meta.props, "profile");
    if (!profileProp) {
      return rangeAtOffset(text, metaProp.keyStart, metaProp.keyEnd);
    }
    const arr = skipArray(text, profileProp.valueStart);
    if (arr.end < 0) {
      return rangeAtOffset(text, profileProp.keyStart, profileProp.keyEnd);
    }
    const want = (url || "").trim();
    const wantBase = want.split("|")[0];
    for (let i = 0; i < arr.elements.length; i++) {
      const el = arr.elements[i];
      const tok = readString(text, skipWs(text, el.start));
      if (!tok) continue;
      const got = (tok.value || "").trim();
      const gotBase = got.split("|")[0];
      // Match canonical with or without |version; tolerate whitespace in either side
      if (
        got === want ||
        got.indexOf(want + "|") === 0 ||
        want.indexOf(gotBase) === 0 ||
        gotBase === wantBase
      ) {
        return rangeAtOffset(text, tok.start, tok.end);
      }
    }
    return rangeAtOffset(text, profileProp.keyStart, profileProp.keyEnd);
  }

  // A minimal JSON scanner. JSON.parse cannot be used here because it throws away the offsets,
  // and the offsets are the whole point. Every function takes the offset to start at.
  // A failed scan is reported as end === -1 (readString returns null).

  /** Offset of the first non-whitespace character at or after i. */
  function skipWs(text, i) {
    while (i < text.length) {
      const c = text.charCodeAt(i);
      if (c === 32 || c === 9 || c === 10 || c === 13) i++;
      else break;
    }
    return i;
  }

  /** Reads the string literal starting at i: { value, start, end }. Escapes are not decoded. */
  function readString(text, i) {
    if (text[i] !== '"') return null;
    const start = i;
    i++;
    let out = "";
    while (i < text.length) {
      const c = text[i];
      if (c === "\\") {
        out += text[i + 1] || "";
        i += 2;
        continue;
      }
      if (c === '"') {
        return { value: out, end: i + 1, start: start };
      }
      out += c;
      i++;
    }
    return null;
  }

  /** Offset just past the JSON value starting at i. */
  function skipValue(text, i) {
    i = skipWs(text, i);
    const c = text[i];
    if (c === '"') {
      const s = readString(text, i);
      return s ? s.end : -1;
    }
    if (c === "{") return skipObject(text, i).end;
    if (c === "[") return skipArray(text, i).end;
    if (c === "t" || c === "f" || c === "n" || (c >= "0" && c <= "9") || c === "-") {
      while (i < text.length && /[^\s,}\]]/.test(text[i])) i++;
      return i;
    }
    return -1;
  }

  /**
   * Scans the object at i: { start, end, props }, where each prop is
   * { key, keyStart, keyEnd, valueStart, valueEnd }.
   */
  function skipObject(text, i) {
    i = skipWs(text, i);
    if (text[i] !== "{") return { end: -1 };
    const start = i;
    i++;
    i = skipWs(text, i);
    if (text[i] === "}") return { start: start, end: i + 1, props: [] };
    const props = [];
    while (i < text.length) {
      i = skipWs(text, i);
      const keyTok = readString(text, i);
      if (!keyTok) return { end: -1 };
      const keyStart = i;
      const keyEnd = keyTok.end;
      i = skipWs(text, keyTok.end);
      if (text[i] !== ":") return { end: -1 };
      i++;
      i = skipWs(text, i);
      const valueStart = i;
      const valueEnd = skipValue(text, i);
      if (valueEnd < 0) return { end: -1 };
      props.push({
        key: keyTok.value,
        keyStart: keyStart,
        keyEnd: keyEnd,
        valueStart: valueStart,
        valueEnd: valueEnd,
      });
      i = skipWs(text, valueEnd);
      if (text[i] === ",") {
        i++;
        continue;
      }
      if (text[i] === "}") return { start: start, end: i + 1, props: props };
      return { end: -1 };
    }
    return { end: -1 };
  }

  /** Scans the array at i: { start, end, elements }, each element { start, end }. */
  function skipArray(text, i) {
    i = skipWs(text, i);
    if (text[i] !== "[") return { end: -1 };
    const start = i;
    i++;
    i = skipWs(text, i);
    if (text[i] === "]") return { start: start, end: i + 1, elements: [] };
    const elements = [];
    while (i < text.length) {
      i = skipWs(text, i);
      const valueStart = i;
      const valueEnd = skipValue(text, i);
      if (valueEnd < 0) return { end: -1 };
      elements.push({ start: valueStart, end: valueEnd });
      i = skipWs(text, valueEnd);
      if (text[i] === ",") {
        i++;
        continue;
      }
      if (text[i] === "]") return { start: start, end: i + 1, elements: elements };
      return { end: -1 };
    }
    return { end: -1 };
  }

  /** Levenshtein distance; 99 when the lengths differ too much for the keys to be a typo of each other. */
  function editDistance(a, b) {
    if (a === b) return 0;
    const m = a.length;
    const n = b.length;
    if (Math.abs(m - n) > 2) return 99;
    const dp = new Array(n + 1);
    for (let j = 0; j <= n; j++) dp[j] = j;
    for (let i = 1; i <= m; i++) {
      let prev = dp[0];
      dp[0] = i;
      for (let j = 1; j <= n; j++) {
        const tmp = dp[j];
        const cost = a[i - 1] === b[j - 1] ? 0 : 1;
        dp[j] = Math.min(dp[j] + 1, dp[j - 1] + 1, prev + cost);
        prev = tmp;
      }
    }
    return dp[n];
  }

  /** The property whose key is a near miss of the wanted name (1–2 edits), e.g. "linkI" for "linkId". */
  function findClosestKey(props, wanted) {
    let best = null;
    let bestDist = 3;
    for (let i = 0; i < props.length; i++) {
      const d = editDistance(props[i].key.toLowerCase(), wanted.toLowerCase());
      if (d > 0 && d < bestDist) {
        bestDist = d;
        best = props[i];
      }
    }
    return best;
  }

  /**
   * Resolve a FHIRPath-like location against pretty-printed JSON.
   * For missing leaf properties, highlights a near-miss key (e.g. linkI) or the parent object.
   */
  function resolveLocationInJson(text, location) {
    const segments = parseFhirLocation(location);
    if (!segments) return null;

    let path = segments.slice();
    // FHIR paths are rooted at the resource type; JSON root is that resource.
    if (path.length && path[0].name === "Questionnaire") {
      path = path.slice(1);
    }

    const nodeStart = skipWs(text, 0);
    if (text[nodeStart] !== "{") return null;

    let current = skipObject(text, nodeStart);
    if (current.end < 0) return null;

    // Bare "Questionnaire" — caller may use message heuristics instead of root `{`.
    if (!path.length) {
      return null;
    }

    for (let s = 0; s < path.length; s++) {
      const seg = path[s];
      const isLast = s === path.length - 1;
      let prop = findProp(current.props, seg.name);

      if (!prop) {
        const near = findClosestKey(current.props, seg.name);
        if (near) {
          return rangeAtOffset(text, near.keyStart, near.keyEnd);
        }
        return rangeAtOffset(text, current.start, current.start + 1);
      }

      // FHIRPath "foo.extension" on a primitive → JSON "_foo.extension"
      if (!isLast && path[s + 1] && path[s + 1].name === "extension") {
        const valStart = skipWs(text, prop.valueStart);
        const ch = text[valStart];
        if (ch !== "{" && ch !== "[") {
          const underscore = findProp(current.props, "_" + seg.name);
          if (underscore) {
            prop = underscore;
          }
        }
      }

      if (seg.index != null) {
        const arr = skipArray(text, prop.valueStart);
        if (arr.end < 0 || !arr.elements[seg.index]) {
          return rangeAtOffset(text, prop.keyStart, prop.keyEnd);
        }
        const el = arr.elements[seg.index];
        if (isLast) {
          return rangeAtOffset(text, el.start, el.start + 1);
        }
        const next = skipWs(text, el.start);
        if (text[next] === "{") {
          current = skipObject(text, next);
          if (current.end < 0) return null;
          continue;
        }
        return null;
      }

      if (isLast) {
        return rangeAtOffset(text, prop.keyStart, prop.keyEnd);
      }

      const next = skipWs(text, prop.valueStart);
      if (text[next] === "{") {
        current = skipObject(text, next);
        if (current.end < 0) return null;
        continue;
      }
      if (text[next] === "[") {
        // Path like Questionnaire.item.linkId without [0] — use first element
        const arr = skipArray(text, next);
        if (arr.end < 0 || !arr.elements.length) {
          return rangeAtOffset(text, prop.keyStart, prop.keyEnd);
        }
        const el0 = arr.elements[0];
        const elStart = skipWs(text, el0.start);
        if (text[elStart] !== "{") return null;
        current = skipObject(text, elStart);
        if (current.end < 0) return null;
        continue;
      }
      // Primitive mid-path (e.g. leftover noise): highlight the property key
      return rangeAtOffset(text, prop.keyStart, prop.keyEnd);
    }
    return null;
  }

  /** Whether the line/column sent by the server points inside the document at all. */
  function hapiPositionLooksPlausible(issue, model) {
    if (issue.line == null || issue.column == null) return false;
    if (issue.line < 1 || issue.line > model.getLineCount()) return false;
    const lineLen = model.getLineLength(issue.line);
    if (issue.column < 1 || issue.column > lineLen + 1) return false;
    // HAPI often reports 1:<large-col> for missing-element errors on pretty JSON
    if (issue.line === 1 && model.getLineCount() > 1 && issue.column > 40) return false;
    return true;
  }

  /**
   * Best editor range for an issue: by its location path, else by clues in its message, else the
   * server's line/column, else the first character of the document.
   */
  function resolveIssuePosition(issue, text, model) {
    const fromPath = resolveLocationInJson(text, issue.location);
    if (fromPath) return fromPath;

    const fromMessage = resolveFromMessage(text, issue);
    if (fromMessage) return fromMessage;

    if (hapiPositionLooksPlausible(issue, model)) {
      return {
        line: issue.line,
        column: issue.column,
        endLine: issue.line,
        endColumn: Math.min(issue.column + 1, model.getLineLength(issue.line) + 1),
      };
    }

    return { line: 1, column: 1, endLine: 1, endColumn: 2 };
  }

  return { resolveIssuePosition: resolveIssuePosition };
})();
