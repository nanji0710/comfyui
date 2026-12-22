import { app } from "../../scripts/app.js";
import { api } from "../../scripts/api.js";

const AUTO_CHECK = /^(text|prompt|positive|negative|seed|width|height|batch_size|image)$/i;
const KIND_LABEL = { text: "文本", number: "数值", bool: "开关", select: "下拉", image: "图片" };
/* 手机端会把采样/模型/分块这类参数折进「高级参数」；判定跟 mobile/app.js 的 ADVANCED_PATTERN 保持一致 */
const ADVANCED_PATTERN =
  /(sampler|scheduler|cfg|sampling|shift|weight_dtype|unet|clip_name|lora|strength|vae_name|tile_|mask_blur|seam_fix|mode_type|force_uniform|tiled_decode|vram_threshold|cleaning_interval|strict_mode|batch_size|loader)/i;

/* 悬浮入口：优先贴在右上角工具条下方，找不到就回退到 WB_TOP */
const WB_TOP = 64;
const WB_RIGHT = 16;
const WB_GAP = 8;
const WB_LAYOUT_RETRY_MS = [0, 400, 1200, 3000];
const WB_TOOLBAR_SELECTORS = [
  ".comfy-queue-btn",
  '[data-testid="queue-button"]',
  ".actionbar",
  '[data-testid="actionbar"]',
  ".comfy-menu",
  ".comfyui-menu",
  '[data-testid="topbar"]',
];

/* 主题判定：优先类名，其次读 ComfyUI 的 CSS 变量，最后看 body 背景 */
const THEME_BG_VARS = ["--comfy-menu-bg", "--bg-color", "--background", "--comfy-input-bg", "--card"];

const TOAST_MAX = 3;

let dialogItems = [];
let dialogSource = "__current__";
let dialogSourceKey = "";
let publishedMap = {};
let dialogOutput = null;
let dialogTempGraph = null;

function flattenNodes(nodes, path = [], out = [], seen = new Set()) {
  for (const node of nodes || []) {
    if (!node || seen.has(node)) continue;
    seen.add(node);
    const flatId = path.length ? `${path.join(":")}:${node.id}` : String(node.id);
    out.push({ node, id: flatId });
    const sub = node.subgraph || node._subgraph;
    if (sub) {
      flattenNodes(sub.nodes || sub._nodes || [], [...path, node.id], out, seen);
    }
  }
  return out;
}

function allNodes() {
  const graph = app.graph || app.rootGraph;
  return flattenNodes(graph?._nodes || []);
}

const IMAGE_FILE_EXT = /\.(?:png|jpe?g|webp|bmp|gif|tiff?|avif)$/i;

function isImageFileValue(value) {
  return typeof value === "string" && IMAGE_FILE_EXT.test(value.trim().split(/[?#]/, 1)[0]);
}

/* 参考图参数按实际控件识别，不依赖某个具体工作流或写死的节点名：
   - combo 选项包含图片文件（LoadImage 等）；
   - 控件名/节点标题表明是图片输入（image / image1 / image_1 / ref_image / 参考图…）；
   - 图片加载类节点上的 image/file 输入。 */
function isImageWidget(widget, node) {
  const rawType = String(widget?.type || "").toLowerCase();
  const name = String(widget?.name || "").toLowerCase();
  if (!name || name === "upload" || rawType === "button") return false;
  let values = [];
  try {
    const raw = widget?.options?.values;
    values = Array.isArray(raw) ? raw.filter((item) => typeof item === "string" && item.trim()) : [];
  } catch {
    values = [];
  }
  if (values.length && values.every(isImageFileValue)) return true;
  const looksImageName =
    /(?:^|[._\-\s])(?:image|images|img|photo|picture)(?:[._\-\s]?(?:\d+|input|file|filename|path|name|url|src|data))*$/.test(name) ||
    /(?:^|[._\-\s])(?:ref|reference)[._\-\s]?(?:image|images|img|photo|picture)(?:[._\-\s]?\d+)?$/.test(name);
  if (looksImageName && (!values.length || values.every(isImageFileValue))) return true;
  const nodeType = String(node?.type || node?.comfyClass || "").toLowerCase();
  const nodeTitle = String(node?.title || "").toLowerCase();
  const imageLoader = nodeType.includes("loadimage") || nodeType.includes("imageload") || nodeType.includes("imageinput")
    || nodeTitle.includes("load image") || nodeTitle.includes("加载图像") || nodeTitle.includes("图片");
  return imageLoader && (name.includes("image") || name === "file");
}

function widgetKind(widget, node) {
  const type = String(widget?.type || "").toLowerCase();
  if (type === "button") return null;
  if (type === "text" || type === "customtext" || type === "string") return "text";
  if (type === "number" || type === "slider") return "number";
  if (type === "toggle" || type === "boolean") return "bool";
  if (type === "combo") return isImageWidget(widget, node) ? "image" : "select";
  if (type === "image") return "image";
  if (["imageupload", "image_upload", "imageinput", "image_input"].includes(type)) {
    return String(widget?.name || "").toLowerCase() === "upload" ? null : "image";
  }
  return null;
}

function eligibleWidgets(entry) {
  const { node } = entry;
  return (node.widgets || []).filter((widget) => {
    if (!widget || !widget.name) return false;
    if (widget.name === "control_after_generate") return false;
    if (widget.name === "filename_prefix") return false;
    return widgetKind(widget, node) !== null;
  });
}

function describe(entry, widget) {
  const { node, id } = entry;
  const kind = widgetKind(widget, node);
  return {
    key: `${id}.${widget.name}`,
    node: id,
    input: widget.name,
    label: `${node.title || "节点"} · ${widget.name}`,
    nodeTitle: node.title || `节点 ${id}`,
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

function collectEntries(entries) {
  const items = [];
  for (const entry of entries) {
    for (const widget of eligibleWidgets(entry)) {
      const spec = describe(entry, widget);
      items.push({ spec, checked: spec.type === "image" || AUTO_CHECK.test(widget.name) });
    }
  }
  return items;
}

function collectCandidatesFrom(nodes) {
  return collectEntries(flattenNodes(nodes));
}

function collectCandidates() {
  return collectEntries(allNodes());
}

function isAdvancedParam(spec) {
  if (!spec) return false;
  return ADVANCED_PATTERN.test(`${spec.input || ""} ${spec.key || ""} ${spec.label || ""}`);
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

/* ------------------------------------------------------------------ toast */

let toastHost = null;

function ensureToastHost() {
  if (toastHost && toastHost.isConnected) return toastHost;
  toastHost = document.createElement("div");
  toastHost.id = "wb-toasts";
  Object.assign(toastHost.style, {
    position: "fixed",
    left: "50%",
    bottom: "120px",
    transform: "translateX(-50%)",
    display: "flex",
    flexDirection: "column",
    alignItems: "center",
    gap: "8px",
    maxWidth: "80vw",
    zIndex: 100002,
    pointerEvents: "none",
  });
  document.body.appendChild(toastHost);
  return toastHost;
}

/* 多条 toast 纵向堆叠，最多 3 条；超出就丢弃最旧的一条 */
function toast(message, isError = false) {
  const host = ensureToastHost();
  const el = document.createElement("div");
  el.textContent = message;
  Object.assign(el.style, {
    maxWidth: "80vw",
    padding: "10px 16px",
    borderRadius: "10px",
    fontSize: "13px",
    lineHeight: "1.4",
    color: "#fff",
    background: isError ? "rgba(190,40,40,.95)" : "rgba(30,30,30,.95)",
    border: "1px solid rgba(255,255,255,.15)",
    boxShadow: "0 6px 24px rgba(0,0,0,.35)",
    whiteSpace: "pre-wrap",
    wordBreak: "break-word",
    pointerEvents: "none",
    opacity: "0",
    transform: "translateY(6px)",
    transition: "opacity .16s ease, transform .16s ease",
  });
  host.appendChild(el);
  requestAnimationFrame(() => {
    el.style.opacity = "1";
    el.style.transform = "translateY(0)";
  });
  while (host.children.length > TOAST_MAX) host.firstElementChild.remove();
  setTimeout(() => el.remove(), isError ? 5000 : 3200);
}

/* ------------------------------------------------------------------ 样式 */

function injectStyles() {
  if (document.getElementById("wb-style")) return;
  const style = document.createElement("style");
  style.id = "wb-style";
  style.textContent = `
    #wb-dock{position:fixed;z-index:100000;display:flex;flex-direction:column;align-items:flex-end;gap:8px;
      font:12px/1.4 -apple-system,"Segoe UI","Microsoft YaHei","PingFang SC",sans-serif;
      --wb-btn-bg:rgba(18,21,29,.94);--wb-btn-bg-hover:rgba(29,34,48,.98);--wb-btn-fg:#e9ecf4;
      --wb-btn-border:rgba(255,255,255,.13);--wb-btn-shadow:0 10px 28px rgba(0,0,0,.45);
      --wb-muted:#858d9f;--wb-ok:#43c98a;--wb-fail:#ff6b6b;--wb-busy:#ffa37a}
    #wb-dock[data-wb-theme="light"]{--wb-btn-bg:rgba(255,255,255,.96);--wb-btn-bg-hover:rgba(247,248,251,.98);--wb-btn-fg:#1f2430;
      --wb-btn-border:rgba(0,0,0,.14);--wb-btn-shadow:0 4px 14px rgba(0,0,0,.14);
      --wb-muted:#5d6470;--wb-ok:#1f7a45;--wb-fail:#b3392f;--wb-busy:#c2410c}
    #wb-dock .wb-btn{padding:7px 12px;border-radius:9px;border:1px solid var(--wb-btn-border);
      background:var(--wb-btn-bg);color:var(--wb-btn-fg);font:inherit;cursor:pointer;box-shadow:var(--wb-btn-shadow)}
    #wb-dock .wb-btn:hover{background:var(--wb-btn-bg-hover)}
    #wb-dock .wb-btn:focus-visible,#workbench-sync-status:focus-visible{outline:2px solid #ff7a45;outline-offset:2px}
    #wb-publish-wrap{display:flex;flex-direction:column;align-items:flex-end;gap:2px}
    #workbench-sync-status{max-width:180px;padding:0 2px;border:none;background:none;cursor:pointer;
      font:10px/1.2 -apple-system,"Segoe UI","Microsoft YaHei",sans-serif;color:var(--wb-muted);
      overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
    #workbench-sync-status[data-state="ok"]{color:var(--wb-ok)}
    #workbench-sync-status[data-state="busy"]{color:var(--wb-busy)}
    #workbench-sync-status[data-state="fail"]{color:var(--wb-fail)}
    #wb-overlay{position:fixed;inset:0;background:rgba(5,6,9,.72);z-index:100001;display:flex;align-items:center;justify-content:center;padding:20px;
      --wb-bg:#12151d;--wb-bg-2:#171b25;--wb-bg-3:#1d2230;--wb-input:#0d1017;--wb-line:rgba(255,255,255,.075);--wb-line-2:rgba(255,255,255,.14);
      --wb-text:#e9ecf4;--wb-text-2:#b6bccb;--wb-muted:#858d9f;--wb-faint:#5f6779;--wb-accent:#ff7a45;--wb-accent-2:#ffa37a;
      --wb-ok:#43c98a;--wb-warn:#f0b45a;--wb-bad:#ff6b6b}
    #wb-panel{width:min(720px,94vw);max-height:88vh;display:flex;flex-direction:column;background:var(--wb-bg);border:1px solid var(--wb-line-2);border-radius:20px;color:var(--wb-text);font:13px/1.5 -apple-system,"Segoe UI","Microsoft YaHei","PingFang SC",sans-serif;box-shadow:0 40px 90px -30px rgba(0,0,0,.85),0 0 0 1px rgba(255,255,255,.03) inset;overflow:hidden}
    #wb-panel header{padding:18px 22px 14px;border-bottom:1px solid var(--wb-line);display:flex;align-items:flex-start;justify-content:space-between;gap:12px}
    #wb-panel header h2{margin:0;font-size:17px;font-weight:700;letter-spacing:-.01em;display:flex;align-items:center;gap:9px}
    #wb-panel header p{margin:4px 0 0;font-size:12px;color:var(--wb-muted)}
    #wb-close{flex:none;min-height:30px;padding:0 11px;border-radius:8px;border:1px solid var(--wb-line-2);background:var(--wb-bg-2);color:var(--wb-text-2);font:inherit;font-size:12px;font-weight:600;cursor:pointer}
    #wb-close:hover{background:var(--wb-bg-3);color:var(--wb-text)}
    #wb-body{padding:16px 22px 18px;overflow:auto}
    .wb-row-2{display:grid;grid-template-columns:1fr 1fr;gap:12px;margin-bottom:12px}
    .wb-field{display:flex;flex-direction:column;gap:5px;margin-bottom:12px;min-width:0}
    .wb-row-2 .wb-field{margin-bottom:0}
    .wb-field label{font-size:11.5px;color:var(--wb-muted)}
    .wb-field input,.wb-field select{width:100%;min-width:0;height:36px;padding:0 11px;border:1px solid var(--wb-line-2);border-radius:10px;background:var(--wb-input);color:var(--wb-text);font:inherit;font-size:12.5px;outline:none}
    .wb-field select{appearance:none;-webkit-appearance:none;padding-right:30px;background-image:url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='12' height='12' viewBox='0 0 24 24' fill='none' stroke='%23858d9f' stroke-width='2.4' stroke-linecap='round' stroke-linejoin='round'%3E%3Cpolyline points='6 9 12 15 18 9'/%3E%3C/svg%3E");background-repeat:no-repeat;background-position:right 10px center}
    .wb-field input:focus,.wb-field select:focus{border-color:var(--wb-accent);box-shadow:0 0 0 3px rgba(255,122,69,.14)}
    .wb-hint{margin:-4px 0 12px;font-size:12px;color:var(--wb-muted)}
    .wb-hint-update{color:var(--wb-accent-2)}
    .wb-toggle-row{display:flex;align-items:center;gap:10px;padding:11px 13px;border-radius:12px;background:var(--wb-bg-2);border:1px solid var(--wb-line);margin:0 0 14px}
    .wb-toggle-row .wb-toggle-txt{flex:1;min-width:0}
    .wb-toggle-row .wb-toggle-txt b{display:block;font-size:12.5px;font-weight:600;color:var(--wb-text)}
    .wb-toggle-row .wb-toggle-txt small{display:block;font-size:11px;color:var(--wb-muted)}
    .wb-toggle{display:flex;align-items:center;gap:8px;color:var(--wb-text-2);font-size:12px;cursor:pointer}
    .wb-toggle input{width:16px;height:16px;accent-color:var(--wb-accent);flex:none;margin:0}
    .wb-search-row{display:flex;align-items:center;gap:8px;margin:2px 0 10px}
    .wb-search-row input{flex:1;min-width:0;height:36px;padding:0 11px;border:1px solid var(--wb-line-2);border-radius:10px;background:var(--wb-input);color:var(--wb-text);font:inherit;font-size:12.5px;outline:none}
    .wb-search-row input:focus{border-color:var(--wb-accent);box-shadow:0 0 0 3px rgba(255,122,69,.14)}
    .wb-count{flex:none;font-size:12px;color:var(--wb-muted)}
    .wb-tools{display:flex;align-items:center;gap:6px;margin:2px 0 12px;flex-wrap:wrap}
    .wb-legend{margin-left:auto;font-size:11px;color:var(--wb-faint);display:inline-flex;align-items:center;gap:5px}
    .wb-tip{margin:12px 0 0;font-size:11.5px;color:var(--wb-faint);line-height:1.6}
    .wb-tools button{height:30px;padding:0 10px;border:1px solid var(--wb-line-2);border-radius:8px;background:var(--wb-bg-2);color:var(--wb-text);font:inherit;font-size:12px;font-weight:600;cursor:pointer}
    .wb-tools button:hover{background:var(--wb-bg-3)}
    .wb-group{margin-bottom:10px;border:1px solid var(--wb-line);border-radius:12px;overflow:hidden;background:var(--wb-bg-2)}
    .wb-group-title{padding:8px 13px;background:var(--wb-bg-3);color:var(--wb-text-2);font-size:12px;font-weight:700;display:flex;align-items:center;justify-content:space-between}
    .wb-row{display:flex;align-items:center;gap:10px;padding:9px 13px;border-top:1px solid var(--wb-line);cursor:pointer}
    .wb-row:hover{background:rgba(255,255,255,.025)}
    .wb-row input{width:16px;height:16px;accent-color:var(--wb-accent);flex:none;margin:0}
    .wb-row .wb-name{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:12.5px}
    .wb-row .wb-kind{flex:none;font-size:11px;color:var(--wb-muted);border:1px solid var(--wb-line);border-radius:999px;padding:1px 8px;background:var(--wb-bg-3)}
    .wb-adv{flex:none;font-size:10.5px;color:var(--wb-warn);border:1px solid rgba(240,180,90,.36);border-radius:999px;padding:1px 7px;background:rgba(240,180,90,.12)}
    #wb-panel footer{display:flex;justify-content:space-between;align-items:center;gap:10px;padding:14px 22px 16px;border-top:1px solid var(--wb-line);background:#0e1118}
    #wb-panel footer .wb-foot-note{font-size:11.5px;color:var(--wb-faint)}
    #wb-panel footer .wb-foot-actions{display:flex;gap:9px}
    #wb-panel footer button{height:40px;padding:0 20px;border-radius:11px;font:inherit;font-size:13px;font-weight:600;cursor:pointer}
    #wb-cancel{background:var(--wb-bg-2);border:1px solid var(--wb-line-2);color:var(--wb-text)}
    #wb-cancel:hover{background:var(--wb-bg-3)}
    #wb-ok{background:var(--wb-accent);border:none;color:#1a0d06;font-weight:700}
    #wb-ok:hover{background:var(--wb-accent-2)}
    #wb-ok:disabled{opacity:.45;cursor:default}
    .wb-empty{padding:24px 10px;text-align:center;color:var(--wb-muted)}
    @media (max-width:640px){
      #wb-overlay{padding:10px}
      #wb-panel{width:100%;max-height:92vh;border-radius:16px}
      #wb-panel header,#wb-body,#wb-panel footer{padding-left:14px;padding-right:14px}
      .wb-row-2{grid-template-columns:1fr}
      #wb-panel footer{flex-wrap:wrap}
    }
  `;
  document.head.appendChild(style);
}

/* ------------------------------------------------------------------ 参数列表 */

function matchesSearch(item, query) {
  if (!query) return true;
  const spec = item.spec;
  return `${spec.nodeTitle} ${spec.input} ${spec.label}`.toLowerCase().includes(query);
}

function updateSelectionCount() {
  const el = document.getElementById("wb-count");
  if (!el) return;
  const selected = dialogItems.filter((item) => item.checked).length;
  const advanced = dialogItems.filter((item) => item.checked && isAdvancedParam(item.spec)).length;
  el.textContent = `已选 ${selected} / ${dialogItems.length}${advanced ? ` · 高级 ${advanced}` : ""}`;
}

function buildList() {
  const list = document.getElementById("wb-list");
  if (!list) return;
  if (!dialogItems.length) {
    list.innerHTML = '<div class="wb-empty">这个工作流没有可暴露的参数</div>';
    updateSelectionCount();
    return;
  }

  const query = (document.getElementById("wb-search")?.value || "").trim().toLowerCase();
  const visible = [];
  dialogItems.forEach((item, index) => {
    if (matchesSearch(item, query)) visible.push({ item, index });
  });
  if (!visible.length) {
    list.innerHTML = '<div class="wb-empty">没有匹配的参数，换个关键词试试</div>';
    updateSelectionCount();
    return;
  }

  const groups = new Map();
  for (const entry of visible) {
    if (!groups.has(entry.item.spec.nodeTitle)) groups.set(entry.item.spec.nodeTitle, []);
    groups.get(entry.item.spec.nodeTitle).push(entry);
  }

  let html = "";
  for (const [title, rows] of groups) {
    html += `<div class="wb-group"><div class="wb-group-title">${escapeHtml(title)}</div>`;
    for (const { item, index } of rows) {
      const advanced = isAdvancedParam(item.spec)
        ? '<span class="wb-adv" title="手机上会折叠进「高级参数」">高级</span>'
        : "";
      html += `
        <label class="wb-row">
          <input type="checkbox" data-idx="${index}" ${item.checked ? "checked" : ""} />
          <span class="wb-name">${escapeHtml(item.spec.input)}</span>
          ${advanced}
          <span class="wb-kind">${KIND_LABEL[item.spec.type] || item.spec.type}</span>
        </label>`;
    }
    html += "</div>";
  }
  list.innerHTML = html;
  updateSelectionCount();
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

/* 自动同步开关以 /workbench/api/config 为准；旧版本没有这个接口时退回 /api/info */
async function fetchConfig() {
  try {
    const response = await api.fetchApi("/workbench/api/config");
    const data = await response.json();
    if (data && data.ok !== false && data.config) return data.config;
  } catch {
    /* 继续尝试旧接口 */
  }
  try {
    const response = await api.fetchApi("/workbench/api/info");
    const data = await response.json();
    if (data && data.ok !== false) return { auto_sync: data.auto_sync !== false };
  } catch {
    /* 读不到就按开启处理 */
  }
  return null;
}

/* ------------------------------------------------------------------ 自动同步 */

const AUTO_SYNC_POLL_MS = 5000;
const AUTO_SYNC_DEBOUNCE_MS = 3000;

let autoSyncEnabled = true;
let autoSyncTimer = null;
let autoSyncBusy = false;
let lastGraphSignature = "";
let lastSyncedSignature = "";

/* unknown / ok / fail 三种结果，用来保证失败只提示一次 */
let lastSyncOutcome = "unknown";
let syncState = "idle";
let lastSyncError = "";
let lastSyncTime = "";

function graphSignature() {
  // 使用展平后的节点列表：子图（subgraph）内部的节点、控件和连线变化也必须触发同步。
  const entries = allNodes();
  const parts = entries.map(({ node, id }) => {
    const widgets = (node.widgets || [])
      .filter((widget) => widget && widget.name)
      .map((widget) => `${widget.name}=${String(widget.value)}`)
      .join(",");
    const inputs = (node.inputs || [])
      .map((input) => `${input?.name || ""}:${input?.link ?? ""}`)
      .join(",");
    const outputs = (node.outputs || [])
      .map((output) => `${output?.name || ""}:${output?.links ?? ""}`)
      .join(",");
    const subName = node.subgraph?.name || node._subgraph?.name || "";
    return `${id}:${node.type}:${node.mode}:${widgets}:${inputs}:${outputs}:${subName}`;
  });
  parts.sort();
  const text = parts.join(";");
  let hash = 0;
  for (let i = 0; i < text.length; i += 1) {
    hash = (hash * 31 + text.charCodeAt(i)) | 0;
  }
  return `${entries.length}:${hash}`;
}

function templateMatchesCanvas(template, canvasName) {
  if (!template || !canvasName) return false;
  const base = String(canvasName).replace(/\.json$/i, "");
  const source = String(template.source || "").replace(/\.json$/i, "");
  if (source) {
    return source === `canvas:${base}` || source === `file:${base}` || source.endsWith(`/${base}`);
  }
  return template.name === base;
}

function shorten(text, max) {
  const value = String(text || "");
  return value.length > max ? `${value.slice(0, max)}…` : value;
}

function syncTimeLabel() {
  const now = new Date();
  const pad = (value) => String(value).padStart(2, "0");
  return `${pad(now.getHours())}:${pad(now.getMinutes())}`;
}

function renderSyncStatus() {
  const el = document.getElementById("workbench-sync-status");
  if (!el) return;
  el.dataset.state = syncState;
  let text = autoSyncEnabled ? "自动同步开" : "自动同步关";
  if (syncState === "busy") text = "同步中";
  else if (syncState === "ok") text = `${lastSyncTime || syncTimeLabel()} 已同步`;
  else if (syncState === "fail") text = "同步失败";
  el.textContent = `● ${text}`;
  el.title = syncState === "fail" && lastSyncError ? `同步失败：${lastSyncError}` : "自动同步状态；点击查看最近一次失败原因";
}

function setSyncState(state, detail = {}) {
  if (state) syncState = state;
  if (detail.time) lastSyncTime = detail.time;
  if (detail.error) lastSyncError = String(detail.error);
  renderSyncStatus();
}

function showLastSyncInfo() {
  if (syncState === "fail" && lastSyncError) {
    toast(`最近一次自动同步失败：${lastSyncError}`, true);
    return;
  }
  if (syncState === "busy") {
    toast("正在同步画布改动，稍等一下…");
    return;
  }
  if (syncState === "ok") {
    toast(`最近一次自动同步：${lastSyncTime || "刚刚"} 成功`);
    return;
  }
  toast(autoSyncEnabled ? "自动同步已开启：画布改动会同步到对应模板" : "自动同步已关闭，可在发布弹窗里重新开启");
}

/* 失败只从「成功/未知」变成「失败」时提示一次，之后静默更新状态点 */
function noteSyncFailure(reason) {
  const shouldToast = lastSyncOutcome !== "fail";
  lastSyncOutcome = "fail";
  setSyncState("fail", { error: reason });
  if (!shouldToast) return;
  console.warn("[workbench] 自动同步失败：", reason);
  toast(`自动同步失败：${shorten(reason, 120)}`, true);
}

function noteSyncSuccess() {
  lastSyncOutcome = "ok";
  lastSyncError = "";
  const time = syncTimeLabel();
  lastSyncTime = time;
  setSyncState("ok", { time });
}

function applyAutoSyncEnabled(enabled) {
  autoSyncEnabled = enabled;
  lastGraphSignature = graphSignature();
  if (!enabled && autoSyncTimer) {
    clearTimeout(autoSyncTimer);
    autoSyncTimer = null;
  }
  setSyncState("idle");
}

async function runAutoSync(signatureOverride = "") {
  autoSyncTimer = null;
  if (!autoSyncEnabled || autoSyncBusy) return;
  if (document.getElementById("wb-overlay")) {
    lastGraphSignature = "";
    return;
  }

  const canvasName = app.graph?.name;
  if (!canvasName) return;

  const templates = await fetchTemplates();
  if (!templates.length) {
    // 读取失败/空列表时保留待同步标记，下一轮轮询会重试
    lastGraphSignature = "";
    return;
  }
  const match = templates.find((template) => templateMatchesCanvas(template, canvasName));
  if (!match) {
    lastGraphSignature = graphSignature();
    return;
  }

  const signature = signatureOverride || graphSignature();
  if (signature === lastSyncedSignature) return;

  autoSyncBusy = true;
  setSyncState("busy");
  try {
    const { output } = await app.graphToPrompt();
    const response = await api.fetchApi(`/workbench/api/templates/${match.id}/sync`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ prompt: output, base_hash: match.sync_hash || "" }),
    });
    const data = await response.json();
    if (!response.ok || !data.ok) {
      if (data.code === "conflict") {
        // 版本冲突时不要静默覆盖：保留当前画布，等用户手动发布或刷新后再同步。
        lastSyncedSignature = signature;
        noteSyncFailure(data.error || "模板版本冲突");
        return;
      }
      noteSyncFailure(data.error || `HTTP ${response.status}`);
      return;
    }
    match.sync_hash = data.sync_hash || match.sync_hash || "";
    lastSyncedSignature = signature;
    noteSyncSuccess();
    if (data.changed) {
      toast(`已自动更新模板「${match.name}」`);
    }
  } catch (error) {
    noteSyncFailure(error?.message || error);
  } finally {
    autoSyncBusy = false;
  }
}

function startAutoSync() {
  lastGraphSignature = graphSignature();
  fetchConfig().then((config) => {
    autoSyncEnabled = config ? config.auto_sync !== false : true;
    lastSyncedSignature = graphSignature();
    setSyncState("idle");
  });

  setInterval(() => {
    if (!autoSyncEnabled || autoSyncBusy || !app.graph) return;
    const signature = graphSignature();
    if (!signature || signature === lastSyncedSignature) return;
    if (signature === lastGraphSignature) return;
    lastGraphSignature = signature;
    if (autoSyncTimer) clearTimeout(autoSyncTimer);
    autoSyncTimer = setTimeout(() => runAutoSync(signature), AUTO_SYNC_DEBOUNCE_MS);
  }, AUTO_SYNC_POLL_MS);
}

/* ------------------------------------------------------------------ 发布弹窗 */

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

  const [workflows, templates, config] = await Promise.all([fetchWorkflowList(), fetchTemplates(), fetchConfig()]);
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
        <div>
          <h2>发布到工作台</h2>
          <p id="wb-sub">当前画布 · ${escapeHtml(currentName)}</p>
        </div>
        <button id="wb-close" type="button">关闭</button>
      </header>
      <div id="wb-body">
        <div class="wb-row-2">
          <div class="wb-field">
            <label for="wb-source">工作流</label>
            <select id="wb-source">${options}</select>
          </div>
          <div class="wb-field">
            <label for="wb-name">模板名</label>
            <input id="wb-name" type="text" value="${escapeHtml(currentName)}" />
          </div>
        </div>
        <div id="wb-pub-hint" class="wb-hint"></div>
        <div class="wb-toggle-row">
          <div class="wb-toggle-txt">
            <b>画布改动自动同步到模板</b>
            <small>仅管理员，改动约 3 秒后同步</small>
          </div>
          <label class="wb-toggle">
            <input id="wb-autosync" type="checkbox" />
          </label>
        </div>
        <div class="wb-search-row">
          <input id="wb-search" type="search" placeholder="搜索节点标题 / 参数名" />
          <span id="wb-count" class="wb-count">已选 0 / 0</span>
        </div>
        <div class="wb-tools">
          <button id="wb-all" title="勾选全部可发布参数">全选</button>
          <button id="wb-none" title="取消所有勾选">清空</button>
          <button id="wb-common" title="只勾选手机端最常用的参数：提示词 / 图片 / 尺寸 / 种子 / 批次">只选常用</button>
          <span class="wb-legend"><span class="wb-adv">高级</span> 手机上默认折叠</span>
        </div>
        <div id="wb-list"></div>
        <p class="wb-tip">下拉里选一个 .json 文件会直接解析发布；「当前画布」用的是画布当前内容，不用先保存。</p>
      </div>
      <footer>
        <span class="wb-foot-note">发布后手机上打开 /workbench 即可使用</span>
        <div class="wb-foot-actions">
          <button id="wb-cancel" type="button">取消</button>
          <button id="wb-ok" type="button">发布</button>
        </div>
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

  const autoInput = document.getElementById("wb-autosync");
  if (autoInput) {
    autoInput.checked = config ? config.auto_sync !== false : autoSyncEnabled;
    autoInput.addEventListener("change", async () => {
      const next = autoInput.checked;
      autoInput.disabled = true;
      try {
        const response = await api.fetchApi("/workbench/api/config", {
          method: "PATCH",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ auto_sync: next }),
        });
        const data = await response.json();
        if (!response.ok || !data.ok) throw new Error(data.error || `HTTP ${response.status}`);
        const actual = data.config?.auto_sync !== false;
        autoInput.checked = actual;
        applyAutoSyncEnabled(actual);
        toast(actual ? "已开启自动同步：画布改动会同步到已发布模板" : "已关闭自动同步");
      } catch (error) {
        autoInput.checked = !next;
        toast(`设置自动同步失败：${error?.message || error}`, true);
      } finally {
        autoInput.disabled = false;
      }
    });
  }

  const close = () => overlay.remove();

  overlay.addEventListener("click", (event) => {
    if (event.target === overlay) close();
  });
  document.getElementById("wb-cancel").addEventListener("click", close);
  document.getElementById("wb-close").addEventListener("click", close);
  document.getElementById("wb-name").addEventListener("input", refreshPublishedHint);
  document.getElementById("wb-search").addEventListener("input", () => buildList());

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
      const sub = document.getElementById("wb-sub");
      if (sub) sub.textContent = `当前画布 · ${currentName}`;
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
      const sub = document.getElementById("wb-sub");
      if (sub) sub.textContent = value;
    } catch (error) {
      dialogOutput = null;
      dialogTempGraph = null;
      dialogItems = [];
      updateSelectionCount();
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
    updateSelectionCount();
  });

  const setAll = (mode) => {
    dialogItems.forEach((item) => {
      item.checked = mode === "all" ? true : mode === "none" ? false : (item.spec.type === "image" || AUTO_CHECK.test(item.spec.input));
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
        `已${result.created ? "发布" : "更新"}「${result.name}」，${result.params} 个参数${skipped ? `（跳过 ${skipped} 个无法映射的）` : ""}\n手机上打开 /workbench 即可`
      );
    } catch (error) {
      toast(`发布失败：${error?.message || error}`, true);
      okButton.disabled = false;
      refreshPublishedHint();
    }
  });
}

/* ------------------------------------------------------------------ 悬浮入口 */

function parseCssColor(value) {
  if (!value) return null;
  const text = String(value).trim().toLowerCase();
  if (text === "transparent") return { r: 0, g: 0, b: 0, a: 0 };
  if (text.startsWith("#")) {
    const hex = text.slice(1);
    const expand = (part) => parseInt(part.length === 1 ? part + part : part, 16);
    if (hex.length === 3 || hex.length === 4) {
      return { r: expand(hex[0]), g: expand(hex[1]), b: expand(hex[2]), a: hex.length === 4 ? expand(hex[3]) / 255 : 1 };
    }
    if (hex.length === 6 || hex.length === 8) {
      return {
        r: parseInt(hex.slice(0, 2), 16),
        g: parseInt(hex.slice(2, 4), 16),
        b: parseInt(hex.slice(4, 6), 16),
        a: hex.length === 8 ? parseInt(hex.slice(6, 8), 16) / 255 : 1,
      };
    }
    return null;
  }
  const match = text.match(/^rgba?\(([^)]+)\)/);
  if (!match) return null;
  const parts = match[1].split(/[,\s/]+/).filter(Boolean);
  if (parts.length < 3) return null;
  const channel = (part) => (part.endsWith("%") ? Math.round((parseFloat(part) * 255) / 100) : Number(part));
  const alpha = parts[3] ? (parts[3].endsWith("%") ? parseFloat(parts[3]) / 100 : Number(parts[3])) : 1;
  const color = { r: channel(parts[0]), g: channel(parts[1]), b: channel(parts[2]), a: Number.isFinite(alpha) ? alpha : 1 };
  return [color.r, color.g, color.b].every(Number.isFinite) ? color : null;
}

/* CSS 变量可能写成 var(--background) 的链式引用，这里向下追几层 */
function resolveCssColor(styles, value, depth = 0) {
  if (!value || depth > 4) return null;
  const text = String(value).trim();
  const varMatch = text.match(/^var\(\s*(--[\w-]+)/);
  if (varMatch) return resolveCssColor(styles, styles.getPropertyValue(varMatch[1]), depth + 1);
  return parseCssColor(text);
}

function isLightColor(color) {
  if (!color || color.a < 0.35) return false;
  return (0.2126 * color.r + 0.7152 * color.g + 0.0722 * color.b) / 255 > 0.55;
}

function resolveThemeMode() {
  const body = document.body;
  const root = document.documentElement;
  if (!body || !root) return "dark";
  const classes = [...root.classList, ...body.classList];
  if (classes.includes("theme-light") || classes.includes("light")) return "light";
  if (classes.includes("theme-dark") || classes.includes("dark")) return "dark";
  for (const scope of [root, body]) {
    const styles = getComputedStyle(scope);
    for (const name of THEME_BG_VARS) {
      const color = resolveCssColor(styles, styles.getPropertyValue(name));
      if (color && color.a > 0.35) return isLightColor(color) ? "light" : "dark";
    }
  }
  /* 亮/暗调色板会给根元素写 color-scheme，CSS 变量解析不出来时用它兜底 */
  for (const scope of [root, body]) {
    const scheme = String(getComputedStyle(scope).colorScheme || "").toLowerCase();
    if (scheme.includes("light")) return "light";
    if (scheme.includes("dark")) return "dark";
  }
  const bodyBg = parseCssColor(getComputedStyle(body).backgroundColor);
  if (bodyBg && bodyBg.a > 0.35) return isLightColor(bodyBg) ? "light" : "dark";
  return "dark";
}

function applyDockTheme() {
  const dock = document.getElementById("wb-dock");
  if (!dock) return;
  const mode = resolveThemeMode();
  if (dock.dataset.wbTheme !== mode) dock.dataset.wbTheme = mode;
}

let themeRaf = 0;

function scheduleDockTheme() {
  if (themeRaf) return;
  themeRaf = requestAnimationFrame(() => {
    themeRaf = 0;
    applyDockTheme();
  });
}

let themeObserver = null;

function watchTheme() {
  if (themeObserver || !document.body) return;
  themeObserver = new MutationObserver(scheduleDockTheme);
  themeObserver.observe(document.body, { attributes: true, attributeFilter: ["class", "style"] });
  themeObserver.observe(document.documentElement, { attributes: true, attributeFilter: ["class", "style"] });
}

/* 只认「贴着右上角、又窄」的工具条：
   新版 ComfyUI 顶部菜单是横跨半个屏幕的长条，按 right>55% 会把按钮扔到屏幕中间，
   所以这里要求它的右边缘在屏幕 80% 以外、宽度不超过 320px。 */
function findRightToolbar() {
  const vw = window.innerWidth;
  const vh = window.innerHeight;
  for (const selector of WB_TOOLBAR_SELECTORS) {
    let el = null;
    try {
      el = document.querySelector(selector);
    } catch {
      el = null;
    }
    if (!el) continue;
    const rect = el.getBoundingClientRect();
    if (rect.width < 1 || rect.height < 1) continue;
    if (rect.width > 320) continue;
    if (rect.top > vh * 0.45) continue;
    if (rect.right < vw * 0.8) continue;
    return rect;
  }
  return null;
}

function layoutDock() {
  const dock = document.getElementById("wb-dock");
  if (!dock) return false;
  const rect = findRightToolbar();
  if (!rect) {
    dock.style.top = `${WB_TOP}px`;
    dock.style.right = `${WB_RIGHT}px`;
    return false;
  }
  dock.style.top = `${Math.round(rect.bottom + WB_GAP)}px`;
  dock.style.right = `${Math.max(WB_RIGHT, Math.round(window.innerWidth - rect.right))}px`;
  return true;
}

let layoutRetryTimer = null;
let layoutRetryIndex = 0;

/* 页面刚加载时工具条可能还没渲染，有限次重试；找到就停，不做常驻轮询 */
function scheduleDockLayout() {
  layoutRetryIndex = 0;
  if (layoutRetryTimer) clearTimeout(layoutRetryTimer);
  const tick = () => {
    if (!document.getElementById("wb-dock")) return;
    if (layoutDock()) return;
    if (layoutRetryIndex >= WB_LAYOUT_RETRY_MS.length - 1) return;
    layoutRetryIndex += 1;
    layoutRetryTimer = setTimeout(tick, WB_LAYOUT_RETRY_MS[layoutRetryIndex]);
  };
  layoutRetryTimer = setTimeout(tick, WB_LAYOUT_RETRY_MS[0]);
}

let resizeRaf = 0;

function watchResize() {
  window.addEventListener("resize", () => {
    if (resizeRaf) return;
    resizeRaf = requestAnimationFrame(() => {
      resizeRaf = 0;
      layoutDock();
    });
  });
}

function createDock() {
  if (document.getElementById("wb-dock")) return;
  const dock = document.createElement("div");
  dock.id = "wb-dock";
  dock.dataset.wbTheme = "dark";
  dock.style.top = `${WB_TOP}px`;
  dock.style.right = `${WB_RIGHT}px`;

  const publishWrap = document.createElement("div");
  publishWrap.id = "wb-publish-wrap";

  const publish = document.createElement("button");
  publish.id = "workbench-publish";
  publish.type = "button";
  publish.className = "wb-btn";
  publish.textContent = "📱 发布到工作台";
  publish.title = "选择工作流、勾选手机端可改参数，发布到 /workbench";
  publish.setAttribute("aria-label", "发布当前工作流到手机工作台");
  publish.addEventListener("click", () => openDialog());

  /* 按钮文字永远固定，同步状态单独放一行，避免入口语义被覆盖 */
  const status = document.createElement("button");
  status.id = "workbench-sync-status";
  status.type = "button";
  status.dataset.state = "idle";
  status.textContent = "● 自动同步开";
  status.title = "自动同步状态；点击查看最近一次失败原因";
  status.setAttribute("aria-label", "自动同步状态，点击查看最近一次错误");
  status.addEventListener("click", showLastSyncInfo);
  publishWrap.append(publish, status);

  const admin = document.createElement("button");
  admin.id = "workbench-admin";
  admin.type = "button";
  admin.className = "wb-btn";
  admin.textContent = "📋 管理";
  admin.title = "打开手机工作台管理页";
  admin.setAttribute("aria-label", "打开工作台管理页");
  admin.addEventListener("click", () => window.open(`${location.origin}/workbench/admin`, "_blank"));

  dock.append(publishWrap, admin);
  document.body.appendChild(dock);
  renderSyncStatus();
  applyDockTheme();
}

/* ------------------------------------------------------------------ 启动 */

/* /api/me 区分三类：admin 管理员、user 已登录普通账号、anonymous 未知/未登录。
   只有 200 且 admin=true 才显示发布与自动同步；其余（401/403、网络错误、未登录）一律保守当作 anonymous，
   只保留安全的管理入口，绝不向普通账号或未知状态暴露发布能力。 */
async function detectAdminRole() {
  try {
    const response = await api.fetchApi("/workbench/api/me");
    if (response.status !== 200) return "anonymous";
    const data = await response.json().catch(() => null);
    if (!data || data.ok === false) return "anonymous";
    // 首次管理员初始密码登录后服务端只开放改密接口：此时不能展示发布/自动同步，否则每个请求都会 403。
    if (data.password_change_required === true) return "anonymous";
    if (data.admin === true) return "admin";
    if (data.account) return "user";
    return "anonymous";
  } catch {
    return "anonymous";
  }
}

function createAdminEntryDock() {
  if (document.getElementById("wb-dock")) return;
  const dock = document.createElement("div");
  dock.id = "wb-dock";
  dock.dataset.wbTheme = "dark";
  dock.style.top = `${WB_TOP}px`;
  dock.style.right = `${WB_RIGHT}px`;
  const admin = document.createElement("button");
  admin.id = "workbench-admin";
  admin.type = "button";
  admin.className = "wb-btn";
  admin.textContent = "📋 管理";
  admin.title = "打开手机工作台管理页（需先登录管理员账号）";
  admin.setAttribute("aria-label", "打开工作台管理页");
  admin.addEventListener("click", () => window.open(`${location.origin}/workbench/admin`, "_blank"));
  dock.append(admin);
  document.body.appendChild(dock);
  applyDockTheme();
}

let booted = false;

async function boot() {
  if (booted) return;
  booted = true;

  const role = await detectAdminRole();
  if (role === "user") {
    console.info("[workbench] 当前账号不是管理员，隐藏画布发布入口");
    return;
  }

  injectStyles();
  if (role !== "admin") {
    createAdminEntryDock();
    watchTheme();
    watchResize();
    scheduleDockLayout();
    return;
  }
  createDock();
  watchTheme();
  watchResize();
  scheduleDockLayout();
  startAutoSync();
}

app.registerExtension({
  name: "ComfyUI.Workbench",
  setup() {
    boot();
  },
});
