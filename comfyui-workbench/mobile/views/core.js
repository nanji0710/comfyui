// 手机网页共享核心：DOM 引用、状态、请求、通用工具、主题与额度提示。
import {
  view, titleEl, backBtn, actionbar, batchGroup, generateBtn, saveBtn,
  tabbar, adminTab, adminFrame, viewer, viewerScroll, viewerImg, viewerCaption,
  viewerSave, viewerFav, compareBox, cmpA, cmpB, cmpSlider, viewerReuse,
  perfChip, perfPanel,
} from "./dom.js";

export * from "./dom.js";

export const THEME_KEY = "wb-mobile-theme";
export const THEME_CYCLE = ["dark", "light", "system"];
export function themePreference() {
  try {
    const saved = localStorage.getItem(THEME_KEY);
    return THEME_CYCLE.includes(saved) ? saved : "dark";
  } catch {
    return "dark";
  }
}
export function themeLabel(pref) {
  return pref === "light" ? "浅色" : pref === "system" ? "跟随系统" : "深色";
}
export function applyThemePreference(pref) {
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

export const state = {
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
export const runtime = {
  passwordChangeRequired: false,
  passwordGateBusy: false,
  viewGeneration: 0,
  pollSerial: 0,
  perfTimer: null,
  adminFrameLoaded: false,
  limitTimer: null,
  limitBanner: null,
  favoritesPromise: null,
  queueTimer: null,
};

export const PARAM_ORDER = { text: 0, image: 1 };

export function textRank(param) {
  const label = String(param.label || "");
  if (label.includes("正向") || /positive/i.test(label)) return 0;
  if (label.includes("反向") || /negative/i.test(label)) return 1;
  return 2;
}

export function orderParams(params) {
  return [...params].sort((a, b) => {
    const rankA = PARAM_ORDER[a.type] ?? 9;
    const rankB = PARAM_ORDER[b.type] ?? 9;
    if (rankA !== rankB) return rankA - rankB;
    if (a.type === "text" && b.type === "text") return textRank(a) - textRank(b);
    return 0;
  });
}

export function textParamValue(wantNegative) {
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

export function autoGrow(el) {
  el.style.height = "auto";
  el.style.height = `${Math.min(el.scrollHeight, 320)}px`;
}

export function skeletonListMarkup(count = 4) {
  return `<div class="skeleton-list">${Array.from({ length: count }, () => '<div class="skeleton-card"></div>').join("")}</div>`;
}

export function skeletonGridMarkup(count = 9) {
  return `<div class="skeleton-grid">${Array.from({ length: count }, () => '<div class="skeleton-tile"></div>').join("")}</div>`;
}

export function escapeHtml(value) {
  return String(value ?? "").replace(/[&<>"']/g, (ch) => ({
    "&": "&amp;",
    "<": "&lt;",
    ">": "&gt;",
    '"': "&quot;",
    "'": "&#39;",
  }[ch]));
}

export function dayKey(timestamp) {
  const date = new Date(timestamp * 1000);
  const pad = (value) => String(value).padStart(2, "0");
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
}

export function timeLabel(timestamp) {
  const date = new Date(timestamp * 1000);
  const pad = (value) => String(value).padStart(2, "0");
  return `${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

export function imageKey(image) {
  const kind = String(image.type || "output").trim().toLowerCase() || "output";
  const subfolder = String(image.subfolder || "").replace(/\\/g, "/").replace(/^\/+|\/+$/g, "");
  return `${kind}/${subfolder}/${image.filename || ""}`;
}

export function apiError(response, data) {
  const error = new Error((data && data.error) || `HTTP ${response.status}`);
  error.status = response ? response.status : 0;
  error.code = (data && data.code) || "";
  error.data = data || {};
  return error;
}

export const CACHE_SCOPE_KEY = "wb_cache_scope";

export function dataCacheScope() {
  try {
    const value = localStorage.getItem(CACHE_SCOPE_KEY) || "";
    return /^[A-Za-z0-9_-]{1,64}$/.test(value) ? value : "";
  } catch {
    return "";
  }
}

export async function clearDataCaches() {
  try {
    localStorage.removeItem(CACHE_SCOPE_KEY);
  } catch {
    /* 隐私模式下 localStorage 不可用 */
  }
  if (!window.caches) return;
  try {
    const keys = await caches.keys();
    await Promise.all(keys.filter((key) => key.startsWith("workbench-data-")).map((key) => caches.delete(key)));
  } catch {
    /* 清缓存失败不阻塞退出 */
  }
}

/** /api/me 确认当前账号后更新缓存作用域；账号变化时先清掉旧账号的离线数据。 */
export async function syncDataCacheScope(me) {
  const account = me && me.account;
  const id = account && account.id ? String(account.id).trim() : "";
  const next = /^[A-Za-z0-9_-]{1,64}$/.test(id) ? id : "";
  let previous = "";
  try {
    previous = localStorage.getItem(CACHE_SCOPE_KEY) || "";
  } catch {
    previous = "";
  }
  if (previous === next) return;
  await clearDataCaches();
  if (next) {
    try {
      localStorage.setItem(CACHE_SCOPE_KEY, next);
    } catch {
      /* 隐私模式下只能按登录态短暂使用内存 */
    }
  }
}

export async function redirectToLoginOnce() {
  if (!navigator.onLine || window.__wbKicked) return;
  window.__wbKicked = true;
  // 会话失效时先清掉离线 API 缓存并等待完成，避免下一个登录账号看到上一个账号的缓存数据。
  await clearDataCaches();
  location.href = "/workbench/";
}

export function notePasswordGate(response, data) {
  if (
    (data && data.password_change_required === true) ||
    (data && data.code === "password_change_required") ||
    (response && response.status === 403 && data && data.error === "请先设置新密码")
  ) {
    runtime.passwordChangeRequired = true;
    showPasswordGate();
    return true;
  }
  return false;
}

export async function request(path, options) {
  const baseOptions = options || {};
  const method = String(baseOptions.method || "GET").toUpperCase();
  const headers = new Headers(baseOptions.headers || {});
  if (method === "GET" && !headers.has("X-Workbench-Cache-Scope")) {
    const scope = dataCacheScope();
    if (scope) headers.set("X-Workbench-Cache-Scope", scope);
  }
  const response = await fetch(path, { ...baseOptions, headers });
  let data = {};
  try {
    data = await response.json();
  } catch {
    data = {};
  }
  if (path === "/workbench/api/me" && response.ok && data && data.account) {
    await syncDataCacheScope(data);
  }
  if (response.status === 401) await redirectToLoginOnce();
  notePasswordGate(response, data);
  if (!response.ok || data.ok === false) {
    throw apiError(response, data);
  }
  return data;
}
export function stopPerfPoll() {
  if (runtime.perfTimer) {
    clearInterval(runtime.perfTimer);
    runtime.perfTimer = null;
  }
}
export const pollerStoppers = new Map();
export function registerPollerStopper(name, fn) {
  pollerStoppers.set(name, fn);
}
export function stopPoller(name) {
  const fn = pollerStoppers.get(name);
  if (fn) fn();
}

export function stopAllAppPolling() {
  clearPoll();
  for (const fn of pollerStoppers.values()) fn();
  stopPerfPoll();
}

export function ensurePasswordGate() {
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

export function bindPasswordGate(gate) {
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

export function showPasswordGate() {
  runtime.passwordChangeRequired = true;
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

export async function submitPasswordGate() {
  if (runtime.passwordGateBusy) return;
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

  runtime.passwordGateBusy = true;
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
    runtime.passwordChangeRequired = false;
    gate.hidden = true;
    document.body.classList.remove("pw-locked");
    if (newInput) newInput.value = "";
    if (confirmInput) confirmInput.value = "";
    toast("新密码已设置");
    await resetHandler();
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
          runtime.passwordChangeRequired = false;
          gate.hidden = true;
          document.body.classList.remove("pw-locked");
          if (newInput) newInput.value = "";
          if (confirmInput) confirmInput.value = "";
          toast("密码已在其它页面设置");
          await resetHandler();
          return;
        }
      } else if (response.status === 401) {
        showError("会话已失效，请重新登录");
        await redirectToLoginOnce();
        return;
      }
    } catch {
      /* 网络异常按下面的普通错误提示 */
    }
    showError(`设置失败：${error.message}`);
  } finally {
    runtime.passwordGateBusy = false;
    if (button) {
      button.disabled = false;
      button.textContent = originalText || "设置新密码";
    }
  }
}
export let resetHandler = async () => {};
export function setResetHandler(fn) {
  resetHandler = typeof fn === "function" ? fn : async () => {};
}

export function clearPoll() {
  runtime.pollSerial += 1;
  if (state.pollTimer) {
    clearTimeout(state.pollTimer);
    state.pollTimer = null;
  }
}

export function toast(message, isError = false) {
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

export async function onSaveValues() {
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

export function setBusy(busy, label) {
  generateBtn.disabled = busy;
  generateBtn.textContent = busy ? label || "处理中…" : "生成";
}

/** 把 ComfyUI 的原始报错翻译成人话，末尾保留原文方便排查 */
export function friendlyError(text) {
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
export function fmtSize(bytes) {
  if (!bytes) return "-";
  const gb = bytes / 1024 / 1024 / 1024;
  return gb >= 1 ? `${gb.toFixed(1)} GB` : `${Math.round(bytes / 1024 / 1024)} MB`;
}

export async function loadPerf() {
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

export function startPerfPoll() {
  if (runtime.perfTimer || runtime.passwordChangeRequired) return;
  loadPerf();
  runtime.perfTimer = setInterval(() => {
    if (!document.hidden && !runtime.passwordChangeRequired) loadPerf();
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

export function imageUrl(image, width) {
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
export async function compressImage(file, maxSide = 1280, quality = 0.92) {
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

export async function uploadReferenceFile(param, fieldId, file) {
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
  if (response.status === 401) await redirectToLoginOnce();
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

export function closeReferenceGallery() {
  const modal = document.getElementById("ref-gallery-modal");
  if (modal) modal.remove();
}

export async function openReferenceGallery(param, fieldId) {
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
        if (response.status === 401) await redirectToLoginOnce();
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

export function downloadUrl(image, name) {
  const params = new URLSearchParams({
    filename: image.filename,
    subfolder: image.subfolder || "",
    type: image.type || "output",
  });
  if (name) params.set("as", name);
  return `/workbench/api/download?${params.toString()}`;
}

export function fileSizeLabel(bytes) {
  if (!Number.isFinite(bytes) || bytes <= 0) return "";
  if (bytes >= 1024 * 1024) return `${(bytes / 1024 / 1024).toFixed(1)} MB`;
  return `${Math.max(1, Math.round(bytes / 1024))} KB`;
}

/** 下载名：模板_日期时间_宽x高_序号.png */
export function downloadName(item) {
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
export function isLimited() {
  const limit = state.limit;
  return Boolean(limit && (limit.expired || limit.remaining === 0));
}

