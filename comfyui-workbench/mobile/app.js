// 装成 App 需要 service worker；只在安全上下文（HTTPS / 127.0.0.1）里能注册。
// 放在外部脚本里才能让 CSP 使用严格的 script-src 'self'。
if ("serviceWorker" in navigator) {
  navigator.serviceWorker.register("/workbench/sw.js", { scope: "/workbench/" }).catch(() => {});
}

const view = document.getElementById("view");
const titleEl = document.getElementById("title");
const backBtn = document.getElementById("back");
const actionbar = document.getElementById("actionbar");
const batchGroup = document.getElementById("batch");
const generateBtn = document.getElementById("generate");
const saveBtn = document.getElementById("save");
const tabbar = document.getElementById("tabbar");
const adminTab = document.getElementById("tab-admin");
const adminFrame = document.getElementById("admin-frame");
const viewer = document.getElementById("viewer");
const viewerScroll = document.getElementById("viewer-scroll");
const viewerImg = document.getElementById("viewer-img");
const viewerCaption = document.getElementById("viewer-caption");
const viewerSave = document.getElementById("viewer-save");
const viewerFav = document.getElementById("viewer-fav");
const compareBox = document.getElementById("compare");
const cmpA = document.getElementById("cmp-a");
const cmpB = document.getElementById("cmp-b");
const cmpSlider = document.getElementById("cmp-slider");
const viewerReuse = document.getElementById("viewer-reuse");

/* 外观：默认深色；可切换 深色 / 浅色 / 跟随系统（写入 localStorage） */
const THEME_KEY = "wb-mobile-theme";
const THEME_CYCLE = ["dark", "light", "system"];
function themePreference() {
  try {
    const saved = localStorage.getItem(THEME_KEY);
    return THEME_CYCLE.includes(saved) ? saved : "dark";
  } catch {
    return "dark";
  }
}
function themeLabel(pref) {
  return pref === "light" ? "浅色" : pref === "system" ? "跟随系统" : "深色";
}
function applyThemePreference(pref) {
  const resolved =
    pref === "light" || pref === "dark"
      ? pref
      : window.matchMedia && window.matchMedia("(prefers-color-scheme: dark)").matches
        ? "dark"
        : "light";
  document.documentElement.dataset.theme = resolved;
  const meta = document.querySelector('meta[name="theme-color"]');
  if (meta) meta.setAttribute("content", resolved === "dark" ? "#0F0F12" : "#F2F2F7");
}
applyThemePreference(themePreference());
if (window.matchMedia) {
  const themeMq = window.matchMedia("(prefers-color-scheme: dark)");
  const onThemeSystemChange = () => {
    if (themePreference() === "system") applyThemePreference("system");
  };
  if (themeMq.addEventListener) themeMq.addEventListener("change", onThemeSystemChange);
  else if (themeMq.addListener) themeMq.addListener(onThemeSystemChange);
}

const state = {
  templates: [],
  template: null,
  admin: false,
  limit: null,
  values: {},
  randomSeeds: {},
  pollTimer: null,
  tab: "templates",
  batch: 1,
  galleryItems: [],
  resultItems: [],
  activeRunId: null,
  queueRuns: [],
};

let passwordChangeRequired = false;
let passwordGateBusy = false;
let viewGeneration = 0;
let pollSerial = 0;

const PARAM_ORDER = { text: 0, image: 1 };

function textRank(param) {
  const label = String(param.label || "");
  if (label.includes("正向") || /positive/i.test(label)) return 0;
  if (label.includes("反向") || /negative/i.test(label)) return 1;
  return 2;
}

function orderParams(params) {
  return [...params].sort((a, b) => {
    const rankA = PARAM_ORDER[a.type] ?? 9;
    const rankB = PARAM_ORDER[b.type] ?? 9;
    if (rankA !== rankB) return rankA - rankB;
    if (a.type === "text" && b.type === "text") return textRank(a) - textRank(b);
    return 0;
  });
}

function textParamValue(wantNegative) {
  const params = state.template?.manifest?.params || [];
  for (const param of params) {
    if (param.type !== "text") continue;
    const label = param.label || "";
    const isNegative = label.includes("反向") || /negative/i.test(label);
    if (isNegative !== wantNegative) continue;
    const value = state.values[param.key];
    if (typeof value === "string" && value.trim()) return value;
  }
  return "";
}

function autoGrow(el) {
  el.style.height = "auto";
  el.style.height = `${Math.min(el.scrollHeight, 320)}px`;
}

function skeletonListMarkup(count = 4) {
  return `<div class="skeleton-list">${Array.from({ length: count }, () => '<div class="skeleton-card"></div>').join("")}</div>`;
}

function skeletonGridMarkup(count = 9) {
  return `<div class="skeleton-grid">${Array.from({ length: count }, () => '<div class="skeleton-tile"></div>').join("")}</div>`;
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

function apiError(response, data) {
  const error = new Error((data && data.error) || `HTTP ${response.status}`);
  error.status = response ? response.status : 0;
  error.code = (data && data.code) || "";
  error.data = data || {};
  return error;
}

function redirectToLoginOnce() {
  if (!navigator.onLine || window.__wbKicked) return;
  window.__wbKicked = true;
  // 会话失效时清掉离线 API 缓存，避免下一个登录账号看到上一个账号的缓存数据。
  if (window.caches) {
    caches.keys().then((keys) => keys.filter((key) => key.startsWith("workbench-data-")).forEach((key) => caches.delete(key))).catch(() => {});
  }
  location.href = "/workbench/";
}

function notePasswordGate(response, data) {
  if (
    (data && data.password_change_required === true) ||
    (data && data.code === "password_change_required") ||
    (response && response.status === 403 && data && data.error === "请先设置新密码")
  ) {
    passwordChangeRequired = true;
    showPasswordGate();
    return true;
  }
  return false;
}

async function request(path, options) {
  const response = await fetch(path, options);
  let data = {};
  try {
    data = await response.json();
  } catch {
    data = {};
  }
  if (response.status === 401) redirectToLoginOnce();
  notePasswordGate(response, data);
  if (!response.ok || data.ok === false) {
    throw apiError(response, data);
  }
  return data;
}

function stopLimitPoll() {
  if (limitTimer) {
    clearInterval(limitTimer);
    limitTimer = null;
  }
}

function stopPerfPoll() {
  if (perfTimer) {
    clearInterval(perfTimer);
    perfTimer = null;
  }
}

function stopAllAppPolling() {
  clearPoll();
  stopQueuePoll();
  stopLimitPoll();
  stopPerfPoll();
}

function ensurePasswordGate() {
  let gate = document.getElementById("pw-gate");
  if (gate) return gate;
  gate = document.createElement("div");
  gate.id = "pw-gate";
  gate.className = "pw-gate";
  gate.hidden = true;
  gate.setAttribute("role", "dialog");
  gate.setAttribute("aria-modal", "true");
  gate.setAttribute("aria-labelledby", "pw-title");
  gate.innerHTML = `
    <div class="pw-card">
      <h2 id="pw-title">设置新密码</h2>
      <p class="pw-desc">首次登录需要先设置新密码，设置后才能继续使用工作台。</p>
      <label class="pw-field">
        <span>新密码（至少 8 位）</span>
        <input id="pw-new" type="password" minlength="8" maxlength="64" autocomplete="new-password" placeholder="至少 8 位" />
      </label>
      <label class="pw-field">
        <span>确认新密码</span>
        <input id="pw-confirm" type="password" maxlength="64" autocomplete="new-password" placeholder="再输入一次" />
      </label>
      <div class="pw-err" id="pw-err" hidden></div>
      <button class="primary pw-submit" id="pw-submit" type="button">设置新密码</button>
    </div>`;
  document.body.appendChild(gate);
  return gate;
}

function bindPasswordGate(gate) {
  if (!gate || gate.dataset.bound === "1") return;
  gate.dataset.bound = "1";
  const submit = gate.querySelector("#pw-submit");
  if (submit) submit.addEventListener("click", submitPasswordGate);
  for (const id of ["pw-new", "pw-confirm"]) {
    const input = gate.querySelector(`#${id}`);
    if (!input) continue;
    input.addEventListener("keydown", (event) => {
      if (event.key === "Enter") {
        event.preventDefault();
        submitPasswordGate();
      }
    });
  }
}

function showPasswordGate() {
  passwordChangeRequired = true;
  stopAllAppPolling();
  const gate = ensurePasswordGate();
  if (!gate) return;
  bindPasswordGate(gate);
  if (!gate.hidden) return;
  gate.hidden = false;
  document.body.classList.add("pw-locked");
  const err = gate.querySelector("#pw-err");
  if (err) {
    err.hidden = true;
    err.textContent = "";
  }
  const newInput = gate.querySelector("#pw-new");
  const confirmInput = gate.querySelector("#pw-confirm");
  if (newInput) newInput.value = "";
  if (confirmInput) confirmInput.value = "";
  if (newInput) setTimeout(() => newInput.focus(), 0);
}

async function submitPasswordGate() {
  if (passwordGateBusy) return;
  const gate = ensurePasswordGate();
  const newInput = gate.querySelector("#pw-new");
  const confirmInput = gate.querySelector("#pw-confirm");
  const errBox = gate.querySelector("#pw-err");
  const button = gate.querySelector("#pw-submit");
  const next = newInput ? newInput.value : "";
  const again = confirmInput ? confirmInput.value : "";
  const showError = (message) => {
    if (!errBox) return;
    errBox.textContent = message || "";
    errBox.hidden = !message;
  };
  if (next.length < 8) {
    showError("新密码至少 8 位");
    if (newInput) newInput.focus();
    return;
  }
  if (next !== again) {
    showError("两次输入的新密码不一致");
    if (confirmInput) confirmInput.focus();
    return;
  }

  passwordGateBusy = true;
  const originalText = button ? button.textContent : "";
  if (button) {
    button.disabled = true;
    button.textContent = "保存中…";
  }
  showError("");
  try {
    await request("/workbench/api/me/password", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ password: next }),
    });
    passwordChangeRequired = false;
    gate.hidden = true;
    document.body.classList.remove("pw-locked");
    if (newInput) newInput.value = "";
    if (confirmInput) confirmInput.value = "";
    toast("新密码已设置");
    await reinitializeAfterPasswordChange();
  } catch (error) {
    if (error && error.status === 401) {
      showError("会话已失效，请重新登录");
      return;
    }
    // 可能是另一个标签页已经完成改密：重新确认服务端状态，已完成就关闭弹层并重新初始化。
    try {
      const response = await fetch("/workbench/api/me");
      if (response.ok) {
        const data = await response.json().catch(() => ({}));
        if (data.password_change_required !== true) {
          passwordChangeRequired = false;
          gate.hidden = true;
          document.body.classList.remove("pw-locked");
          if (newInput) newInput.value = "";
          if (confirmInput) confirmInput.value = "";
          toast("密码已在其它页面设置");
          await reinitializeAfterPasswordChange();
          return;
        }
      } else if (response.status === 401) {
        showError("会话已失效，请重新登录");
        redirectToLoginOnce();
        return;
      }
    } catch {
      /* 网络异常按下面的普通错误提示 */
    }
    showError(`设置失败：${error.message}`);
  } finally {
    passwordGateBusy = false;
    if (button) {
      button.disabled = false;
      button.textContent = originalText || "设置新密码";
    }
  }
}

async function reinitializeAfterPasswordChange() {
  viewGeneration += 1;
  stopAllAppPolling();
  state.templates = [];
  state.template = null;
  state.admin = false;
  state.limit = null;
  state.values = {};
  state.randomSeeds = {};
  state.activeRunId = null;
  state.resultItems = [];
  state.galleryItems = [];
  state.queueRuns = [];
  state.batch = 1;
  galleryState.runs = [];
  galleryState.favorites = new Set();
  galleryState.selected.clear();
  galleryState.selecting = false;
  galleryState.template = "";
  galleryState.filter = "all";
  favoritesPromise = null;
  hideAdminFrame();
  if (adminFrame) {
    adminFrame.src = "about:blank";
    adminFrameLoaded = false;
  }
  closeViewer();
  closeCompare();
  closePromptLibrary();
  closeReferenceGallery();
  if (limitBanner) {
    limitBanner.remove();
    limitBanner = null;
  }
  if (actionbar) actionbar.hidden = true;
  if (tabbar) tabbar.hidden = false;
  if (perfChip) perfChip.hidden = true;
  if (perfPanel) perfPanel.hidden = true;
  await boot();
}

function clearPoll() {
  pollSerial += 1;
  if (state.pollTimer) {
    clearTimeout(state.pollTimer);
    state.pollTimer = null;
  }
}

function toast(message, isError = false) {
  const el = document.createElement("div");
  el.textContent = message;
  Object.assign(el.style, {
    position: "fixed",
    left: "50%",
    bottom: "110px",
    transform: "translateX(-50%)",
    maxWidth: "82vw",
    padding: "10px 14px",
    borderRadius: "10px",
    fontSize: "13px",
    lineHeight: "1.4",
    color: "#fff",
    background: isError ? "rgba(190,40,40,.95)" : "rgba(30,30,30,.95)",
    border: "1px solid rgba(255,255,255,.15)",
    zIndex: 300,
    whiteSpace: "pre-wrap",
    pointerEvents: "none",
  });
  document.body.appendChild(el);
  setTimeout(() => el.remove(), isError ? 4000 : 2200);
}

async function onSaveValues() {
  if (!state.template) return;
  if (!state.admin) {
    toast("参数由管理员锁定，不能改默认值", true);
    return;
  }
  const values = {};
  for (const param of state.template.manifest?.params || []) {
    if (param.random && state.values[param.key] === undefined) continue;
    if (param.key in state.values) values[param.key] = state.values[param.key];
  }
  if (!Object.keys(values).length) {
    toast("没有可保存的参数", true);
    return;
  }
  saveBtn.disabled = true;
  try {
    const data = await request(`/workbench/api/templates/${state.template.id}/values`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ values }),
    });
    toast(data.note ? data.note : `已保存 ${data.updated} 个参数，下次打开就是这个值`);
  } catch (error) {
    toast(`保存失败：${error.message}`, true);
  } finally {
    saveBtn.disabled = false;
  }
}

function setBusy(busy, label) {
  generateBtn.disabled = busy;
  generateBtn.textContent = busy ? label || "处理中…" : "生成";
}

/** 把 ComfyUI 的原始报错翻译成人话，末尾保留原文方便排查 */
function friendlyError(text) {
  const raw = String(text || "").trim();
  if (!raw) return "";
  const lower = raw.toLowerCase();
  const tail = `（原始信息：${raw.slice(0, 120)}）`;
  if (lower.includes("out of memory") || lower.includes("outofmemory") || lower.includes("allocation on device")) {
    return `显存不足：把宽高降到 960×1280 以内、把批量减到 1，或先重启 ComfyUI 清掉占显存的模型。\n${tail}`;
  }
  if (lower.includes("prompt outputs failed validation") || lower.includes("required input is missing")) {
    return `参数不合法：模板里有参数超出了允许范围，检查一下宽高/步数。\n${tail}`;
  }
  if (lower.includes("node not found") || lower.includes("cannot execute because node")) {
    return `缺少节点：这个工作流用到的自定义节点没装或没加载成功。\n${tail}`;
  }
  if (
    lower.includes("no such file")
    || lower.includes("not found in the list")
    || lower.includes("value not in list")
    || lower.includes("does not exist")
  ) {
    return `模型文件缺失：模板引用的模型被删或改名了，去管理页「模型与空间」看一眼。\n${tail}`;
  }
  if (lower.includes("cuda error") || lower.includes("device-side assert") || lower.includes("illegal memory")) {
    return `显卡报错：先重启 ComfyUI 再试，反复出现可能是驱动或显存问题。\n${tail}`;
  }
  return raw;
}

const perfChip = document.getElementById("perf-chip");
const perfPanel = document.getElementById("perf-panel");

function fmtSize(bytes) {
  if (!bytes) return "-";
  const gb = bytes / 1024 / 1024 / 1024;
  return gb >= 1 ? `${gb.toFixed(1)} GB` : `${Math.round(bytes / 1024 / 1024)} MB`;
}

let perfTimer = null;

async function loadPerf() {
  try {
    const data = await request("/workbench/api/status");
    const load = data.load || {};
    const gpu = load.gpu || {};
    const ram = load.ram || {};
    const queue = data.queue || {};
    const disk = data.disk || {};

    perfChip.textContent =
      gpu.util != null ? `GPU ${gpu.util}%` : load.cpu != null ? `CPU ${Math.round(load.cpu)}%` : "状态";
    perfChip.hidden = false;
    perfChip.classList.toggle("busy", (queue.running || 0) > 0);

    if (perfPanel.hidden) return;
    const set = (id, text) => {
      const node = document.getElementById(id);
      if (node) node.textContent = text;
    };
    set(
      "perf-gpu",
      gpu.util != null ? `${gpu.util}%${gpu.temp != null ? ` · ${gpu.temp}°C` : ""}` : "-",
    );
    set("perf-vram", gpu.mem_total ? `${fmtSize(gpu.mem_used)} / ${fmtSize(gpu.mem_total)}` : "-");
    set(
      "perf-ram",
      ram.total
        ? `${fmtSize(ram.used)} / ${fmtSize(ram.total)}${ram.percent != null ? ` (${Math.round(ram.percent)}%)` : ""}`
        : "-",
    );
    set("perf-cpu", load.cpu != null ? `${Math.round(load.cpu)}%` : "-");
    set("perf-queue", `运行 ${queue.running || 0} · 排队 ${queue.pending || 0}`);
    set("perf-disk", disk.total ? `剩余 ${fmtSize(disk.free)}` : "-");
  } catch {
    perfChip.hidden = true;
  }
}

function startPerfPoll() {
  if (perfTimer || passwordChangeRequired) return;
  loadPerf();
  perfTimer = setInterval(() => {
    if (!document.hidden && !passwordChangeRequired) loadPerf();
  }, 4000);
}

if (perfChip) {
  perfChip.addEventListener("click", () => {
    perfPanel.hidden = !perfPanel.hidden;
    if (!perfPanel.hidden) loadPerf();
  });
}
if (perfPanel) {
  perfPanel.addEventListener("click", (event) => {
    if (event.target === perfPanel || event.target.closest("[data-close-perf]")) {
      perfPanel.hidden = true;
    }
  });
}

function imageUrl(image, width) {
  const params = new URLSearchParams({
    filename: image.filename,
    subfolder: image.subfolder || "",
    type: image.type || "output",
  });
  if (width) params.set("w", String(width));
  // 版本号：同名文件被重写时（删图后 ComfyUI 会重用文件名）不吃旧缓存
  const version = image.mtime ?? image.bytes;
  if (version) params.set("v", String(version));
  return `/workbench/api/image?${params.toString()}`;
}

/** 长边超过 maxSide 的图先压下来，免得模型按手机原图尺寸出图（慢且容易爆显存） */
async function compressImage(file, maxSide = 1280, quality = 0.92) {
  if (!file.type.startsWith("image/") || file.type === "image/gif") return file;
  try {
    const bitmap = await createImageBitmap(file);
    const longest = Math.max(bitmap.width, bitmap.height);
    const scale = Math.min(1, maxSide / longest);
    if (scale >= 1 && file.size <= 2 * 1024 * 1024) {
      bitmap.close?.();
      return file;
    }
    const width = Math.round(bitmap.width * scale);
    const height = Math.round(bitmap.height * scale);
    const canvas = document.createElement("canvas");
    canvas.width = width;
    canvas.height = height;
    canvas.getContext("2d").drawImage(bitmap, 0, 0, width, height);
    bitmap.close?.();
    const blob = await new Promise((resolve) => canvas.toBlob(resolve, "image/jpeg", quality));
    if (!blob) return file;
    const name = `${(file.name.replace(/\.[^.]+$/, "") || "upload")}.jpg`;
    return new File([blob], name, { type: "image/jpeg" });
  } catch {
    return file;
  }
}

async function uploadReferenceFile(param, fieldId, file) {
  const hint = document.getElementById(`${fieldId}-hint`);
  if (hint) hint.textContent = "处理中…";
  const prepared = await compressImage(file);
  if (hint) {
    hint.textContent =
      prepared === file ? "上传中…" : `已压缩 ${fileSizeLabel(prepared.size)}，上传中…`;
  }
  const form = new FormData();
  form.append("image", prepared);
  form.append("type", "input");
  const response = await fetch("/workbench/api/upload", { method: "POST", body: form });
  const data = await response.json().catch(() => ({}));
  notePasswordGate(response, data);
  if (!response.ok || !data.name) {
    const error = apiError(response, data);
    if (!data.error) error.message = "上传失败";
    throw error;
  }
  state.values[param.key] = data.name;
  if (hint) hint.textContent = data.name;
  const thumb = document.getElementById(`${fieldId}-thumb`);
  if (thumb) {
    thumb.src = `${imageUrl({ filename: data.name, type: "input" }, 160)}&t=${Date.now()}`;
    thumb.style.display = "";
  }
  return data.name;
}

function closeReferenceGallery() {
  const modal = document.getElementById("ref-gallery-modal");
  if (modal) modal.remove();
}

async function openReferenceGallery(param, fieldId) {
  closeReferenceGallery();
  const modal = document.createElement("div");
  modal.id = "ref-gallery-modal";
  modal.className = "lib-modal";
  modal.innerHTML = `
    <div class="lib-panel">
      <div class="lib-head">
        <h2>从作品选择</h2>
        <button class="mini-btn" type="button" data-ref-close aria-label="关闭">✕</button>
      </div>
      <div class="ref-gallery-err" id="ref-gallery-err" hidden></div>
      <div class="ref-gallery-list" id="ref-gallery-list"><div class="lib-empty">加载中…</div></div>
    </div>`;
  document.body.appendChild(modal);

  const list = modal.querySelector("#ref-gallery-list");
  const errEl = modal.querySelector("#ref-gallery-err");
  let items = [];
  let busy = false;

  try {
    const data = await request("/workbench/api/gallery?limit=120");
    const seen = new Set();
    for (const run of data.runs || []) {
      for (const image of run.images || []) {
        const key = imageKey(image);
        if (seen.has(key)) continue;
        seen.add(key);
        items.push({ image, run });
      }
    }
    if (!items.length) {
      list.innerHTML = '<div class="lib-empty">还没有作品<br />先去生成一张图</div>';
    } else {
      list.classList.add("ref-gallery-grid");
      list.innerHTML = items
        .map(
          (item, index) =>
            `<button class="ref-gallery-item" type="button" data-ref-pick="${index}" aria-label="选择作品 ${escapeHtml(item.image.filename || "")}"><img src="${imageUrl(item.image, 360)}" loading="lazy" alt="" /></button>`,
        )
        .join("");
    }
  } catch (error) {
    list.innerHTML = "";
    errEl.hidden = false;
    errEl.textContent = `读取作品失败：${error.message}`;
  }

  modal.addEventListener("click", async (event) => {
    if (event.target === modal || event.target.closest("[data-ref-close]")) {
      if (!busy) closeReferenceGallery();
      return;
    }
    const pick = event.target.closest("[data-ref-pick]");
    if (!pick || busy) return;
    const item = items[Number(pick.dataset.refPick)];
    if (!item) return;
    busy = true;
    errEl.hidden = true;
    list.querySelectorAll("button").forEach((node) => {
      node.disabled = true;
    });
    pick.classList.add("busy");
    try {
      const response = await fetch(imageUrl(item.image));
      if (!response.ok) {
        let errorData = {};
        try {
          errorData = await response.json();
        } catch {
          errorData = {};
        }
        notePasswordGate(response, errorData);
        const error = apiError(response, errorData);
        if (!errorData.error) error.message = `读取图片失败（HTTP ${response.status}）`;
        throw error;
      }
      const blob = await response.blob();
      const filename = item.image.filename || `ref_${Date.now()}.png`;
      const file = new File([blob], filename, { type: blob.type || "image/png" });
      await uploadReferenceFile(param, fieldId, file);
      closeReferenceGallery();
      toast("已设为参考图");
    } catch (error) {
      errEl.hidden = false;
      errEl.textContent = `设置参考图失败：${error.message}`;
      busy = false;
      list.querySelectorAll("button").forEach((node) => {
        node.disabled = false;
      });
      pick.classList.remove("busy");
    }
  });
}

function downloadUrl(image, name) {
  const params = new URLSearchParams({
    filename: image.filename,
    subfolder: image.subfolder || "",
    type: image.type || "output",
  });
  if (name) params.set("as", name);
  return `/workbench/api/download?${params.toString()}`;
}

function fileSizeLabel(bytes) {
  if (!Number.isFinite(bytes) || bytes <= 0) return "";
  if (bytes >= 1024 * 1024) return `${(bytes / 1024 / 1024).toFixed(1)} MB`;
  return `${Math.max(1, Math.round(bytes / 1024))} KB`;
}

/** 下载名：模板_日期时间_宽x高_序号.png */
function downloadName(item) {
  const image = item.image || {};
  const ext = (String(image.filename || "").match(/\.[a-z0-9]+$/i) || [".png"])[0].toLowerCase();
  const template =
    String(item.template_name || state.template?.name || "comfyui")
      .replace(/[\\/:*?"<>|\s]+/g, "-")
      .replace(/-{2,}/g, "-")
      .replace(/^-+|-+$/g, "")
      .slice(0, 24) || "comfyui";
  const seconds = Number(item.created_at) || Date.now() / 1000;
  const date = new Date(seconds * 1000);
  const pad = (value) => String(value).padStart(2, "0");
  const stamp =
    `${date.getFullYear()}${pad(date.getMonth() + 1)}${pad(date.getDate())}` +
    `-${pad(date.getHours())}${pad(date.getMinutes())}`;
  const size = image.width && image.height ? `${image.width}x${image.height}` : "img";
  const seq = String(item.image_index || 1).padStart(2, "0");
  return `${template}_${stamp}_${size}_${seq}${ext}`;
}

/* ------------------------------------------------------------------ 全屏查看 */

const viewerState = {
  items: [],
  index: 0,
  scale: 1,
  tx: 0,
  ty: 0,
  mode: null,
  startX: 0,
  startY: 0,
  startTx: 0,
  startTy: 0,
  startDist: 0,
  startScale: 1,
  moved: false,
  lastTap: 0,
  zoomed: false,
  pullY: 0,
  startScrollTop: 0,
  pressTimer: 0,
};

function applyViewerPull(dy) {
  viewer.style.transition = "none";
  viewer.style.transform = `translate3d(0, ${dy}px, 0)`;
}

function resetViewerPull(animated = true) {
  viewer.style.transition = animated ? "transform .2s ease" : "none";
  viewer.style.transform = "";
}

function applyViewerTransform(animated = false) {
  viewerImg.style.transition = animated ? "transform .18s ease" : "none";
  viewerImg.style.transform = `translate3d(${viewerState.tx}px, ${viewerState.ty}px, 0) scale(${viewerState.scale})`;
}

function resetViewerTransform(animated = false) {
  viewerState.scale = 1;
  viewerState.tx = 0;
  viewerState.ty = 0;
  applyViewerTransform(animated);
}

function viewerItem() {
  return viewerState.items[viewerState.index] || null;
}

function renderViewer() {
  const item = viewerItem();
  if (!item) return;

  viewerImg.src = imageUrl(item.image, 2048);

  // 预加载左右相邻两张，滑动时不至于白等
  for (const offset of [-1, 1]) {
    const neighbor = viewerState.items[viewerState.index + offset];
    if (!neighbor) continue;
    const preload = new Image();
    preload.src = imageUrl(neighbor.image, 2048);
  }
  const name = downloadName(item);
  viewerSave.href = downloadUrl(item.image, name);
  viewerSave.setAttribute("download", name);

  const isFav = galleryState.favorites.has(imageKey(item.image));
  viewerFav.hidden = false;
  viewerFav.textContent = isFav ? "♥" : "♡";
  viewerFav.classList.toggle("on", isFav);

  const clean = (value) => String(value || "").replace(/\n{3,}/g, "\n\n").trim();

  const blocks = [];
  const image = item.image || {};
  const meta = [];
  if (image.width && image.height) meta.push(`${image.width} × ${image.height}`);
  const sizeLabel = fileSizeLabel(Number(image.bytes));
  if (sizeLabel) meta.push(sizeLabel);
  if (item.template_name) meta.push(item.template_name);
  if (item.created_at) meta.push(`${dayKey(item.created_at)} ${timeLabel(item.created_at)}`);
  if (meta.length) {
    blocks.push(`<div class="cap-meta">${escapeHtml(meta.join(" · "))}</div>`);
  }

  const positive = clean(item.prompt);
  const negative = clean(item.negative);
  if (positive) {
    blocks.push(`
      <div class="cap-block">
        <div class="cap-label">正向提示词</div>
        <div class="cap-text">${escapeHtml(positive)}</div>
      </div>`);
  }
  if (negative) {
    blocks.push(`
      <div class="cap-block neg">
        <div class="cap-label">反向提示词</div>
        <div class="cap-text">${escapeHtml(negative)}</div>
      </div>`);
  }
  viewerCaption.innerHTML = blocks.join("");
  viewerCaption.hidden = blocks.length === 0;

  viewerReuse.hidden =
    isLimited() || !(item.template_id && item.params && Object.keys(item.params).length);

  viewerScroll.scrollTop = 0;
  resetViewerTransform();
  viewerScroll.classList.remove("zoomed");
}

function openViewer(items, index) {
  if (!Array.isArray(items) || !items.length) return;
  viewerState.items = items;
  viewerState.index = Math.max(0, Math.min(index || 0, items.length - 1));
  viewer.hidden = false;
  renderViewer();
}

function closeViewer() {
  viewer.hidden = true;
  viewerImg.src = "";
  viewerCaption.hidden = true;
  resetViewerTransform();
  resetViewerPull(false);
  clearTimeout(viewerState.pressTimer);
  viewerState.pullY = 0;
  viewerScroll.classList.remove("zoomed");
  viewerState.zoomed = false;
}

function saveCurrentImage() {
  if (!viewerItem() || !viewerSave.href) return;
  viewerState.lastTap = 0;
  viewerSave.click();
  toast("已开始保存原图");
}

/* ---------------- 两图对比（左滑分割线） ---------------- */

function applyCompareSplit() {
  const percent = Math.max(0, Math.min(100, Number(cmpSlider?.value) || 50));
  if (cmpB) cmpB.style.clipPath = `inset(0 ${100 - percent}% 0 0)`;
}

function openCompare(first, second) {
  if (!compareBox || !cmpA || !cmpB) return;
  cmpA.src = imageUrl(first.image, 2048);
  cmpB.src = imageUrl(second.image, 2048);
  compareBox.hidden = false;
  if (cmpSlider) cmpSlider.value = "50";
  applyCompareSplit();
}

function closeCompare() {
  if (!compareBox) return;
  compareBox.hidden = true;
  if (cmpA) cmpA.src = "";
  if (cmpB) cmpB.src = "";
}

if (cmpSlider) cmpSlider.addEventListener("input", applyCompareSplit);
if (compareBox) {
  compareBox.addEventListener("click", (event) => {
    if (event.target === compareBox || event.target.closest("[data-close-compare]")) {
      closeCompare();
    }
  });
}

function viewerStep(delta) {
  const next = viewerState.index + delta;
  if (next < 0 || next >= viewerState.items.length) return false;
  viewerState.index = next;
  renderViewer();
  return true;
}

function setZoomLock(locked) {
  viewerState.zoomed = locked;
  viewerScroll.classList.toggle("zoomed", locked);
}

viewerScroll.addEventListener("touchstart", (event) => {
  if (event.touches.length === 2) {
    const [a, b] = event.touches;
    viewerState.mode = "pinch";
    viewerState.startDist = Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY) || 1;
    viewerState.startScale = viewerState.scale;
    viewerState.moved = true;
    setZoomLock(true);
    return;
  }

  const touch = event.touches[0];
  if (!touch) return;
  viewerState.mode = viewerState.scale > 1.02 ? "pan" : "idle";
  viewerState.startX = touch.clientX;
  viewerState.startY = touch.clientY;
  viewerState.startTx = viewerState.tx;
  viewerState.startTy = viewerState.ty;
  viewerState.moved = false;
  viewerState.startScrollTop = viewerScroll.scrollTop;
  clearTimeout(viewerState.pressTimer);
  if (viewerState.mode === "idle") {
    // 长按就地保存原图
    viewerState.pressTimer = setTimeout(() => {
      if (viewerState.mode !== "idle" || viewerState.moved) return;
      saveCurrentImage();
    }, 550);
  }
}, { passive: true });

viewerScroll.addEventListener("touchmove", (event) => {
  if (viewerState.mode === "pinch" && event.touches.length === 2) {
    event.preventDefault();
    const [a, b] = event.touches;
    const dist = Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY) || 1;
    const scale = viewerState.startScale * (dist / viewerState.startDist);
    viewerState.scale = Math.min(5, Math.max(1, scale));
    applyViewerTransform();
    return;
  }

  const touch = event.touches[0];
  if (!touch) return;
  const dx = touch.clientX - viewerState.startX;
  const dy = touch.clientY - viewerState.startY;

  if (Math.abs(dx) > 10 || Math.abs(dy) > 10) {
    clearTimeout(viewerState.pressTimer);
    viewerState.moved = true;
  }

  if (viewerState.mode === "pan") {
    event.preventDefault();
    viewerState.tx = viewerState.startTx + dx;
    viewerState.ty = viewerState.startTy + dy;
    applyViewerTransform();
    viewerState.moved = true;
    return;
  }

  if (viewerState.mode === "idle") {
    const atTop = viewerState.startScrollTop <= 0 && viewerScroll.scrollTop <= 0;
    if (!viewerState.zoomed && dy > 6 && Math.abs(dy) > Math.abs(dx) * 1.2 && atTop) {
      // 已经滚到顶部还往下拉 = 关闭
      viewerState.mode = "pull";
      viewerState.moved = true;
    } else if (Math.abs(dx) > 8 && Math.abs(dx) > Math.abs(dy) * 1.2) {
      // 竖向为主时交给页面滚动，横向为主才接管成切图
      viewerState.mode = "swipe";
      viewerState.moved = true;
    } else {
      return;
    }
  }

  if (viewerState.mode === "pull") {
    event.preventDefault();
    viewerState.pullY = Math.max(0, dy);
    applyViewerPull(viewerState.pullY * 0.55);
    return;
  }

  if (viewerState.mode === "swipe") {
    event.preventDefault();
    viewerImg.style.transition = "none";
    viewerImg.style.transform = `translate3d(${dx * 0.3}px, 0, 0) scale(1)`;
  }
}, { passive: false });

viewerScroll.addEventListener("touchend", (event) => {
  clearTimeout(viewerState.pressTimer);
  const mode = viewerState.mode;
  viewerState.mode = null;

  if (mode === "pull") {
    if (viewerState.pullY > 110) {
      closeViewer();
    } else {
      resetViewerPull(true);
    }
    viewerState.pullY = 0;
    return;
  }

  if (mode === "pinch" || mode === "pan") {
    if (viewerState.scale <= 1.05) {
      resetViewerTransform(true);
      setZoomLock(false);
    }
    return;
  }

  const touch = event.changedTouches[0];
  if (!touch) return;
  const dx = touch.clientX - viewerState.startX;
  const dy = touch.clientY - viewerState.startY;

  if (mode === "swipe") {
    if (Math.abs(dx) > 55 && Math.abs(dx) > Math.abs(dy)) {
      if (!viewerStep(dx < 0 ? 1 : -1)) resetViewerTransform(true);
      return;
    }
    resetViewerTransform(true);
    return;
  }

  if (!viewerState.moved) {
    const now = Date.now();
    if (now - viewerState.lastTap < 300) {
      viewerState.lastTap = 0;
      // 双击循环 1x → 2x → 3x → 1x
      const next = viewerState.scale < 1.5 ? 2 : viewerState.scale < 2.5 ? 3 : 1;
      if (next === 1) {
        resetViewerTransform(true);
        setZoomLock(false);
      } else {
        viewerState.scale = next;
        applyViewerTransform(true);
        setZoomLock(true);
      }
      return;
    }
    viewerState.lastTap = now;
  }
}, { passive: true });

// 长按保存要占用长按手势，屏蔽系统图片菜单
viewerImg.addEventListener("contextmenu", (event) => event.preventDefault());

viewerFav.addEventListener("click", async (event) => {
  event.stopPropagation();
  const item = viewerItem();
  if (!item) return;
  const on = await toggleFavoriteImage(item.image);
  const isFav = galleryState.favorites.has(imageKey(item.image));
  viewerFav.textContent = isFav ? "♥" : "♡";
  viewerFav.classList.toggle("on", isFav);
  toast(on ? "已收藏" : "已取消收藏");
});

viewerScroll.addEventListener("wheel", (event) => {
  if (viewer.hidden || !event.ctrlKey) return;
  event.preventDefault();
  const next = viewerState.scale * (event.deltaY < 0 ? 1.12 : 0.9);
  viewerState.scale = Math.min(5, Math.max(1, next));
  if (viewerState.scale <= 1.02) {
    viewerState.tx = 0;
    viewerState.ty = 0;
  }
  setZoomLock(viewerState.scale > 1.02);
  applyViewerTransform();
}, { passive: false });

viewer.addEventListener("click", (event) => {
  if (event.target === viewer || event.target.closest("[data-close]")) {
    closeViewer();
  }
});

viewerReuse.addEventListener("click", () => {
  const item = viewerItem();
  if (!item || !item.template_id) return;
  const preset = { ...(item.params || {}) };
  closeViewer();
  openTemplate(item.template_id, preset);
});

/* ------------------------------------------------------------------ 底部标签 */

function setTab(tab) {
  state.tab = tab;
  for (const button of tabbar.querySelectorAll("button")) {
    button.classList.toggle("active", button.dataset.tab === tab);
  }
}

let adminFrameLoaded = false;

function updateAdminTab() {
  if (!adminTab) return;
  adminTab.hidden = !state.admin;
  if (!state.admin && document.body.classList.contains("admin-open")) {
    showList();
  }
}

function showAdminTab() {
  if (!state.admin || !adminFrame) return;
  viewGeneration += 1;
  clearPoll();
  stopQueuePoll();
  document.body.classList.add("admin-open");
  view.hidden = true;
  actionbar.hidden = true;
  adminFrame.hidden = false;
  if (!adminFrameLoaded) {
    adminFrame.src = "/workbench/admin";
    adminFrameLoaded = true;
  }
  setTab("admin");
  titleEl.textContent = "管理";
  backBtn.hidden = true;
}

function hideAdminFrame() {
  if (!adminFrame || adminFrame.hidden) return;
  document.body.classList.remove("admin-open");
  adminFrame.hidden = true;
  view.hidden = false;
}

tabbar.addEventListener("click", (event) => {
  const button = event.target.closest("button[data-tab]");
  if (!button) return;
  const tab = button.dataset.tab;
  if (tab === "admin") {
    showAdminTab();
    return;
  }
  hideAdminFrame();
  if (tab === "templates") {
    showList();
  } else if (tab === "gallery") {
    showGallery();
  } else if (tab === "queue") {
    showQueue();
  } else if (tab === "settings") {
    showSettings();
  }
});

/* ------------------------------------------------------------------ 模板列表 */

/* ---------------- 试用额度提醒（临期 / 只剩 1 张） ---------------- */

let limitTimer = null;
let limitBanner = null;

function isLimited() {
  const limit = state.limit;
  return Boolean(limit && (limit.expired || limit.remaining === 0));
}

function limitWarningText(limit) {
  if (!limit) return "";
  if (limit.expired) return "试用已过期：现在只能查看和保存已生成的图片，续期后才能继续生成";
  if (limit.remaining === 0) return "试用张数已用完：现在只能查看和保存已生成的图片，加额度后才能继续生成";
  const bits = [];
  if (limit.remaining === 1) bits.push("只剩 1 张额度");
  if (limit.expires_at) {
    const minutes = Math.round((limit.expires_at * 1000 - Date.now()) / 60000);
    if (minutes <= 5) bits.push(`还有约 ${Math.max(1, minutes)} 分钟到期`);
  }
  return bits.length ? `试用${bits.join("、")}，记得先把已生成的图保存到手机` : "";
}

function renderLimitBanner() {
  const text = limitWarningText(state.limit);
  if (!text) {
    if (limitBanner) {
      limitBanner.remove();
      limitBanner = null;
    }
    return;
  }
  if (!limitBanner) {
    limitBanner = document.createElement("div");
    limitBanner.className = "limit-banner";
    document.body.appendChild(limitBanner);
  }
  limitBanner.textContent = text;
  limitBanner.classList.toggle(
    "danger",
    Boolean(state.limit.expired) || state.limit.remaining === 0,
  );
}

function renderBatchButtons() {
  if (!batchGroup) return;
  const remaining = state.limit && state.limit.remaining != null ? state.limit.remaining : null;
  let picked = false;
  for (const button of batchGroup.querySelectorAll("button")) {
    const value = Number(button.dataset.batch) || 1;
    const allowed = remaining == null || value <= remaining;
    button.disabled = !allowed;
    if (allowed && value === state.batch) picked = true;
  }
  if (!picked) {
    // 剩余额度不够当前选择：退到还允许的最大值
    const allowed = [...batchGroup.querySelectorAll("button")]
      .map((button) => Number(button.dataset.batch) || 1)
      .filter((value) => remaining == null || value <= remaining);
    state.batch = allowed.length ? allowed[allowed.length - 1] : 1;
  }
  for (const button of batchGroup.querySelectorAll("button")) {
    button.classList.toggle("active", Number(button.dataset.batch) === state.batch);
  }
}

async function loadLimit() {
  try {
    const data = await request("/workbench/api/me");
    if (passwordChangeRequired || data.password_change_required === true) return;
    state.limit = data.limit || null;
    if (typeof data.admin === "boolean") {
      state.admin = data.admin;
      updateAdminTab();
    }
  } catch (error) {
    /* 已经失效时接口会 403，保留上一次的提示 */
    if (passwordChangeRequired || (error && error.code === "password_change_required")) return;
  }
  renderLimitBanner();
  renderBatchButtons();
  // 正在看模板时到期/用完：直接领到图库，免得卡在生成页
  if (isLimited() && state.template) {
    state.template = null;
    toast("试用已结束，现在只能查看和保存已生成的图片", true);
    showGallery();
  }
}

function startLimitPoll() {
  if (limitTimer || passwordChangeRequired) return;
  limitTimer = setInterval(() => {
    if (!document.hidden && !passwordChangeRequired) loadLimit();
  }, 20000);
}

function limitTimeText(timestamp) {
  const date = new Date(timestamp * 1000);
  const pad = (value) => String(value).padStart(2, "0");
  return `${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

function limitNoteMarkup(limit) {
  if (!limit) return "";
  const bits = [];
  if (limit.expired) bits.push("试用已过期，找管理员续期");
  else if (limit.remaining != null) bits.push(`本轮还剩 ${limit.remaining} 张`);
  if (limit.expires_at) bits.push(`${limitTimeText(limit.expires_at)} 到期`);
  if (!bits.length) return "";
  return `<div class="lock-note">${escapeHtml(bits.join(" · "))}</div>`;
}

async function showList() {
  const generation = ++viewGeneration;
  clearPoll();
  stopQueuePoll();
  hideAdminFrame();
  state.template = null;
  state.values = {};
  state.randomSeeds = {};
  setTab("templates");
  tabbar.hidden = false;
  document.body.classList.add("has-tabs");
  actionbar.hidden = true;
  backBtn.hidden = true;
  titleEl.textContent = "工作台";
  view.innerHTML = skeletonListMarkup();

  try {
    const data = await request("/workbench/api/templates");
    if (generation !== viewGeneration) return;
    state.templates = data.templates;
    state.admin = data.admin === true;
    updateAdminTab();
    if (!data.templates.length) {
      view.innerHTML = data.restricted
        ? `
        <div class="empty">
          <span class="empty-icon">🔒</span>
          这个账号还没有开通工作流<br />
          在电脑上打开管理页 →「账号」→<br />
          勾选这个账号能用的工作流
        </div>`
        : `
        <div class="empty">
          <span class="empty-icon">📱</span>
          还没有模板<br />
          在 ComfyUI 里点「📱 发布到工作台」，<br />
          选一条工作流并勾选参数
        </div>`;
      return;
    }
    view.innerHTML = limitNoteMarkup(data.limit) + data.templates.map((tpl) => `
      <div class="card">
        <div class="card-row">
          <button class="card grow" data-open="${escapeHtml(tpl.id)}" style="margin:0;border:none;background:transparent;padding:0">
            <div class="name">${escapeHtml(tpl.name)}</div>
            <div class="meta">${tpl.param_count} 个参数</div>
          </button>
          ${data.admin ? `<button class="mini-btn" data-del="${escapeHtml(tpl.id)}" title="删除模板">✕</button>` : ""}
        </div>
      </div>`).join("");
  } catch (error) {
    if (generation !== viewGeneration) return;
    view.innerHTML = isLimited()
      ? `<div class="empty">
          <span class="empty-icon">🔒</span>
          试用已结束<br />
          现在只能查看「图库」并保存已生成的图片
        </div>`
      : `<div class="empty">加载失败：${escapeHtml(error.message)}</div>`;
  }
}

/* ------------------------------------------------------------------ 图库 */

function dayKey(timestamp) {
  const date = new Date(timestamp * 1000);
  const pad = (value) => String(value).padStart(2, "0");
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
}

function timeLabel(timestamp) {
  const date = new Date(timestamp * 1000);
  const pad = (value) => String(value).padStart(2, "0");
  return `${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

const galleryState = {
  runs: [],
  filter: "all", // all | fav
  template: "",
  favorites: new Set(),
  selecting: false,
  selected: new Set(),
};

function imageKey(image) {
  const kind = String(image.type || "output").trim().toLowerCase() || "output";
  const subfolder = String(image.subfolder || "").replace(/\\/g, "/").replace(/^\/+|\/+$/g, "");
  return `${kind}/${subfolder}/${image.filename || ""}`;
}

function galleryCells() {
  const cells = [];
  for (const run of galleryState.runs) {
    // 「按模板筛选」下拉：选了模板就只留这个模板出的图（change 后 renderGallery 重绘）
    if (galleryState.template && run.template_name !== galleryState.template) continue;
    for (const image of run.images || []) {
      const favorite = galleryState.favorites.has(imageKey(image));
      if (galleryState.filter === "fav" && !favorite) continue;
      cells.push({ run, image, favorite });
    }
  }
  return cells;
}

function galleryBarMarkup() {
  const names = [...new Set(galleryState.runs.map((run) => run.template_name))].filter(Boolean);
  const options = names
    .map(
      (name) =>
        `<option value="${escapeHtml(name)}" ${galleryState.template === name ? "selected" : ""}>${escapeHtml(name)}</option>`,
    )
    .join("");
  return `
    <div class="gal-bar">
      <button class="chip ${galleryState.filter === "all" ? "active" : ""}" data-gal-filter="all">全部</button>
      <button class="chip ${galleryState.filter === "fav" ? "active" : ""}" data-gal-filter="fav">♥ 收藏</button>
      <select id="gal-template" class="gal-select">
        <option value="">全部模板</option>${options}
      </select>
      <button class="chip ${galleryState.selecting ? "active" : ""}" data-gal-select>
        ${galleryState.selecting ? "退出选择" : "选择"}
      </button>
    </div>
    ${galleryState.selecting ? selectionBarMarkup() : ""}`;
}

function selectionBarMarkup() {
  const count = galleryState.selected.size;
  return `
    <div class="sel-bar">
      <span class="sel-count">已选 ${count} 张</span>
      <button data-sel-action="compare" ${count === 2 ? "" : "disabled"}>对比</button>
      <button data-sel-action="fav" ${count ? "" : "disabled"}>♥ 收藏</button>
      <button data-sel-action="unfav" ${count ? "" : "disabled"}>取消收藏</button>
      ${isLimited() ? "" : `<button class="danger" data-sel-action="delete" ${count ? "" : "disabled"}>删除</button>`}
    </div>`;
}

function renderGallery() {
  const cells = galleryCells();
  if (!cells.length) {
    view.innerHTML = `
      ${galleryBarMarkup()}
      <div class="empty">
        <span class="empty-icon">🖼️</span>
        ${galleryState.runs.length ? "没有符合条件的图片" : "还没有生成记录<br />去「生成」页试试"}
      </div>`;
    return;
  }

  state.galleryItems = cells.map(({ run, image }) => ({
    image,
    prompt: run.prompt || "",
    negative: run.negative || "",
    template_name: run.template_name,
    created_at: run.created_at,
    image_index: (run.images || []).indexOf(image) + 1,
    template_id: run.template_id,
    params: run.params || {},
  }));

  const groups = new Map();
  cells.forEach((cell, index) => {
    const key = dayKey(cell.run.created_at);
    if (!groups.has(key)) groups.set(key, []);
    groups.get(key).push({ ...cell, index });
  });

  let html = galleryBarMarkup();
  for (const [day, dayCells] of groups) {
    html += `<div class="day-title">${escapeHtml(day)}</div><div class="gallery-grid">`;
    for (const cell of dayCells) {
      const selected = galleryState.selected.has(cell.index);
      html += `
        <div class="g-cell${selected ? " sel" : ""}">
          <button class="g-item" data-gallery="${cell.index}">
            <img src="${imageUrl(cell.image, 480)}" loading="lazy" alt="" />
          </button>
          <button class="g-fav${cell.favorite ? " on" : ""}" data-fav="${cell.index}"
                  title="${cell.favorite ? "取消收藏" : "收藏"}">${cell.favorite ? "♥" : "♡"}</button>
          <div class="g-meta">${escapeHtml(timeLabel(cell.run.created_at))} · ${escapeHtml(cell.run.template_name)}</div>
        </div>`;
    }
    html += "</div>";
  }
  view.innerHTML = html;
}

async function toggleFavorite(index) {
  const item = state.galleryItems[index];
  if (!item) return;
  const generation = viewGeneration;
  const on = await toggleFavoriteImage(item.image);
  if (generation !== viewGeneration) return;
  // 在「收藏」筛选下取消收藏会让格子消失，选中集跟着清空免得错位
  galleryState.selected.clear();
  renderGallery();
  toast(on ? "已收藏" : "已取消收藏");
}

async function toggleFavoriteImage(image) {
  const key = imageKey(image);
  const on = !galleryState.favorites.has(key);
  try {
    await request("/workbench/api/favorites", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ ...image, on }),
    });
    if (on) galleryState.favorites.add(key);
    else galleryState.favorites.delete(key);
    return on;
  } catch (error) {
    toast(`操作失败：${error.message}`, true);
    return !on;
  }
}

let favoritesPromise = null;
function ensureFavorites() {
  if (!favoritesPromise) {
    const generation = viewGeneration;
    favoritesPromise = request("/workbench/api/favorites")
      .then((data) => {
        if (generation === viewGeneration) {
          galleryState.favorites = new Set(data.favorites || []);
        }
      })
      .catch(() => {});
  }
  return favoritesPromise;
}

async function applySelectionAction(action) {
  const picked = [...galleryState.selected].map((index) => state.galleryItems[index]).filter(Boolean);
  if (!picked.length) return;
  const generation = viewGeneration;

  if (action === "compare") {
    if (picked.length === 2) openCompare(picked[0], picked[1]);
    return;
  }

  if (action === "delete") {
    if (!window.confirm(`删除选中的 ${picked.length} 张图？文件会从磁盘删掉，不可恢复。`)) return;
    try {
      const data = await request("/workbench/api/images/delete", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ items: picked.map((item) => item.image) }),
      });
      if (generation !== viewGeneration) return;
      galleryState.selected.clear();
      toast(`已删除 ${data.removed} 张`);
      await reloadGallery(generation);
    } catch (error) {
      if (generation !== viewGeneration) return;
      toast(`删除失败：${error.message}`, true);
    }
    return;
  }

  const on = action === "fav";
  try {
    for (const item of picked) {
      await request("/workbench/api/favorites", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ ...item.image, on }),
      });
      if (generation !== viewGeneration) return;
      const key = imageKey(item.image);
      if (on) galleryState.favorites.add(key);
      else galleryState.favorites.delete(key);
    }
    if (generation !== viewGeneration) return;
    galleryState.selected.clear();
    renderGallery();
    toast(on ? "已收藏" : "已取消收藏");
  } catch (error) {
    if (generation !== viewGeneration) return;
    toast(`操作失败：${error.message}`, true);
  }
}

async function reloadGallery(expectedGeneration = viewGeneration) {
  const generation = expectedGeneration;
  const [data, favData] = await Promise.all([
    request("/workbench/api/gallery?limit=120"),
    request("/workbench/api/favorites").catch(() => ({ favorites: [] })),
  ]);
  if (generation !== viewGeneration) return;
  galleryState.runs = data.runs || [];
  galleryState.favorites = new Set(favData.favorites || []);
  renderGallery();
}

async function showGallery() {
  const generation = ++viewGeneration;
  clearPoll();
  stopQueuePoll();
  hideAdminFrame();
  setTab("gallery");
  tabbar.hidden = false;
  document.body.classList.add("has-tabs");
  actionbar.hidden = true;
  backBtn.hidden = true;
  titleEl.textContent = "图库";
  galleryState.selecting = false;
  galleryState.selected.clear();
  view.innerHTML = skeletonGridMarkup();

  try {
    await reloadGallery(generation);
  } catch (error) {
    if (generation !== viewGeneration) return;
    view.innerHTML = `<div class="empty">加载失败：${escapeHtml(error.message)}</div>`;
  }
}

/* ------------------------------------------------------------------ 队列 */

let queueTimer = null;

const RUN_STATUS_LABEL = {
  queued: "排队中",
  running: "生成中",
  done: "已完成",
  partial: "部分完成",
  error: "失败",
  cancelled: "已取消",
  timeout: "超时",
};

function stopQueuePoll() {
  if (queueTimer) {
    clearInterval(queueTimer);
    queueTimer = null;
  }
}

function queueTimeText(timestamp) {
  if (!timestamp) return "";
  const date = new Date(timestamp * 1000);
  const pad = (value) => String(value).padStart(2, "0");
  return `${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

function renderQueue() {
  if (!state.queueRuns.length) {
    view.innerHTML = `
      <div class="empty">
        <span class="empty-icon">📋</span>
        队列里还没有任务<br />
        去「生成」页提交一张
      </div>`;
    return;
  }
  view.innerHTML = state.queueRuns
    .map((run) => {
      const status = RUN_STATUS_LABEL[run.status] || run.status || "未知";
      const running = run.status === "queued" || run.status === "running";
      const bits = [status, queueTimeText(run.created_at)];
      if (run.image_count) bits.push(`${run.image_count} 张`);
      if (run.addr) bits.push(run.addr);
      const error = run.status === "error" && run.error ? `<div class="lock-note">${escapeHtml(run.error)}</div>` : "";
      return `
        <div class="card">
          <div class="card-row">
            <div class="grow">
              <div class="name">${escapeHtml(run.template_name || "未命名模板")}</div>
              <div class="meta">${escapeHtml(bits.filter(Boolean).join(" · "))}</div>
              ${error}
            </div>
            ${running ? `<button class="cancel-btn" data-qcancel="${escapeHtml(run.id)}">取消</button>` : ""}
          </div>
        </div>`;
    })
    .join("");
}

async function reloadQueue(expectedGeneration = viewGeneration) {
  const generation = expectedGeneration;
  const data = await request("/workbench/api/runs?limit=30");
  if (generation !== viewGeneration) return;
  state.queueRuns = data.runs || [];
  renderQueue();
}

async function showQueue() {
  const generation = ++viewGeneration;
  clearPoll();
  stopQueuePoll();
  hideAdminFrame();
  setTab("queue");
  tabbar.hidden = false;
  document.body.classList.add("has-tabs");
  actionbar.hidden = true;
  backBtn.hidden = true;
  titleEl.textContent = "队列";
  view.innerHTML = skeletonListMarkup(3);

  try {
    await reloadQueue(generation);
  } catch (error) {
    if (generation !== viewGeneration) return;
    view.innerHTML = `<div class="empty">加载失败：${escapeHtml(error.message)}</div>`;
  }
  if (generation !== viewGeneration) return;
  // 停在队列页时 4 秒一刷；切走后回调自己退出，不会打空请求
  queueTimer = setInterval(() => {
    if (document.hidden || passwordChangeRequired || state.tab !== "queue" || generation !== viewGeneration) return;
    reloadQueue(generation).catch(() => {});
  }, 4000);
}

/* ------------------------------------------------------------------ 设置 */

async function showSettings() {
  const generation = ++viewGeneration;
  clearPoll();
  stopQueuePoll();
  hideAdminFrame();
  setTab("settings");
  tabbar.hidden = false;
  document.body.classList.add("has-tabs");
  actionbar.hidden = true;
  backBtn.hidden = true;
  titleEl.textContent = "设置";
  view.innerHTML = skeletonListMarkup(2);

  let me = null;
  let loadError = null;
  try {
    me = await request("/workbench/api/me");
  } catch (error) {
    loadError = error;
    /* 只有明确 401 才当作会话失效回登录页；网络错误 / 500 等保留页面并提示 */
    if (error && error.status === 401) {
      redirectToLoginOnce();
      return;
    }
    if (error && error.code === "password_change_required") return;
  }
  if (generation !== viewGeneration) return;
  if (passwordChangeRequired) return;
  if (!me) {
    view.innerHTML = `
      <div class="card">
        <div class="name">读取账号信息失败</div>
        <div class="meta">${escapeHtml((loadError && loadError.message) || "请稍后重试")}</div>
      </div>
      <div class="card">
        <div class="card-row">
          <div class="grow">
            <div class="name">退出登录</div>
            <div class="meta">清掉这台设备的登录，服务端会话同时失效</div>
          </div>
          <button class="mini-btn" data-logout>退出</button>
        </div>
      </div>`;
    return;
  }
  const account = me.account || null;
  const admin = me.admin === true;
  // 权限只看账号角色，与公网/局域网/Tailscale 线路无关。
  const who = account
    ? `${escapeHtml(account.username)} · ${admin ? "管理员" : "普通账号"}`
    : "未登录";
  view.innerHTML = `
    <div class="card">
      <div class="name">当前连接</div>
      <div class="meta">${escapeHtml(location.origin)}</div>
    </div>
    <div class="card">
      <div class="name">当前身份</div>
      <div class="meta">${who}</div>
    </div>
    <div class="card">
      <div class="card-row">
        <div class="grow">
          <div class="name">外观</div>
          <div class="meta">当前：${themeLabel(themePreference())}（点击切换 深色 / 浅色 / 跟随系统）</div>
        </div>
        <button class="mini-btn" data-theme-cycle>切换</button>
      </div>
    </div>
    <div class="card">
      <div class="card-row">
        <div class="grow">
          <div class="name">管理</div>
          <div class="meta">${admin ? "发布模板、管账号、看运行状态" : "只有管理员能打开"}</div>
        </div>
        <button class="mini-btn" data-open-admin ${admin ? "" : "disabled"}>打开</button>
      </div>
    </div>
    <div class="card">
      <div class="card-row">
        <div class="grow">
          <div class="name">退出登录</div>
          <div class="meta">清掉这台设备的登录，服务端会话同时失效</div>
        </div>
        <button class="mini-btn" data-logout>退出</button>
      </div>
    </div>`;
}

/* ------------------------------------------------------------------ 表单 */

/* 模型/采样/分块这类不常改的参数，默认折进「高级参数」，免得一屏拉不完 */
const ADVANCED_PATTERN =
  /(sampler|scheduler|cfg|sampling|shift|weight_dtype|unet|clip_name|lora|strength|vae_name|tile_|mask_blur|seam_fix|mode_type|force_uniform|tiled_decode|vram_threshold|cleaning_interval|strict_mode|batch_size|loader)/i;

function isAdvancedParam(param) {
  const text = `${param.input || ""} ${param.key || ""} ${param.label || ""}`;
  return ADVANCED_PATTERN.test(text);
}

/* 非管理员可以改提示词、参考图和随机种子（服务端同样允许），其余参数由管理员锁定 */
function canEditParam(param) {
  if (state.admin) return true;
  if (param.type === "text" || param.type === "image") return true;
  return param.type === "number" && Boolean(param.random);
}

const LOCK_TAG = '<span class="lock-tag">🔒</span>';

function fieldMarkup(param, index) {
  const id = `param-${index}`;
  const value = param.type === "image"
    ? (state.values[param.key] ?? "")
    : (state.values[param.key] ?? param.default ?? "");
  const label = escapeHtml(param.label || param.input || param.key);
  const locked = !canEditParam(param);
  const tag = locked ? LOCK_TAG : "";
  const off = locked ? " disabled" : "";

  if (param.type === "text") {
    return `
      <div class="field">
        <div class="lib-row">
          <label for="${id}"><span>${label}</span></label>
          <button class="lib-btn" type="button" data-lib="${index}" title="提示词库">📚</button>
        </div>
        <textarea id="${id}" data-key="${escapeHtml(param.key)}">${escapeHtml(value)}</textarea>
      </div>`;
  }

  if (param.type === "number") {
    const numberAttr = (raw, fallback = "") => {
      if (raw === null || raw === undefined || raw === "") return fallback;
      const num = Number(raw);
      return Number.isFinite(num) ? String(num) : fallback;
    };
    const min = escapeHtml(numberAttr(param.min, ""));
    const max = escapeHtml(numberAttr(param.max, ""));
    const rawStep = param.step ?? (param.integer ? 1 : "any");
    const step = escapeHtml(
      String(rawStep).trim().toLowerCase() === "any"
        ? "any"
        : numberAttr(rawStep, param.integer ? "1" : "any"),
    );
    if (param.random) {
      // 种子锁定后仍然保留「每次随机」，否则每次都是同一张图
      const randomChecked = state.randomSeeds?.[param.key] !== false;
      return `
        <div class="field${locked ? " locked" : ""}">
          <div class="field-head">
            <label for="${id}">${label}${tag}</label>
            <label class="inline-check"><input id="${id}-random" type="checkbox" ${randomChecked ? "checked" : ""} /> 每次随机</label>
          </div>
          <input id="${id}" type="number" data-key="${escapeHtml(param.key)}"
                 value="${escapeHtml(value)}" min="${min}" max="${max}" step="${step}"${off} />
        </div>`;
    }
    // 有明确区间就配一条滑块，手指比数字输入框好调得多
    const lo = Number(param.min);
    const hi = Number(param.max);
    const useSlider =
      Number.isFinite(lo) && Number.isFinite(hi) && hi > lo && hi - lo <= 10000;
    if (useSlider) {
      return `
        <div class="field${locked ? " locked" : ""}">
          <label for="${id}"><span>${label}${tag}</span></label>
          <div class="number-row">
            <input id="${id}-range" class="range" type="range"
                   min="${min}" max="${max}" step="${step}" value="${escapeHtml(value)}"${off} />
            <input id="${id}" class="num" type="number" data-key="${escapeHtml(param.key)}"
                   value="${escapeHtml(value)}" min="${min}" max="${max}" step="${step}"${off} />
          </div>
        </div>`;
    }
    return `
      <div class="field${locked ? " locked" : ""}">
        <label for="${id}"><span>${label}${tag}</span></label>
        <input id="${id}" type="number" data-key="${escapeHtml(param.key)}"
               value="${escapeHtml(value)}" min="${min}" max="${max}" step="${step}"${off} />
      </div>`;
  }

  if (param.type === "bool") {
    return `
      <div class="field${locked ? " locked" : ""}">
        <label><span>${label}${tag}</span></label>
        <div class="switch">
          <input id="${id}" type="checkbox" data-key="${escapeHtml(param.key)}" ${value ? "checked" : ""}${off} />
          <span>${value ? "开启" : "关闭"}</span>
        </div>
      </div>`;
  }

  if (param.type === "select") {
    const options = (param.options || []).map((option) => {
      const selected = String(option) === String(value) ? "selected" : "";
      return `<option value="${escapeHtml(option)}" ${selected}>${escapeHtml(option)}</option>`;
    }).join("");
    return `
      <div class="field${locked ? " locked" : ""}">
        <label for="${id}"><span>${label}${tag}</span></label>
        <select id="${id}" data-key="${escapeHtml(param.key)}"${off}>${options}</select>
      </div>`;
  }

  if (param.type === "image") {
    return `
      <div class="field">
        <label><span>${label}</span><span class="value" id="${id}-hint">${value ? "已上传" : "未选择"}</span></label>
        <div class="file-row">
          <input id="${id}" type="file" accept="image/*" data-key="${escapeHtml(param.key)}" />
          <button class="mini-btn ref-gallery-btn" type="button" data-ref-gallery="${index}">从作品选择</button>
          <img id="${id}-thumb" class="thumb" alt="" ${value ? `src="${imageUrl({ filename: value, type: "input" }, 160)}"` : 'style="display:none"'} />
        </div>
      </div>`;
  }

  return "";
}

/* ---------------- 参数预设：一个模板存多套参数 ---------------- */

function presetKey(templateId) {
  return `wb_presets:${templateId}`;
}

function loadPresets(templateId) {
  try {
    const list = JSON.parse(localStorage.getItem(presetKey(templateId)) || "[]");
    return Array.isArray(list) ? list : [];
  } catch {
    return [];
  }
}

function savePresets(templateId, presets) {
  try {
    localStorage.setItem(presetKey(templateId), JSON.stringify(presets));
  } catch {
    /* 隐私模式下忽略 */
  }
}

function presetBarMarkup(templateId) {
  const presets = loadPresets(templateId);
  const options = presets
    .map((preset, index) => `<option value="${index}">${escapeHtml(preset.name)}</option>`)
    .join("");
  return `
    <div class="preset-bar">
      <select id="preset-select" class="gal-select">
        <option value="">预设 ${presets.length ? `（${presets.length}）` : ""}</option>${options}
      </select>
      <button class="chip" type="button" data-preset="save">＋存为预设</button>
      <button class="chip" type="button" data-preset="delete">删除</button>
    </div>`;
}

function applyPresetValues(values) {
  const params = orderParams(state.template?.manifest?.params || []);
  params.forEach((param, index) => {
    if (!canEditParam(param)) return;
    const input = document.getElementById(`param-${index}`);
    if (!input) return;
    if (param.random && param.type === "number") {
      const toggle = document.getElementById(`param-${index}-random`);
      if (!toggle) return;
      const hasFixed = Boolean(
        values
        && Object.prototype.hasOwnProperty.call(values, param.key)
        && values[param.key] !== null
        && values[param.key] !== undefined
        && values[param.key] !== "",
      );
      toggle.checked = !hasFixed;
      state.randomSeeds[param.key] = !hasFixed;
      if (hasFixed) input.value = values[param.key];
      else {
        input.value = param.default ?? "";
        delete state.values[param.key];
      }
      toggle.dispatchEvent(new Event("change", { bubbles: true }));
      return;
    }
    if (!values || !(param.key in values)) return;
    if (param.type === "image") {
      // 文件输入框不能由脚本赋值：直接把已上传文件名写回状态并刷新提示与缩略图
      const selected = values[param.key];
      if (typeof selected === "string" && selected.trim()) {
        state.values[param.key] = selected;
        const hint = document.getElementById(`param-${index}-hint`);
        if (hint) hint.textContent = "已上传";
        const thumb = document.getElementById(`param-${index}-thumb`);
        if (thumb) {
          thumb.src = `${imageUrl({ filename: selected, type: "input" }, 160)}&t=${Date.now()}`;
          thumb.style.display = "";
        }
      }
      return;
    }
    if (param.type === "bool") input.checked = Boolean(values[param.key]);
    else input.value = values[param.key];
    const range = document.getElementById(`param-${index}-range`);
    if (range) range.value = input.value;
    input.dispatchEvent(new Event("input", { bubbles: true }));
  });
}

function bindPresetBar(templateId) {
  const bar = view.querySelector(".preset-bar");
  if (!bar) return;

  bar.addEventListener("change", (event) => {
    if (event.target.id !== "preset-select") return;
    if (!event.target.value) return;
    const presets = loadPresets(templateId);
    const preset = presets[Number(event.target.value)];
    if (!preset) return;
    applyPresetValues(preset.values);
    toast(`已套用预设「${preset.name}」`);
  });

  bar.addEventListener("click", (event) => {
    const button = event.target.closest("[data-preset]");
    if (!button) return;
    const presets = loadPresets(templateId);
    const select = document.getElementById("preset-select");
    const selectedValue = select?.value ?? "";
    const index = selectedValue === "" ? NaN : Number(selectedValue);

    if (button.dataset.preset === "save") {
      const suggested = Number.isInteger(index) && presets[index] ? presets[index].name : "";
      const name = window.prompt("给这套参数起个名字（同名会覆盖）", suggested);
      if (!name || !name.trim()) return;
      const values = {};
      for (const [key, value] of Object.entries(state.values)) {
        if (value !== "" && value !== null && value !== undefined) values[key] = value;
      }
      const entry = { name: name.trim().slice(0, 20), values };
      const exist = presets.findIndex((preset) => preset.name === entry.name);
      if (exist >= 0) presets[exist] = entry;
      else presets.push(entry);
      savePresets(templateId, presets);
      refreshPresetBar(templateId);
      toast(`已保存预设「${entry.name}」`);
      return;
    }

    if (!Number.isInteger(index) || !presets[index]) {
      toast("先在下拉里选一个预设", true);
      return;
    }
    const name = presets[index].name;
    if (!window.confirm(`删除预设「${name}」？`)) return;
    presets.splice(index, 1);
    savePresets(templateId, presets);
    refreshPresetBar(templateId);
    toast("已删除预设");
  });
}

function refreshPresetBar(templateId) {
  const bar = view.querySelector(".preset-bar");
  if (!bar) return;
  bar.outerHTML = presetBarMarkup(templateId);
  bindPresetBar(templateId);
}

async function openTemplate(id, preset = null) {
  const generation = ++viewGeneration;
  clearPoll();
  view.innerHTML = skeletonListMarkup(5);
  try {
    const data = await request(`/workbench/api/templates/${id}`);
    if (generation !== viewGeneration) return;
    state.template = data.template;
    state.admin = data.template.admin === true;
    state.values = {};

    const allParams = data.template.manifest?.params || [];
    state.randomSeeds = {};
    if (preset && typeof preset === "object") {
      // 被锁住的参数不吃「用这张的参数再生成」，免得看起来能改其实改不了
      const validKeys = new Set(allParams.filter(canEditParam).map((item) => item.key));
      for (const [key, value] of Object.entries(preset)) {
        if (validKeys.has(key) && value !== null && value !== undefined) {
          state.values[key] = value;
        }
      }
    }
    // 显式跟踪每个随机参数的开关：preset/复用里带了具体种子值 = 固定种子，其余按随机。
    for (const param of allParams) {
      if (!param.random || param.type !== "number") continue;
      const raw = state.values[param.key];
      const hasFixed = Object.prototype.hasOwnProperty.call(state.values, param.key)
        && raw !== null && raw !== undefined && raw !== "";
      state.randomSeeds[param.key] = !hasFixed;
      if (!hasFixed) delete state.values[param.key];
    }

    titleEl.textContent = data.template.name;
    backBtn.hidden = false;
    tabbar.hidden = true;
    document.body.classList.remove("has-tabs");
    actionbar.hidden = false;
    saveBtn.hidden = !state.admin;
    renderBatchButtons();
    setBusy(false);

    const params = orderParams(data.template.manifest?.params || []);
    const entries = params.map((param, index) => ({ param, index }));
    const basic = entries.filter((entry) => !isAdvancedParam(entry.param));
    const advanced = entries.filter((entry) => isAdvancedParam(entry.param));
    view.innerHTML = `
      ${presetBarMarkup(data.template.id)}
      ${state.admin ? "" : '<div class="lock-note">🔒 管理员已锁定生成参数，你可以改提示词、传参考图，调好点「生成」即可</div>'}
      ${basic.map((entry) => fieldMarkup(entry.param, entry.index)).join("")}
      ${
        advanced.length
          ? `<details class="adv"><summary>高级参数（${advanced.length}）</summary>
               ${advanced.map((entry) => fieldMarkup(entry.param, entry.index)).join("")}
             </details>`
          : ""
      }
      <div id="result"></div>
      <div class="foot-note">数据只在这台电脑上，不上传云端</div>`;

    bindFields(params);
    bindPresetBar(data.template.id);
    view.querySelectorAll("textarea").forEach((el) => autoGrow(el));
    // 折叠里的 textarea 展开后要重新量高度
    view.querySelectorAll("details.adv").forEach((box) => {
      box.addEventListener("toggle", () => {
        if (!box.open) return;
        box.querySelectorAll("textarea").forEach((el) => autoGrow(el));
      });
    });

    // 之前提交的任务还在跑：进来就直接接着显示进度
    const savedRun = readActiveRun();
    if (savedRun && savedRun.templateId === id) {
      setBusy(true, "生成中…");
      pollRun(savedRun.runId);
    }
  } catch (error) {
    if (generation !== viewGeneration) return;
    if (isLimited()) {
      toast("试用已结束，现在只能查看和保存已生成的图片", true);
      await showGallery();
      return;
    }
    view.innerHTML = `<div class="empty">加载失败：${escapeHtml(error.message)}</div>`;
  }
}

function bindFields(params) {
  params.forEach((param, index) => {
    const id = `param-${index}`;
    const el = document.getElementById(id);
    if (!el) return;

    const randomToggle = document.getElementById(`${id}-random`);
    if (randomToggle) {
      const locked = !canEditParam(param);
      randomToggle.checked = state.randomSeeds?.[param.key] !== false;
      const apply = () => {
        const isRandom = randomToggle.checked;
        state.randomSeeds[param.key] = isRandom;
        el.disabled = locked || isRandom;
        if (isRandom) {
          delete state.values[param.key];
        } else {
          state.values[param.key] = el.value;
        }
      };
      randomToggle.addEventListener("change", apply);
      el.addEventListener("input", () => {
        if (!randomToggle.checked) state.values[param.key] = el.value;
      });
      apply();
      return;
    }

    const range = document.getElementById(`${id}-range`);
    if (range) {
      range.addEventListener("input", () => {
        el.value = range.value;
        el.dispatchEvent(new Event("input", { bubbles: true }));
      });
      el.addEventListener("input", () => {
        range.value = el.value;
      });
    }

    if (param.type === "image") {
      el.addEventListener("change", async () => {
        const file = el.files?.[0];
        if (!file) return;
        try {
          await uploadReferenceFile(param, id, file);
        } catch (error) {
          const hint = document.getElementById(`${id}-hint`);
          if (hint) hint.textContent = `失败：${error.message}`;
        }
      });
      const galleryButton = document.querySelector(`[data-ref-gallery="${index}"]`);
      if (galleryButton) {
        galleryButton.addEventListener("click", () => openReferenceGallery(param, id));
      }
      return;
    }

    if (el.tagName === "TEXTAREA") {
      el.addEventListener("input", () => autoGrow(el));
      autoGrow(el);
    }

    const libButton = document.querySelector(`[data-lib="${index}"]`);
    if (libButton) {
      libButton.addEventListener("click", () => openPromptLibrary(param, el));
    }

    const commit = () => {
      if (param.type === "bool") {
        state.values[param.key] = el.checked;
        const text = el.parentElement?.querySelector("span");
        if (text) text.textContent = el.checked ? "开启" : "关闭";
      } else {
        state.values[param.key] = el.value;
      }
    };
    el.addEventListener("input", commit);
    el.addEventListener("change", commit);
    commit();
  });
}

/* ------------------------------------------------------------------ 生成 */

/* 记住正在跑的任务：关掉页面或退回列表后，回来还能接着看进度 */
const ACTIVE_RUN_KEY = "wb_active_run";

function rememberActiveRun(info) {
  try {
    localStorage.setItem(ACTIVE_RUN_KEY, JSON.stringify(info));
  } catch {
    /* 隐私模式下写不了，忽略 */
  }
}

function forgetActiveRun() {
  try {
    localStorage.removeItem(ACTIVE_RUN_KEY);
  } catch {
    /* 同上 */
  }
}

function readActiveRun() {
  try {
    return JSON.parse(localStorage.getItem(ACTIVE_RUN_KEY) || "null");
  } catch {
    return null;
  }
}

function renderRun(run) {
  const box = document.getElementById("result");
  if (!box) return;

  const items = run.items || [];
  const done = items.filter((item) => item.status === "done").length;
  const labels = {
    queued: "排队中…",
    running: `生成中 ${done}/${items.length}`,
    done: `完成，共 ${done} 张`,
    partial: `部分完成 ${done}/${items.length}`,
    cancelled: "已取消",
    error: "生成失败",
  };
  const statusText = labels[run.status] || run.status;

  const images = items.flatMap((item) => item.images || []);
  const errors = items
    .filter((item) => item.error)
    .map((item) => `#${item.index + 1}: ${friendlyError(item.error)}`);
  const running = run.status === "queued" || run.status === "running";

  state.resultItems = images.map((image, index) => ({
    image,
    prompt: textParamValue(false),
    negative: textParamValue(true),
    template_name: state.template?.name,
    created_at: Date.now() / 1000,
    image_index: index + 1,
    template_id: state.template?.id,
    params: { ...state.values },
  }));

  box.innerHTML = `
    ${running ? '<div class="progress"></div>' : ""}
    <div class="status">${escapeHtml(statusText)}</div>
    ${running && state.activeRunId ? '<button class="cancel-btn" data-cancel="1">取消生成</button>' : ""}
    ${images.length ? `<div class="grid">${images.map((image, index) => `<button class="g-item" data-result="${index}"><img src="${imageUrl(image, 480)}" loading="lazy" alt="" /></button>`).join("")}</div>` : ""}
    ${errors.length ? `<div class="status error-text">${errors.map((line) => escapeHtml(line).replace(/\n/g, "<br />")).join("<br />")}</div>` : ""}`;
}

function pollRun(runId) {
  clearPoll();
  const serial = pollSerial;
  const generation = viewGeneration;
  state.activeRunId = runId;
  let failures = 0;
  const schedule = (delay) => {
    if (serial !== pollSerial || generation !== viewGeneration) return;
    state.pollTimer = setTimeout(tick, delay);
  };
  const tick = async () => {
    if (passwordChangeRequired || serial !== pollSerial || generation !== viewGeneration) return;
    // 页面在后台时降低轮询频率，避免常驻耗电；回到前台立即刷新。
    if (document.hidden) {
      schedule(5000);
      return;
    }
    try {
      const data = await request(`/workbench/api/runs/${runId}`);
      if (serial !== pollSerial || generation !== viewGeneration) return;
      failures = 0;
      renderRun(data.run);
      if (["done", "error", "partial", "cancelled"].includes(data.run.status)) {
        state.activeRunId = null;
        forgetActiveRun();
        clearPoll();
        setBusy(false);
        return;
      }
    } catch (error) {
      if (serial !== pollSerial || generation !== viewGeneration) return;
      if (error && (error.code === "password_change_required" || error.status === 401)) {
        clearPoll();
        return;
      }
      // 只有任务确实不存在（404）才放弃跟踪；弱网/超时等临时错误继续重试，
      // 绝不能在任务仍在跑时清掉 activeRunId，否则用户会重复提交。
      if (error && error.status === 404) {
        state.activeRunId = null;
        const box = document.getElementById("result");
        if (box) box.innerHTML = `<div class="status error-text">${escapeHtml(friendlyError(error.message)).replace(/\n/g, "<br />")}</div>`;
        forgetActiveRun();
        clearPoll();
        setBusy(false);
        return;
      }
      failures += 1;
      const box = document.getElementById("result");
      if (box && failures >= 2) {
        const hint = box.querySelector(".run-progress-status") || box.querySelector(".status");
        if (hint) hint.textContent = "网络不稳定，正在重试…";
      }
      schedule(Math.min(8000, 1500 + failures * 1000));
      return;
    }
    schedule(1500);
  };
  tick();
}

async function onGenerate() {
  if (!state.template) return;
  const limit = state.limit;
  if (limit && (limit.expired || limit.remaining === 0)) {
    toast(limit.expired ? "试用已过期，不能生成" : "试用张数已用完，不能生成", true);
    return;
  }
  if (limit && limit.remaining != null && state.batch > limit.remaining) {
    toast(`张数不够：还剩 ${limit.remaining} 张，你选了 ${state.batch} 张`, true);
    return;
  }
  const hasText = (state.template.manifest?.params || []).some((param) => param.type === "text");
  if (hasText && !textParamValue(false).trim()) {
    if (!window.confirm("提示词是空的，仍然生成？")) return;
  }
  setBusy(true, "提交中…");
  try {
    const randomSeeds = Object.entries(state.randomSeeds || {})
      .filter(([, enabled]) => enabled)
      .map(([key]) => key);
    const data = await request("/workbench/api/generate", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        template_id: state.template.id,
        params: state.values,
        batch: state.batch,
        random_seeds: randomSeeds,
      }),
    });
    renderRun({ status: "queued", items: [] });
    const resultBox = document.getElementById("result");
    if (resultBox) resultBox.scrollIntoView({ behavior: "smooth", block: "start" });
    setBusy(true, "生成中…");
    rememberActiveRun({
      runId: data.run_id,
      templateId: state.template.id,
      name: state.template.name,
      at: Date.now(),
    });
    loadLimit();
    pollRun(data.run_id);
  } catch (error) {
    const box = document.getElementById("result");
    if (box) box.innerHTML = `<div class="status error-text">${escapeHtml(error.message)}</div>`;
    setBusy(false);
    loadLimit();
  }
}

async function cancelActiveRun() {
  if (!state.activeRunId) return;
  if (!window.confirm("取消这次生成？已经画出来的那张会保留。")) return;
  try {
    await request(`/workbench/api/runs/${state.activeRunId}/cancel`, { method: "POST" });
    toast("已发送取消");
  } catch (error) {
    toast(`取消失败：${error.message}`, true);
  }
}

/* 打开页面时，如果上次的任务还在跑，直接跳回那个模板继续显示进度 */
async function resumeActiveRun() {
  const saved = readActiveRun();
  if (!saved || !saved.runId || !saved.templateId) return;
  const generation = viewGeneration;
  try {
    const data = await request(`/workbench/api/runs/${saved.runId}`);
    if (generation !== viewGeneration) return;
    if (!["queued", "running"].includes(data.run?.status)) {
      forgetActiveRun();
      return;
    }
    toast("已恢复上次的生成任务");
    if (generation !== viewGeneration) return;
    await openTemplate(saved.templateId);
  } catch {
    if (generation === viewGeneration) forgetActiveRun();
  }
}

/* ------------------------------------------------------------------ 提示词库 */

function closePromptLibrary() {
  const modal = document.getElementById("lib-modal");
  if (modal) modal.remove();
}

/* 提示词库分正向 / 反向：按字段标签或连接名判断，认不出来的按正向处理 */
function promptKindOf(param) {
  const text = `${param?.label || ""} ${param?.input || ""} ${param?.key || ""}`.toLowerCase();
  return /反向|negative|反相/.test(text) ? "negative" : "positive";
}

const PROMPT_THEME_LABELS = [
  "人像写真", "夏日海边", "冬日雪景", "都市夜景", "街拍日常", "室内居家",
  "校园青春", "古风国风", "二次元动漫", "赛博科幻", "自然旅拍", "职场商务",
  "复古胶片", "美食静物", "通用",
];

function promptThemesOf(prompt) {
  return Array.isArray(prompt?.themes) ? prompt.themes.filter(Boolean) : [];
}

async function fetchPrompts(kind) {
  try {
    const query = kind && kind !== "all" ? `?kind=${encodeURIComponent(kind)}` : "";
    const data = await request(`/workbench/api/prompts${query}`);
    return data.prompts || [];
  } catch {
    return [];
  }
}

async function openPromptLibrary(param, textarea) {
  closePromptLibrary();

  const fieldKind = promptKindOf(param);
  let kindFilter = fieldKind;
  let themeFilter = "all";

  const modal = document.createElement("div");
  modal.id = "lib-modal";
  modal.className = "lib-modal";
  modal.innerHTML = `
    <div class="lib-panel">
      <div class="lib-head">
        <h2>提示词库</h2>
        <button class="mini-btn" data-lib-close>✕</button>
      </div>
      <div class="lib-filter-row">
        <button class="lib-seg${fieldKind === "positive" ? " on" : ""}" type="button" data-lib-kind="positive">正向</button>
        <button class="lib-seg${fieldKind === "negative" ? " on" : ""}" type="button" data-lib-kind="negative">反向</button>
        <button class="lib-seg" type="button" data-lib-kind="all">全部</button>
      </div>
      <div class="lib-theme-row" id="lib-theme-row"></div>
      <div class="lib-search-row">
        <input id="lib-search" type="search" placeholder="搜索名字、内容或主题…" autocomplete="off" />
      </div>
      <div class="lib-list" id="lib-list"><div class="lib-empty">加载中…</div></div>
      <div class="lib-actions">
        <select id="lib-mode" class="lib-mode" aria-label="插入方式">
          <option value="replace">替换</option>
          <option value="append">追加</option>
        </select>
        <button id="lib-save">保存当前内容</button>
        <button class="primary" id="lib-cancel">关闭</button>
      </div>
    </div>`;
  document.body.appendChild(modal);

  const list = modal.querySelector("#lib-list");
  const searchEl = modal.querySelector("#lib-search");
  const themeRow = modal.querySelector("#lib-theme-row");
  let cache = [];

  const renderThemeRow = () => {
    themeRow.innerHTML = [
      `<button class="lib-theme-chip${themeFilter === "all" ? " on" : ""}" type="button" data-lib-theme="all">全部主题</button>`,
      ...PROMPT_THEME_LABELS.map((label) =>
        `<button class="lib-theme-chip${themeFilter === label ? " on" : ""}" type="button" data-lib-theme="${escapeHtml(label)}">${escapeHtml(label)}</button>`,
      ),
    ].join("");
  };
  renderThemeRow();

  const render = () => {
    const query = (searchEl.value || "").trim().toLowerCase();
    const prompts = cache.filter((item) => {
      if (item.disabled) return false;
      const themes = promptThemesOf(item);
      if (themeFilter !== "all" && !themes.includes(themeFilter)) return false;
      if (!query) return true;
      return `${item.label || ""} ${item.text || ""} ${item.template || ""} ${themes.join(" ")}`
        .toLowerCase()
        .includes(query);
    });

    if (!prompts.length) {
      const placeholder = cache.length
        ? "没有匹配的提示词"
        : kindFilter === "all"
          ? "还没有保存的提示词<br />写一段内容后点「保存当前内容」"
          : "这个类型还没有提示词<br />写一段内容后点「保存当前内容」";
      list.innerHTML = `<div class="lib-empty">${placeholder}</div>`;
      return;
    }

    // 按模板分组，找起来快
    const groups = new Map();
    for (const prompt of prompts) {
      const group = prompt.template || "未分组";
      if (!groups.has(group)) groups.set(group, []);
      groups.get(group).push(prompt);
    }
    let html = "";
    for (const [group, items] of groups) {
      html += `<div class="lib-group">${escapeHtml(group)}</div>`;
      html += items.map((prompt) => {
        const kind = prompt.kind === "negative" ? "negative" : "positive";
        const deletable = prompt.can_manage !== false;
        const themes = promptThemesOf(prompt);
        const themeHtml = themes.length
          ? `<div class="lib-themes">${themes.map((theme) => `<span class="lib-theme">${escapeHtml(theme)}</span>`).join("")}</div>`
          : prompt.themed === false
            ? '<div class="lib-themes"><span class="lib-theme pending">分类中</span></div>'
            : "";
        return `
      <div class="lib-item" data-pick="${escapeHtml(prompt.id)}">
        ${deletable ? `<button class="lib-del" data-del="${escapeHtml(prompt.id)}" title="删除">✕</button>` : ""}
        <div class="t">
          <span class="lib-kind ${kind}">${kind === "negative" ? "反向" : "正向"}</span>
          <span class="lib-label">${escapeHtml(prompt.label || "未命名")}</span>
          ${prompt.shared ? '<span class="lib-shared">共享</span>' : ""}
        </div>
        <div class="x">${escapeHtml(prompt.text)}</div>
        ${themeHtml}
      </div>`;
      }).join("");
    }
    list.innerHTML = html;
  };

  const reload = async () => {
    cache = await fetchPrompts(kindFilter);
    render();
  };

  await reload();
  searchEl.addEventListener("input", render);

  modal.addEventListener("click", async (event) => {
    if (
      event.target === modal
      || event.target.closest("[data-lib-close]")
      || event.target.id === "lib-cancel"
    ) {
      closePromptLibrary();
      return;
    }

    const seg = event.target.closest("[data-lib-kind]");
    if (seg) {
      const next = seg.dataset.libKind || "all";
      if (next !== kindFilter) {
        kindFilter = next;
        modal.querySelectorAll("[data-lib-kind]").forEach((node) => {
          node.classList.toggle("on", node === seg);
        });
        await reload();
      }
      return;
    }

    const themeBtn = event.target.closest("[data-lib-theme]");
    if (themeBtn) {
      themeFilter = themeBtn.dataset.libTheme || "all";
      renderThemeRow();
      render();
      return;
    }

    const del = event.target.closest("[data-del]");
    if (del) {
      try {
        await request(`/workbench/api/prompts/${del.dataset.del}`, { method: "DELETE" });
        await reload();
        toast("已删除提示词");
      } catch (error) {
        toast(`删除失败：${error.message}`, true);
      }
      return;
    }

    const pick = event.target.closest("[data-pick]");
    if (pick) {
      const found = cache.find((item) => item.id === pick.dataset.pick);
      if (found) {
        const modeEl = modal.querySelector("#lib-mode");
        const mode = modeEl ? modeEl.value : "replace";
        const current = textarea.value || "";
        if (mode === "append" && current.trim()) {
          const joiner = current.endsWith("\n") ? "" : "\n";
          textarea.value = `${current}${joiner}${found.text}`;
        } else {
          textarea.value = found.text;
        }
        state.values[param.key] = textarea.value;
        textarea.dispatchEvent(new Event("input", { bubbles: true }));
        autoGrow(textarea);
        closePromptLibrary();
        toast(`${mode === "append" ? "已追加" : "已插入"}「${found.label || "未命名"}」`);
      }
    }
  });

  modal.querySelector("#lib-save").addEventListener("click", async (event) => {
    event.stopPropagation();
    const text = textarea.value.trim();
    if (!text) {
      toast("当前内容为空", true);
      return;
    }
    const label = window.prompt("给这段内容起个名字（可留空）", param.label || "");
    if (label === null) return;
    try {
      await request("/workbench/api/prompts", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          text,
          label,
          kind: fieldKind,
          template: state.template?.name || "",
        }),
      });
      await reload();
      toast(`已保存到提示词库（${fieldKind === "negative" ? "反向" : "正向"}）`);
    } catch (error) {
      toast(`保存失败：${error.message}`, true);
    }
  });
}

/* ------------------------------------------------------------------ 事件 */

view.addEventListener("click", async (event) => {
  const queueCancel = event.target.closest("[data-qcancel]");
  if (queueCancel) {
    const generation = viewGeneration;
    try {
      await request(`/workbench/api/runs/${queueCancel.dataset.qcancel}/cancel`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: "{}",
      });
      if (generation !== viewGeneration) return;
      toast("已取消");
      await reloadQueue(generation);
    } catch (error) {
      if (generation !== viewGeneration) return;
      toast(`取消失败：${error.message}`, true);
    }
    return;
  }

  const themeButton = event.target.closest("[data-theme-cycle]");
  if (themeButton) {
    const next = THEME_CYCLE[(THEME_CYCLE.indexOf(themePreference()) + 1) % THEME_CYCLE.length];
    try {
      localStorage.setItem(THEME_KEY, next);
    } catch {
      /* 无痕模式禁用存储时只在本次生效 */
    }
    applyThemePreference(next);
    const meta = themeButton.closest(".card")?.querySelector(".meta");
    if (meta) meta.textContent = `当前：${themeLabel(next)}（点击切换 深色 / 浅色 / 跟随系统）`;
    return;
  }

  if (event.target.closest("[data-open-admin]")) {
    showAdminTab();
    return;
  }

  if (event.target.closest("[data-logout]")) {
    if (!window.confirm("退出登录？这台设备需要重新输入账号密码。")) return;
    try {
      await request("/workbench/api/logout", { method: "POST" });
    } catch {
      /* 服务端会话已经失效也不影响：本地照样回登录页 */
    }
    if (window.caches) {
      try {
        const keys = await caches.keys();
        await Promise.all(keys.filter((key) => key.startsWith("workbench-data-")).map((key) => caches.delete(key)));
      } catch {
        /* 清缓存失败不阻塞退出 */
      }
    }
    location.href = "/workbench/";
    return;
  }

  const cancelBtn = event.target.closest("[data-cancel]");
  if (cancelBtn) {
    await cancelActiveRun();
    return;
  }

  const favButton = event.target.closest("[data-fav]");
  if (favButton) {
    await toggleFavorite(Number(favButton.dataset.fav));
    return;
  }

  const filterButton = event.target.closest("[data-gal-filter]");
  if (filterButton) {
    galleryState.filter = filterButton.dataset.galFilter;
    galleryState.selected.clear();
    renderGallery();
    return;
  }

  const selectButton = event.target.closest("[data-gal-select]");
  if (selectButton) {
    galleryState.selecting = !galleryState.selecting;
    galleryState.selected.clear();
    renderGallery();
    return;
  }

  const selAction = event.target.closest("[data-sel-action]");
  if (selAction) {
    await applySelectionAction(selAction.dataset.selAction);
    return;
  }

  const galleryButton = event.target.closest("[data-gallery]");
  if (galleryButton) {
    const index = Number(galleryButton.dataset.gallery);
    if (galleryState.selecting) {
      if (galleryState.selected.has(index)) galleryState.selected.delete(index);
      else galleryState.selected.add(index);
      renderGallery();
      return;
    }
    openViewer(state.galleryItems, index);
    return;
  }

  const resultButton = event.target.closest("[data-result]");
  if (resultButton) {
    openViewer(state.resultItems, Number(resultButton.dataset.result));
    return;
  }

  const openButton = event.target.closest("[data-open]");
  if (openButton) {
    await openTemplate(openButton.dataset.open);
    return;
  }

  const deleteButton = event.target.closest("[data-del]");
  if (deleteButton) {
    const confirmed = window.confirm("删除这个模板？");
    if (!confirmed) return;
    try {
      await request(`/workbench/api/templates/${deleteButton.dataset.del}`, { method: "DELETE" });
      await showList();
    } catch (error) {
      window.alert(`删除失败：${error.message}`);
    }
  }
});

backBtn.addEventListener("click", () => showList());

view.addEventListener("change", (event) => {
  if (event.target.id !== "gal-template") return;
  galleryState.template = event.target.value;
  galleryState.selected.clear();
  renderGallery();
});
generateBtn.addEventListener("click", onGenerate);
saveBtn.addEventListener("click", onSaveValues);

batchGroup.addEventListener("click", (event) => {
  const button = event.target.closest("button[data-batch]");
  if (!button || button.disabled) return;
  state.batch = Number(button.dataset.batch) || 1;
  renderBatchButtons();
});

async function boot() {
  await loadLimit();
  if (passwordChangeRequired) return;
  startLimitPoll();
  ensureFavorites();
  startPerfPoll();
  // 到期或张数用完：只给图库（能看能存自己的图），不让人卡在生成页
  if (isLimited()) {
    toast("试用已结束，现在只能查看和保存已生成的图片", true);
    await showGallery();
    return;
  }
  await showList();
  resumeActiveRun();
}

boot();
