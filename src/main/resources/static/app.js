(function () {
  const DEBOUNCE_MS = 400;
  const MAX_BYTES = 2 * 1024 * 1024;
  const MONACO_BASE = "https://cdnjs.cloudflare.com/ajax/libs/monaco-editor/0.45.0/min/vs";
  let editor;
  let debounceTimer;
  let abortCtrl;
  let skipBlurValidate = false;
  let lastIssuePositions = [];
  let activeIssueIndex = -1;

  const defaultSample = `{
  "resourceType": "Questionnaire",
  "text": {
    "status": "generated",
    "div": "<div xmlns=\\"http://www.w3.org/1999/xhtml\\">Example Questionnaire</div>"
  },
  "status": "draft",
  "item": [
    {
      "linkId": "1",
      "type": "string",
      "text": "Example"
    }
  ]
}`;

  function el(id) {
    return document.getElementById(id);
  }

  function initIssuesPanel() {
    const box = el("issues");
    const bottomPanel = el("bottom-panel");
    if (!box) return;

    let issuePointerDown = null;

    if (bottomPanel) {
      bottomPanel.addEventListener("mousedown", function (e) {
        if (e.target.closest("#issues .issue")) {
          skipBlurValidate = true;
        }
      });
    }

    box.addEventListener("mousedown", function (e) {
      const row = e.target.closest(".issue");
      if (!row) {
        issuePointerDown = null;
        return;
      }
      issuePointerDown = { x: e.clientX, y: e.clientY, row: row };
    });

    box.addEventListener("click", function (e) {
      const row = e.target.closest(".issue");
      if (!row) return;

      // Allow highlight + copy: skip navigation when the user selected text or dragged.
      const selection = window.getSelection();
      if (selection && selection.toString().length > 0) {
        issuePointerDown = null;
        return;
      }
      if (issuePointerDown && issuePointerDown.row === row) {
        const dx = Math.abs(e.clientX - issuePointerDown.x);
        const dy = Math.abs(e.clientY - issuePointerDown.y);
        if (dx > 4 || dy > 4) {
          issuePointerDown = null;
          return;
        }
      }
      issuePointerDown = null;

      const index = Number(row.dataset.issueIndex);
      if (Number.isNaN(index) || !lastIssuePositions[index]) return;
      activeIssueIndex = index;
      focusIssueInEditor(lastIssuePositions[index], row);
    });

    box.addEventListener("keydown", function (e) {
      const row = e.target.closest(".issue");
      if (!row) return;
      if (e.key === "Enter" || e.key === " ") {
        e.preventDefault();
        const index = Number(row.dataset.issueIndex);
        if (Number.isNaN(index) || !lastIssuePositions[index]) return;
        activeIssueIndex = index;
        focusIssueInEditor(lastIssuePositions[index], row);
      }
    });
  }

  function initPanelResize() {
    const panel = el("bottom-panel");
    const handle = el("panel-resize-handle");
    if (!panel || !handle) return;

    let dragging = false;
    let startY = 0;
    let startHeight = 0;

    function onPointerMove(e) {
      if (!dragging) return;
      const delta = startY - e.clientY;
      const min = parseFloat(getComputedStyle(panel).minHeight) || 72;
      const max = Math.min(window.innerHeight * 0.7, window.innerHeight - 120);
      const next = Math.max(min, Math.min(max, startHeight + delta));
      panel.style.height = next + "px";
      if (editor) editor.layout();
    }

    function stopDrag() {
      if (!dragging) return;
      dragging = false;
      handle.classList.remove("active");
      document.body.style.cursor = "";
      document.body.style.userSelect = "";
      window.removeEventListener("pointermove", onPointerMove);
      window.removeEventListener("pointerup", stopDrag);
    }

    handle.addEventListener("pointerdown", function (e) {
      dragging = true;
      startY = e.clientY;
      startHeight = panel.getBoundingClientRect().height;
      handle.classList.add("active");
      document.body.style.cursor = "row-resize";
      document.body.style.userSelect = "none";
      window.addEventListener("pointermove", onPointerMove);
      window.addEventListener("pointerup", stopDrag);
      e.preventDefault();
    });
  }

  function setStatus(text, ok) {
    const s = el("status");
    s.textContent = text;
    s.className = ok === true ? "ok" : ok === false ? "bad" : "";
  }

  // HAPI ResultSeverityEnum: information, warning, error, fatal (no others)
  function normalizeSeverity(sev) {
    const l = String(sev || "unknown").toLowerCase();
    if (l === "information" || l === "info") return "information";
    if (l === "warning") return "warning";
    if (l === "error") return "error";
    if (l === "fatal") return "fatal";
    return "unknown";
  }

  function severityCssClass(sev) {
    return "sev-" + normalizeSeverity(sev);
  }

  function formatSeverityLabel(sev) {
    return normalizeSeverity(sev).toUpperCase();
  }

  function mapSeverity(sev) {
    const level = normalizeSeverity(sev);
    if (level === "error" || level === "fatal") return monaco.MarkerSeverity.Error;
    if (level === "warning") return monaco.MarkerSeverity.Warning;
    return monaco.MarkerSeverity.Info;
  }

  function issuesToMarkers(issues, model, text) {
    const source = text != null ? text : model.getValue();
    return issues.map(function (issue) {
      const pos = IssueLocator.resolveIssuePosition(issue, source, model);
      const msg = issue.message + (issue.location ? " — " + issue.location : "");
      return {
        severity: mapSeverity(issue.severity),
        message: msg,
        startLineNumber: pos.line,
        startColumn: pos.column,
        endLineNumber: pos.endLine,
        endColumn: pos.endColumn,
      };
    });
  }

  function focusIssueInEditor(pos, activeRow) {
    if (!editor || !pos || pos.line == null) return;

    const model = editor.getModel();
    if (!model) return;

    const line = Math.max(1, Math.min(pos.line, model.getLineCount()));
    const lineLen = model.getLineLength(line);
    const column = Math.max(1, Math.min(pos.column != null ? pos.column : 1, lineLen + 1));
    const endLine = Math.max(
      line,
      Math.min(pos.endLine != null ? pos.endLine : line, model.getLineCount()),
    );
    const endLineLen = model.getLineLength(endLine);
    let endColumn = Math.max(
      column + 1,
      Math.min(pos.endColumn != null ? pos.endColumn : column + 1, endLineLen + 1),
    );
    if (endLine === line && endColumn <= column) {
      endColumn = Math.min(column + 1, lineLen + 1);
    }

    const range = {
      startLineNumber: line,
      startColumn: column,
      endLineNumber: endLine,
      endColumn: endColumn,
    };

    editor.setSelection(range);
    editor.revealRangeInCenter(range);
    editor.focus();

    const box = el("issues");
    if (box) {
      box.querySelectorAll(".issue").forEach(function (row) {
        row.classList.toggle("issue-active", row === activeRow);
      });
    }
  }

  function renderIssueList(issues, model, text) {
    const box = el("issues");
    box.replaceChildren();
    if (!issues || !issues.length) {
      lastIssuePositions = [];
      activeIssueIndex = -1;
      return;
    }
    const source = text != null ? text : model ? model.getValue() : "";
    lastIssuePositions = issues.map(function (issue) {
      return model && source
        ? IssueLocator.resolveIssuePosition(issue, source, model)
        : { line: issue.line, column: issue.column };
    });
    if (activeIssueIndex >= issues.length) {
      activeIssueIndex = -1;
    }

    issues.forEach(function (issue, index) {
      const pos = lastIssuePositions[index];
      const row = document.createElement("div");
      row.className = "issue " + severityCssClass(issue.severity);
      row.dataset.issueIndex = String(index);
      row.setAttribute("role", "button");
      row.setAttribute("tabindex", "0");
      row.title = "Go to line " + pos.line;
      row.textContent =
        formatSeverityLabel(issue.severity) +
        " @ " +
        (pos.line != null ? pos.line : "?") +
        ":" +
        (pos.column != null ? pos.column : "?") +
        " — " +
        issue.message;
      if (index === activeIssueIndex) {
        row.classList.add("issue-active");
      }
      box.appendChild(row);
    });
  }

  function scheduleValidate() {
    if (el("optBlur").checked) return;
    clearTimeout(debounceTimer);
    debounceTimer = setTimeout(runValidate, DEBOUNCE_MS);
  }

  function runValidate() {
    const text = editor.getValue();
    const enc = new TextEncoder();
    if (enc.encode(text).length > MAX_BYTES) {
      setStatus("Payload exceeds 2 MiB limit.", false);
      monaco.editor.setModelMarkers(editor.getModel(), "fhir", [
        {
          severity: monaco.MarkerSeverity.Error,
          message: "Document exceeds maximum size for this demo.",
          startLineNumber: 1,
          startColumn: 1,
          endLineNumber: 1,
          endColumn: 2,
        },
      ]);
      renderIssueList([]);
      return;
    }

    // No client-side JSON.parse short-circuit: it can only report the first syntax error and
    // has no usable position, so malformed JSON goes to the server like everything else. The
    // server's recovering syntax checker returns every syntax error with a real line/column,
    // rendered below as markers/issues exactly like FHIR validation results.

    if (abortCtrl) abortCtrl.abort();
    abortCtrl = new AbortController();

    setStatus("Validating…", undefined);

    const params = buildTerminologyParams();
    const url =
      "/api/validate-questionnaire" + (params.toString() ? "?" + params.toString() : "");

    fetch(url, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: text,
      signal: abortCtrl.signal,
    })
      .then(function (r) {
        if (!r.ok) {
          return r.text().then(function (body) {
            throw new Error("HTTP " + r.status + (body ? ": " + body : ""));
          });
        }
        return r.json();
      })
      .then(function (data) {
        const model = editor.getModel();
        const issues = data.issues || [];
        monaco.editor.setModelMarkers(model, "fhir", issuesToMarkers(issues, model, text));
        const n = issues.length;
        setStatus(data.ok ? "Valid (" + n + " message(s))." : n + " issue(s).", data.ok);
        renderIssueList(issues, model, text);
      })
      .catch(function (err) {
        if (err.name === "AbortError") return;
        setStatus("Request failed: " + err.message, false);
      });
  }

  function buildTerminologyParams() {
    const params = new URLSearchParams();
    const select = el("terminologyServer");
    const custom = el("terminologyUrl");
    if (!select) return params;
    if (select.value === "custom") {
      const url = custom && custom.value ? custom.value.trim() : "";
      if (url) params.set("terminologyUrl", url);
      else params.set("terminologyServer", "none");
    } else if (select.value) {
      params.set("terminologyServer", select.value);
    }
    return params;
  }

  function syncCustomUrlVisibility() {
    const select = el("terminologyServer");
    const custom = el("terminologyUrl");
    if (!select || !custom) return;
    if (select.value === "custom") {
      custom.classList.remove("hidden");
    } else {
      custom.classList.add("hidden");
    }
  }

  function loadTerminologyServers() {
    const select = el("terminologyServer");
    if (!select) return Promise.resolve();
    return fetch("/api/terminology-servers")
      .then(function (r) {
        if (!r.ok) throw new Error("HTTP " + r.status);
        return r.json();
      })
      .then(function (servers) {
        select.replaceChildren();
        (servers || []).forEach(function (s) {
          const opt = document.createElement("option");
          opt.value = s.id;
          opt.textContent = s.label;
          if (s.url) opt.title = s.url;
          select.appendChild(opt);
        });
        const customOpt = document.createElement("option");
        customOpt.value = "custom";
        customOpt.textContent = "Custom URL…";
        select.appendChild(customOpt);
        if (!select.value) select.value = "none";
        syncCustomUrlVisibility();
      })
      .catch(function (err) {
        select.replaceChildren();
        const fallback = document.createElement("option");
        fallback.value = "none";
        fallback.textContent = "Local only (failed to load presets)";
        select.appendChild(fallback);
        setStatus("Could not load terminology servers: " + err.message, false);
      });
  }

  initPanelResize();
  initIssuesPanel();

  require.config({ paths: { vs: MONACO_BASE } });
  require(["vs/editor/editor.main"], function () {
    editor = monaco.editor.create(el("editor"), {
      value: defaultSample,
      language: "json",
      theme: "vs-dark",
      automaticLayout: true,
      minimap: { enabled: true },
      tabSize: 2,
    });

    editor.onDidChangeModelContent(scheduleValidate);

    el("optBlur").addEventListener("change", function () {
      if (!el("optBlur").checked) scheduleValidate();
    });

    el("btnValidate").addEventListener("click", runValidate);

    el("terminologyServer").addEventListener("change", function () {
      syncCustomUrlVisibility();
      scheduleValidate();
    });
    el("terminologyUrl").addEventListener("change", scheduleValidate);
    el("terminologyUrl").addEventListener("keydown", function (e) {
      if (e.key === "Enter") {
        e.preventDefault();
        runValidate();
      }
    });

    editor.onDidBlurEditorWidget(function () {
      if (skipBlurValidate) {
        skipBlurValidate = false;
        return;
      }
      if (el("optBlur").checked) runValidate();
    });

    loadTerminologyServers().then(function () {
      runValidate();
    });
  });
})();
