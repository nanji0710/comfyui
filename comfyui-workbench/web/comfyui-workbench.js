import { app } from "../../scripts/app.js";
import { api } from "../../scripts/api.js";

const AUTO_CHECK = /^(text|prompt|positive|negative|seed|width|height|batch_size|image)$/i;
const KIND_LABEL = { text: "文本", number: "数值", bool: "开关", select: "下拉", image: "图片" };

let dialogItems = [];
let dialogSource = "__current__";
let dialogSourceKey = "";
let publishedMap = {};
let dialogOutput = null;
let dialogTempGraph = null;

function allNodes() {
  const graph = app.graph || app.rootGraph;
  return graph?._nodes || [];
}

function widgetKind(widget) {
  const type = widget?.type;
  if (type === "text" || type === "customtext") return "text";
  if (type === "number" || type === "slider") return "number";
  if (type === "toggle") return "bool";
  if (type === "combo") return widget.name === "image" ? "image" : "select";
  return null;
}

function eligibleWidgets(node) {
  return (node.widgets || []).filter((widget) => {
    if (!widget || !widget.name) return false;
    if (widget.name === "control_after_generate") return false;
    if (widget.name === "filename_prefix") return false;
    return widgetKind(widget) !== null;
  });
}

function describe(node, widget) {
  const kind = widgetKind(widget);
  return {
    key: `${node.id}.${widget.name}`,
    node: String(node.id),
    input: widget.name,
    label: `${node.title || "节点"} · ${widget.name}`,
    nodeTitle: node.title || `节点 ${node.id}`,
    type: kind,
    default: widget.value,
    min: widget.options?.min,
    max: widget.options?.max,
    step: widget.options?.step,
    options: Array.isArray(widget.options?.values) ? widget.options.values : undefined,
    multiline: Boolean(widget.options?.multiline),
    integer: kind === "number" && Number.isInteger(widget.value),
    random: kind === "number" && /seed/i.test(widget.name),
  };
}

function collectCandidatesFrom(nodes) {
  const items = [];
  for (const node of nodes) {
    for (const widget of eligibleWidgets(node)) {
      const spec = describe(node, widget);
      items.push({ spec, checked: AUTO_CHECK.test(widget.name) });
    }
  }
  return items;
}

function collectCandidates() {
  return collectCandidatesFrom(allNodes());
}

async function buildPromptFromFile(name) {
  const response = await api.fetchApi(`/workbench/api/workflows/${encodeURIComponent(name)}`);
  const data = await response.json();
  if (!data.ok) throw new Error(data.error || "读取工作流失败");

  const LGraphCtor = window.LGraph || window.LiteGraph?.LGraph;
  if (typeof LGraphCtor !== "function") {
    throw new Error("当前 ComfyUI 前端不支持离线解析工作流，请先在画布中打开它再发布");
  }

  const graph = new LGraphCtor();
  graph.configure(data.workflow);

  const registry = window.LiteGraph?.registered_node_types;
  if (registry) {
    const missing = [];
    for (const node of data.workflow.nodes || []) {
      if (node.type && !(node.type in registry)) missing.push(node.type);
    }
    if (missing.length) {
      throw new Error(`缺少节点类型：${[...new Set(missing)].slice(0, 5).join("、")}`);
    }
  }

  const { output } = await app.graphToPrompt(graph);
  return { graph, output };
}

function toast(message, isError = false) {
  const el = document.createElement("div");
  el.textContent = message;
  Object.assign(el.style, {
    position: "fixed",
    left: "50%",
    bottom: "120px",
    transform: "translateX(-50%)",
    maxWidth: "80vw",
    padding: "10px 16px",
    borderRadius: "10px",
    fontSize: "13px",
    lineHeight: "1.4",
    color: "#fff",
    background: isError ? "rgba(190,40,40,.95)" : "rgba(30,30,30,.95)",
    border: "1px solid rgba(255,255,255,.15)",
    zIndex: 100002,
    whiteSpace: "pre-wrap",
    pointerEvents: "none",
  });
  document.body.appendChild(el);
  setTimeout(() => el.remove(), isError ? 5000 : 3200);
}

function injectStyles() {
  if (document.getElementById("wb-style")) return;
  const style = document.createElement("style");
  style.id = "wb-style";
  style.textContent = `
    #wb-overlay{position:fixed;inset:0;background:rgba(0,0,0,.62);z-index:100001;display:flex;align-items:center;justify-content:center;padding:20px}
    #wb-panel{width:min(560px,94vw);max-height:86vh;display:flex;flex-direction:column;background:rgba(26,26,38,.94);border:1px solid rgba(255,255,255,.08);border-radius:14px;color:#e8e8ee;font:13px/1.5 -apple-system,"Segoe UI","Microsoft YaHei",sans-serif;box-shadow:0 18px 60px rgba(0,0,0,.55)}
    #wb-panel header{padding:16px 18px 12px;border-bottom:1px solid #2b2b33}
    #wb-panel header h2{margin:0;font-size:15px;font-weight:600}
    #wb-panel header p{margin:4px 0 0;font-size:12px;color:#9a9aa6}
    #wb-body{padding:14px 18px;overflow:auto}
    .wb-field{display:flex;align-items:center;gap:10px;margin-bottom:12px}
    .wb-field label{flex:none;width:64px;color:#9a9aa6}
    .wb-field input,.wb-field select{flex:1;min-width:0;padding:8px 10px;border:1px solid #33333d;border-radius:8px;background:#131317;color:#e8e8ee;font:inherit}
    .wb-tools{display:flex;gap:8px;margin:2px 0 10px}
    .wb-hint{margin:-6px 0 10px 74px;font-size:12px;color:#7f7f8c}
    .wb-hint-update{color:#7fb0ff}
    .wb-tip{margin:12px 0 0;font-size:12px;color:#7f7f8c;line-height:1.5}
    .wb-tools button{padding:4px 10px;border:1px solid #33333d;border-radius:7px;background:#22222a;color:#c9c9d4;font-size:12px;cursor:pointer}
    .wb-group{margin-bottom:10px;border:1px solid #2b2b33;border-radius:10px;overflow:hidden}
    .wb-group-title{padding:7px 10px;background:#22222a;color:#b9b9c6;font-size:12px;font-weight:600}
    .wb-row{display:flex;align-items:center;gap:9px;padding:7px 10px;border-top:1px solid #26262e;cursor:pointer}
    .wb-row:hover{background:#202028}
    .wb-row input{width:15px;height:15px;flex:none}
    .wb-row .wb-name{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
    .wb-row .wb-kind{flex:none;font-size:11px;color:#7f7f8c;border:1px solid #33333d;border-radius:5px;padding:1px 6px}
    #wb-panel footer{display:flex;justify-content:flex-end;gap:10px;padding:12px 18px;border-top:1px solid #2b2b33}
    #wb-panel footer button{padding:8px 16px;border-radius:9px;font:inherit;cursor:pointer}
    #wb-cancel{background:#26262e;border:1px solid #33333d;color:#c9c9d4}
    #wb-ok{background:linear-gradient(180deg,#93a0ff,#7b8cff);border:none;color:#0b1020;font-weight:700}
    #wb-ok:disabled{opacity:.5;cursor:default}
    .wb-empty{padding:24px 10px;text-align:center;color:#8a8a96}
  `;
  document.head.appendChild(style);
}

function buildList() {
  const list = document.getElementById("wb-list");
  if (!list) return;
  if (!dialogItems.length) {
    list.innerHTML = '<div class="wb-empty">这个工作流没有可暴露的参数</div>';
    return;
  }

  const groups = new Map();
  dialogItems.forEach((item, index) => {
    if (!groups.has(item.spec.nodeTitle)) groups.set(item.spec.nodeTitle, []);
    groups.get(item.spec.nodeTitle).push({ item, index });
  });

  let html = "";
  for (const [title, rows] of groups) {
    html += `<div class="wb-group"><div class="wb-group-title">${escapeHtml(title)}</div>`;
    for (const { item, index } of rows) {
      html += `
        <label class="wb-row">
          <input type="checkbox" data-idx="${index}" ${item.checked ? "checked" : ""} />
          <span class="wb-name">${escapeHtml(item.spec.input)}</span>
          <span class="wb-kind">${KIND_LABEL[item.spec.type] || item.spec.type}</span>
        </label>`;
    }
    html += "</div>";
  }
  list.innerHTML = html;
}

function escapeHtml(value) {
  return String(value ?? "").replace(/[&<>"']/g, (ch) => ({
    "&": "&amp;",
    "<": "&lt;",
    ">": "&gt;",
    '"': "&quot;",
    "'": "&#39;",
  }[ch]));
}

async function fetchWorkflowList() {
  try {
    const response = await api.fetchApi("/workbench/api/workflows");
    const data = await response.json();
    return data.ok ? data.workflows : [];
  } catch {
    return [];
  }
}

async function fetchTemplates() {
  try {
    const response = await api.fetchApi("/workbench/api/templates");
    const data = await response.json();
    return data.ok ? data.templates : [];
  } catch {
    return [];
  }
}

const AUTO_SYNC_POLL_MS = 5000;
const AUTO_SYNC_DEBOUNCE_MS = 3000;

let autoSyncEnabled = true;
let autoSyncTimer = null;
let autoSyncBusy = false;
let lastGraphSignature = "";
let lastSyncedSignature = "";

function graphSignature() {
  const nodes = app.graph?._nodes || [];
  const parts = nodes.map((node) => {
    const widgets = (node.widgets || [])
      .filter((widget) => widget && widget.name)
      .map((widget) => `${widget.name}=${String(widget.value)}`)
      .join(",");
    return `${node.id}:${node.type}:${node.mode}:${widgets}`;
  });
  parts.sort();
  const text = parts.join(";");
  let hash = 0;
  for (let i = 0; i < text.length; i += 1) {
    hash = (hash * 31 + text.charCodeAt(i)) | 0;
  }
  return `${nodes.length}:${hash}`;
}

function templateMatchesCanvas(template, canvasName) {
  if (!template || !canvasName) return false;
  const base = String(canvasName).replace(/\.json$/i, "");
  if (template.name === base) return true;
  const source = String(template.source || "").replace(/\.json$/i, "");
  return source === `canvas:${base}` || source === `file:${base}`;
}

async function runAutoSync() {
  autoSyncTimer = null;
  if (!autoSyncEnabled || autoSyncBusy) return;
  if (document.getElementById("wb-overlay")) return;

  const canvasName = app.graph?.name;
  console.debug("[workbench] auto-sync: canvasName=", canvasName);
  if (!canvasName) return;

  const templates = await fetchTemplates();
  const match = templates.find((template) => templateMatchesCanvas(template, canvasName));
  console.debug("[workbench] auto-sync: match=", match && match.name, "templates=", templates.map((t) => t.name));
  if (!match) return;

  const signature = graphSignature();
  if (signature === lastSyncedSignature) return;

  autoSyncBusy = true;
  setSyncLabel("⏳ 同步中…");
  try {
    const { output } = await app.graphToPrompt();
    const response = await api.fetchApi(`/workbench/api/templates/${match.id}/sync`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ prompt: output }),
    });
    const data = await response.json();
    if (!response.ok || !data.ok) {
      setSyncLabel("⚠️ 同步失败");
      console.warn("[workbench] 自动同步失败：", data.error || response.status);
      return;
    }
    lastSyncedSignature = signature;
    setSyncLabel(`📱 已同步 ${syncTimeLabel()}`);
    if (data.changed) {
      toast(`已自动更新模板「${match.name}」`);
    }
  } catch (error) {
    setSyncLabel("⚠️ 同步失败");
    console.warn("[workbench] 自动同步异常：", error);
  } finally {
    autoSyncBusy = false;
  }
}

function startAutoSync() {
  api
    .fetchApi("/workbench/api/info")
    .then((response) => response.json())
    .then((data) => {
      autoSyncEnabled = data?.auto_sync !== false;
      lastSyncedSignature = graphSignature();
    })
    .catch(() => {});

  setInterval(() => {
    if (!autoSyncEnabled || autoSyncBusy || !app.graph) return;
    const signature = graphSignature();
    if (!signature || signature === lastGraphSignature) return;
    lastGraphSignature = signature;
    if (autoSyncTimer) clearTimeout(autoSyncTimer);
    autoSyncTimer = setTimeout(runAutoSync, AUTO_SYNC_DEBOUNCE_MS);
  }, AUTO_SYNC_POLL_MS);
}

function sourceKeyFor(value) {
  return value === "__current__" ? `canvas:${app.graph?.name || "未命名"}` : `file:${value}`;
}

const SELECTION_PREFIX = "wb_selection:";

function loadSavedSelection(sourceKey) {
  try {
    const raw = localStorage.getItem(SELECTION_PREFIX + sourceKey);
    if (!raw) return null;
    const list = JSON.parse(raw);
    return Array.isArray(list) ? new Set(list) : null;
  } catch {
    return null;
  }
}

function saveSelection(sourceKey, keys) {
  try {
    localStorage.setItem(SELECTION_PREFIX + sourceKey, JSON.stringify(keys));
  } catch {
    /* 隐私模式下写不了，忽略 */
  }
}

/** 有上次的勾选记录就恢复，没有就沿用默认正则 */
function applySavedSelection(sourceKey) {
  const saved = loadSavedSelection(sourceKey);
  if (!saved) return;
  for (const item of dialogItems) {
    item.checked = saved.has(item.spec.key);
  }
}

function setSyncLabel(text) {
  const button = document.getElementById("workbench-publish");
  if (button) button.textContent = text;
}

function syncTimeLabel() {
  const now = new Date();
  const pad = (value) => String(value).padStart(2, "0");
  return `${pad(now.getHours())}:${pad(now.getMinutes())}`;
}

function refreshPublishedHint() {
  const hint = document.getElementById("wb-pub-hint");
  const okButton = document.getElementById("wb-ok");
  if (!hint) return;
  const name = (document.getElementById("wb-name")?.value || "").trim();
  const existing = Object.values(publishedMap).find((template) => template.name === name) || publishedMap[dialogSourceKey];
  hint.textContent = existing
    ? `已发布过「${existing.name}」，发布会更新；手机端直接可用，不用重复发布`
    : "还没有发布过，将新建模板（发布一次即可，重启 ComfyUI 也不会丢）";
  hint.className = existing ? "wb-hint wb-hint-update" : "wb-hint";
  if (okButton) okButton.textContent = existing ? "更新" : "发布";
}

async function openDialog() {
  injectStyles();
  if (document.getElementById("wb-overlay")) return;

  const [workflows, templates] = await Promise.all([fetchWorkflowList(), fetchTemplates()]);
  publishedMap = {};
  for (const template of templates) {
    if (template.source) publishedMap[template.source] = template;
  }
  const currentName = app.graph?.name || "未命名工作流";
  const options = [
    `<option value="__current__">当前画布（${escapeHtml(currentName)}）</option>`,
    ...workflows.map((item) => `<option value="${escapeHtml(item.name)}">${escapeHtml(item.name)}</option>`),
  ].join("");

  const overlay = document.createElement("div");
  overlay.id = "wb-overlay";
  overlay.innerHTML = `
    <div id="wb-panel">
      <header>
        <h2>发布到工作台</h2>
        <p>发布当前画布「${escapeHtml(currentName)}」，再勾选手机上要改的参数</p>
      </header>
      <div id="wb-body">
        <div class="wb-field">
          <label>工作流</label>
          <select id="wb-source">${options}</select>
        </div>
        <div id="wb-pub-hint" class="wb-hint" style="margin-left:0"></div>
        <div class="wb-field">
          <label>模板名</label>
          <input id="wb-name" type="text" value="${escapeHtml(currentName)}" />
        </div>
        <div class="wb-tools">
          <button id="wb-all">全选</button>
          <button id="wb-none">清空</button>
          <button id="wb-common">只选常用</button>
        </div>
        <div id="wb-list"></div>
        <p class="wb-tip">要发布别的工作流，请先在 ComfyUI 里打开它，再点这里。</p>
      </div>
      <footer>
        <button id="wb-cancel">取消</button>
        <button id="wb-ok">发布</button>
      </footer>
    </div>`;
  document.body.appendChild(overlay);

  dialogSource = "__current__";
  dialogSourceKey = sourceKeyFor("__current__");
  dialogOutput = null;
  dialogTempGraph = null;
  dialogItems = collectCandidates();
  applySavedSelection(dialogSourceKey);
  buildList();
  refreshPublishedHint();

  const close = () => overlay.remove();

  overlay.addEventListener("click", (event) => {
    if (event.target === overlay) close();
  });
  document.getElementById("wb-cancel").addEventListener("click", close);
  document.getElementById("wb-name").addEventListener("input", refreshPublishedHint);

  document.getElementById("wb-source").addEventListener("change", async (event) => {
    const value = event.target.value;
    const list = document.getElementById("wb-list");
    const okButton = document.getElementById("wb-ok");

    if (value === "__current__") {
      dialogSource = "__current__";
      dialogSourceKey = sourceKeyFor("__current__");
      dialogOutput = null;
      dialogTempGraph = null;
      dialogItems = collectCandidates();
      applySavedSelection(dialogSourceKey);
      buildList();
      refreshPublishedHint();
      return;
    }

    list.innerHTML = '<div class="wb-empty">正在解析工作流…</div>';
    if (okButton) okButton.disabled = true;
    try {
      const { graph, output } = await buildPromptFromFile(value);
      dialogSource = value;
      dialogSourceKey = sourceKeyFor(value);
      dialogOutput = output;
      dialogTempGraph = graph;
      dialogItems = collectCandidatesFrom(graph._nodes || []);
      applySavedSelection(dialogSourceKey);
      buildList();
      const nameInput = document.getElementById("wb-name");
      if (nameInput) nameInput.value = value.replace(/\.json$/i, "").split("/").pop();
      refreshPublishedHint();
    } catch (error) {
      dialogOutput = null;
      dialogTempGraph = null;
      list.innerHTML = `<div class="wb-empty">解析失败：${escapeHtml(error.message || error)}<br />这类工作流请先在画布中打开，再用「当前画布」发布。</div>`;
    } finally {
      if (okButton) okButton.disabled = false;
    }
  });

  document.getElementById("wb-list").addEventListener("change", (event) => {
    const input = event.target;
    if (!input.matches('input[type="checkbox"]')) return;
    const index = Number(input.dataset.idx);
    if (dialogItems[index]) dialogItems[index].checked = input.checked;
  });

  const setAll = (mode) => {
    dialogItems.forEach((item) => {
      item.checked = mode === "all" ? true : mode === "none" ? false : AUTO_CHECK.test(item.spec.input);
    });
    buildList();
  };
  document.getElementById("wb-all").addEventListener("click", () => setAll("all"));
  document.getElementById("wb-none").addEventListener("click", () => setAll("none"));
  document.getElementById("wb-common").addEventListener("click", () => setAll("common"));

  document.getElementById("wb-ok").addEventListener("click", async () => {
    const okButton = document.getElementById("wb-ok");
    const name = document.getElementById("wb-name").value.trim();
    if (!name) {
      toast("先填一个模板名", true);
      return;
    }
    const selected = dialogItems.filter((item) => item.checked);
    if (!selected.length) {
      toast("至少勾选一个参数", true);
      return;
    }

    okButton.disabled = true;
    okButton.textContent = "发布中…";
    try {
      let output;
      if (dialogSource === "__current__") {
        ({ output } = await app.graphToPrompt());
      } else if (dialogOutput) {
        output = dialogOutput;
      } else {
        throw new Error("工作流还没有解析完成，请重新选择一次");
      }
      const params = [];
      let skipped = 0;
      for (const item of selected) {
        const apiNode = output?.[item.spec.node];
        if (!apiNode || !(item.spec.input in (apiNode.inputs || {}))) {
          skipped += 1;
          continue;
        }
        const { nodeTitle, ...spec } = item.spec;
        params.push(spec);
      }
      if (!params.length) throw new Error("选中的参数都无法映射到 API，换几个试试");

      const response = await api.fetchApi("/workbench/api/publish", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          name,
          prompt: output,
          manifest: { version: 1, params },
          source: dialogSourceKey,
        }),
      });
      const result = await response.json();
      if (!response.ok || !result.ok) throw new Error(result.error || `HTTP ${response.status}`);

      publishedMap[dialogSourceKey] = { id: result.id, name: result.name };
      saveSelection(dialogSourceKey, selected.map((item) => item.spec.key));
      close();
      toast(
        `已${result.created ? "发布" : "更新"}「${result.name}」，${result.params} 个参数${skipped ? `（跳过 ${skipped} 个无法映射的）` : ""}\n手机打开：/workbench`
      );
    } catch (error) {
      toast(`发布失败：${error?.message || error}`, true);
      okButton.disabled = false;
      refreshPublishedHint();
    }
  });
}

function createFloatingButton(id, text, top, handler) {
  if (document.getElementById(id)) return;
  const button = document.createElement("button");
  button.id = id;
  button.textContent = text;
  Object.assign(button.style, {
    position: "fixed",
    top: `${top}px`,
    right: "16px",
    zIndex: 100000,
    padding: "7px 12px",
    borderRadius: "8px",
    border: "1px solid rgba(255,255,255,.18)",
    background: "rgba(35,35,40,.92)",
    color: "#e8e8ea",
    fontSize: "12px",
    cursor: "pointer",
    boxShadow: "0 2px 10px rgba(0,0,0,.35)",
  });
  button.addEventListener("mouseenter", () => (button.style.background = "rgba(40,40,58,.95)"));
  button.addEventListener("mouseleave", () => (button.style.background = "rgba(22,22,32,.92)"));
  button.addEventListener("click", handler);
  document.body.appendChild(button);
}

const knownPendingDevices = new Set();

async function pollDevices() {
  try {
    const response = await api.fetchApi("/workbench/api/devices");
    const data = await response.json();
    if (!data.ok) return;
    const pending = (data.devices || []).filter((item) => item.status === "pending");
    for (const device of pending) {
      if (knownPendingDevices.has(device.id)) continue;
      knownPendingDevices.add(device.id);
      toast(`新设备请求连接：${device.name}\n打开「📋 管理」→ 设备授权 里点「允许」`);
    }
    for (const id of [...knownPendingDevices]) {
      if (!pending.some((device) => device.id === id)) knownPendingDevices.delete(id);
    }
  } catch {
    /* ignore */
  }
}

function startDeviceWatch() {
  pollDevices();
  setInterval(pollDevices, 8000);
}

function addFloatingButtons() {
  createFloatingButton("workbench-publish", "📱 发布到工作台", 64, () => openDialog());
  createFloatingButton("workbench-admin", "📋 管理", 104, () =>
    window.open(`${location.origin}/workbench/admin`, "_blank")
  );
}

app.registerExtension({
  name: "ComfyUI.Workbench",
  setup() {
    addFloatingButtons();
    startAutoSync();
    startDeviceWatch();
  },
});
