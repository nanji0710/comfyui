"use strict";

/* ==========================================================================
 * 工作台 PC 管理页
 *  - 自绘 toast / 确认框 / 输入框（不再用浏览器原生弹层）
 *  - 轮询统一纳入 POLLERS：页面隐藏时暂停，回来刷新高优数据；每张卡片显示更新时间
 *  - 按钮请求期间禁用 + 「处理中…」，防连点
 *  - 最近运行：30 条 + 归属列 + 模板/状态/关键字筛选
 *  - 新增磁盘清理、日志卡片；模板 / 提示词支持前端搜索
 * ========================================================================== */

const el = (id) => document.getElementById(id);

const state = {
  info: null,
  templates: [],
  remoteUrl: "",
  runs: [],
  disk: null,
};

let templatesSignature = "";
let runFilterSignature = "";
let passwordChangeRequired = false;
let passwordChangeBusy = false;
const inFlight = new Set();

const JSON_HEADERS = { "Content-Type": "application/json" };

const REMOTE_LABEL = {
  off: "关闭",
  starting: "建立中…",
  running: "已开启",
  stopped: "已关闭",
  error: "失败",
};

const RUN_STATUS = {
  done: "完成",
  running: "生成中",
  queued: "排队",
  partial: "部分完成",
  cancelled: "已取消",
  timeout: "超时",
  error: "失败",
};

const NOTE_OFF = "开启后把公网地址 + 账号密码发给对方（账号在下面的「账号」卡片里建），对方打开后登录就能用；管理权限只看账号角色，公网和局域网/Tailscale 一致。";

/* ==========================================================================
 * 基础工具
 * ========================================================================== */

function escapeHtml(value) {
  return String(value ?? "").replace(/[&<>"']/g, (ch) => ({
    "&": "&amp;",
    "<": "&lt;",
    ">": "&gt;",
    '"': "&quot;",
    "'": "&#39;",
  }[ch]));
}

function makeApiError(response, data) {
  const error = new Error((data && data.error) || `HTTP ${response.status}`);
  error.status = response ? response.status : 0;
  error.code = (data && data.code) || "";
  return error;
}

function redirectToLoginOnce() {
  if (!navigator.onLine || window.__wbKicked) return;
  window.__wbKicked = true;
  if (window.caches) {
    caches.keys().then((keys) => keys.filter((key) => key.startsWith("workbench-data-")).forEach((key) => caches.delete(key))).catch(() => {});
  }
  location.href = "/workbench/";
}

async function api(path, options) {
  const response = await fetch(path, options);
  const data = await response.json().catch(() => ({}));
  if (response.status === 401) redirectToLoginOnce();
  if (
    (data && data.code === "password_change_required") ||
    (data && data.password_change_required === true) ||
    (response.status === 403 && data && data.error === "请先设置新密码")
  ) {
    showPasswordModal();
  }
  if (!response.ok || data.ok === false) {
    throw makeApiError(response, data);
  }
  return data;
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function pad2(value) {
  return String(value).padStart(2, "0");
}

function fmtClock(date) {
  const now = date || new Date();
  return `${pad2(now.getHours())}:${pad2(now.getMinutes())}:${pad2(now.getSeconds())}`;
}

function fmtTime(timestamp) {
  if (!timestamp) return "-";
  const date = new Date(Number(timestamp) * 1000);
  if (Number.isNaN(date.getTime())) return "-";
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())} ${pad2(date.getHours())}:${pad2(date.getMinutes())}`;
}

function toLocalInput(timestamp) {
  if (!timestamp) return "";
  const date = new Date(Number(timestamp) * 1000);
  if (Number.isNaN(date.getTime())) return "";
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())}T${pad2(date.getHours())}:${pad2(date.getMinutes())}`;
}

function fmtBytes(bytes) {
  const value = Number(bytes);
  if (!Number.isFinite(value) || value < 0) return "-";
  if (value >= 1024 ** 3) return `${(value / 1024 ** 3).toFixed(1)} GB`;
  if (value >= 1024 ** 2) return `${(value / 1024 ** 2).toFixed(1)} MB`;
  if (value >= 1024) return `${(value / 1024).toFixed(1)} KB`;
  return `${Math.round(value)} B`;
}

async function copyText(text) {
  try {
    await navigator.clipboard.writeText(text);
    return true;
  } catch {
    try {
      const area = document.createElement("textarea");
      area.value = text;
      area.setAttribute("readonly", "readonly");
      area.style.position = "fixed";
      area.style.opacity = "0";
      document.body.appendChild(area);
      area.select();
      const ok = document.execCommand("copy");
      area.remove();
      return ok;
    } catch {
      return false;
    }
  }
}

/* ==========================================================================
 * toast
 * ========================================================================== */

function wbNotify(text, type = "info", timeout) {
  const box = el("wb-toasts");
  if (!box) return () => {};
  const node = document.createElement("div");
  node.className = `toast ${type === "ok" || type === "bad" || type === "warn" ? type : "info"}`;

  const label = document.createElement("span");
  label.className = "toast-text";
  label.textContent = String(text ?? "");

  const close = document.createElement("button");
  close.type = "button";
  close.className = "toast-close";
  close.setAttribute("aria-label", "关闭提示");
  close.textContent = "×";

  let timer = 0;
  const remove = () => {
    if (timer) window.clearTimeout(timer);
    timer = 0;
    node.remove();
  };
  close.addEventListener("click", remove);
  node.addEventListener("mouseenter", () => {
    if (timer) window.clearTimeout(timer);
    timer = 0;
  });
  node.addEventListener("mouseleave", () => {
    timer = window.setTimeout(remove, 1600);
  });

  node.append(label, close);
  box.append(node);
  while (box.children.length > 4) box.firstElementChild.remove();

  const ms = timeout != null ? timeout : type === "bad" ? 8000 : type === "warn" ? 6000 : 4500;
  timer = window.setTimeout(remove, ms);
  return remove;
}

/* ==========================================================================
 * 自绘确认框 / 输入框
 * ========================================================================== */

const dialogState = { resolve: null, validate: null, lastFocus: null };

function dialogOpen(options) {
  return new Promise((resolve) => {
    if (dialogState.resolve) {
      const previous = dialogState.resolve;
      dialogState.resolve = null;
      previous(false);
    }
    dialogState.lastFocus = document.activeElement;
    dialogState.resolve = resolve;
    dialogState.validate = typeof options.validate === "function" ? options.validate : null;

    const body = el("wb-modal-body");
    const inputRow = el("wb-modal-input-row");
    const input = el("wb-modal-input");
    const okButton = el("wb-modal-ok");
    const cancelButton = el("wb-modal-cancel");
    const errorBox = el("wb-modal-error");

    el("wb-modal-title").textContent = options.title || "请确认";
    body.textContent = options.body || "";
    body.hidden = !options.body;
    inputRow.hidden = !options.input;
    input.type = options.password ? "password" : "text";
    input.value = options.value == null ? "" : String(options.value);
    input.placeholder = options.placeholder || "";
    input.maxLength = options.maxLength || 80;
    errorBox.hidden = true;
    errorBox.textContent = "";
    okButton.textContent = options.confirmText || "确定";
    okButton.className = options.danger ? "danger" : "primary";
    cancelButton.textContent = options.cancelText || "取消";
    el("wb-modal").hidden = false;

    if (options.input) {
      input.focus();
      input.select();
    } else {
      okButton.focus();
    }
  });
}

function dialogFinish(value) {
  const resolve = dialogState.resolve;
  const focus = dialogState.lastFocus;
  dialogState.resolve = null;
  dialogState.validate = null;
  dialogState.lastFocus = null;
  el("wb-modal").hidden = true;
  const input = el("wb-modal-input");
  input.value = "";
  input.type = "text";
  if (focus && typeof focus.focus === "function") {
    try {
      focus.focus();
    } catch {
      /* 元素可能已经被重新渲染掉了 */
    }
  }
  if (resolve) resolve(value);
}

function dialogSubmit() {
  const inputRow = el("wb-modal-input-row");
  const input = el("wb-modal-input");
  const withInput = !inputRow.hidden;
  if (withInput && typeof dialogState.validate === "function") {
    const message = dialogState.validate(input.value);
    if (message) {
      const errorBox = el("wb-modal-error");
      errorBox.textContent = message;
      errorBox.hidden = false;
      input.focus();
      return;
    }
  }
  dialogFinish(withInput ? input.value.trim() : true);
}

function wbConfirm(options) {
  const config = options || {};
  return dialogOpen({
    title: config.title,
    body: config.body,
    danger: config.danger,
    confirmText: config.confirmText,
    cancelText: config.cancelText,
  }).then((value) => value === true);
}

function wbInput(options) {
  const config = options || {};
  return dialogOpen({
    title: config.title,
    body: config.body,
    input: true,
    value: config.value,
    password: Boolean(config.password),
    placeholder: config.placeholder,
    maxLength: config.maxLength,
    confirmText: config.confirmText,
    cancelText: config.cancelText,
    validate: config.validate,
  }).then((value) => (typeof value === "string" ? value : null));
}

/* ==========================================================================
 * 卡片更新时间 / 读取失败标记
 * ========================================================================== */

function markUpdated(key) {
  const upd = document.querySelector(`[data-upd="${key}"]`);
  if (upd) upd.textContent = `更新于 ${fmtClock()}`;
  const err = document.querySelector(`[data-err="${key}"]`);
  if (err) {
    err.hidden = true;
    err.removeAttribute("title");
  }
}

function markFailed(key, error) {
  const err = document.querySelector(`[data-err="${key}"]`);
  if (err) {
    err.hidden = false;
    err.title = (error && error.message) || String(error || "读取失败");
  }
}

/* ==========================================================================
 * 按钮 loading / 防连点
 * ========================================================================== */

async function action(button, key, label, task, failPrefix) {
  if (key && inFlight.has(key)) return false;
  if (key) inFlight.add(key);

  const wasDisabled = button ? button.disabled : false;
  const originalText = button ? button.textContent : "";
  if (button) {
    button.disabled = true;
    button.dataset.busy = "1";
    button.setAttribute("aria-busy", "true");
    button.textContent = label || "处理中…";
  }

  try {
    return await task();
  } catch (error) {
    wbNotify(`${failPrefix || "操作失败"}：${error.message}`, "bad");
    return false;
  } finally {
    if (key) inFlight.delete(key);
    if (button) {
      delete button.dataset.busy;
      button.removeAttribute("aria-busy");
      button.textContent = originalText;
      button.disabled = wasDisabled;
    }
  }
}

/* ==========================================================================
 * 访问地址
 * ========================================================================== */

async function loadInfo() {
  try {
    const data = await api("/workbench/api/info");
    state.info = data;
    const lan = data.lan_ip ? `https://${data.lan_ip}:${data.lan_port}/workbench` : `${location.origin}/workbench`;
    el("lan-url").textContent = lan;

    if (data.tailscale_ip) {
      el("ts-url").textContent = `https://${data.tailscale_ip}:${data.lan_port}/workbench`;
      el("ts-note").hidden = false;
    } else {
      el("ts-url").textContent = "未安装 / 未登录 Tailscale";
      el("ts-note").hidden = true;
    }
    el("token-note").textContent =
      "所有远程访问都必须用账号密码登录；首次部署的随机管理员初始密码保存在 ComfyUI/user/workbench/admin-initial-password.txt";
    markUpdated("info");
    return true;
  } catch (error) {
    markFailed("info", error);
    if (!state.info) el("lan-url").textContent = "读取失败，点右上角「刷新」重试";
    return false;
  }
}

/* ==========================================================================
 * 公网试用
 * ========================================================================== */

async function loadRemote() {
  try {
    const data = await api("/workbench/api/remote");
    const remote = data.remote || {};
    const status = remote.status || "off";
    const running = status === "running" && Boolean(remote.url);
    state.remoteUrl = running ? remote.url : "";

    const providerEl = el("remote-provider");
    if (providerEl && data.provider && [...providerEl.options].some((opt) => opt.value === data.provider)) {
      providerEl.value = data.provider;
    }

    const fixed = el("remote-fixed");
    if (providerEl && providerEl.value === "tailscale" && data.tailnet_host) {
      fixed.hidden = false;
      fixed.textContent = `固定地址：https://${data.tailnet_host}/workbench（Funnel 开着就一直有效，重启也不变）`;
    } else {
      fixed.hidden = true;
    }

    const enableBox = el("remote-enable");
    if (remote.enable_url) {
      el("remote-enable-link").href = remote.enable_url;
      enableBox.hidden = false;
    } else {
      enableBox.hidden = true;
    }

    const badge = el("remote-badge");
    badge.textContent = REMOTE_LABEL[status] || status;
    badge.className = `badge${running ? " ok" : status === "error" ? " bad" : ""}`;
    el("remote-url").textContent = running
      ? remote.url
      : status === "starting"
        ? "正在向隧道服务申请地址…"
        : "-";
    el("remote-copy").disabled = !running;
    el("remote-open").disabled = !running;
    el("remote-start").disabled = running || status === "starting";
    el("remote-stop").disabled = !running && status !== "starting";
    // starting 期间线路下拉锁住，避免用户以为改了能生效
    providerEl.disabled = status === "starting";

    if (status === "error") {
      el("remote-note").textContent = `失败：${remote.error || "未知原因"}（可以再点一次「开启」重试）`;
    } else if (running) {
      el("remote-note").textContent = `线路：${remote.provider || "-"} · 把公网地址 + 账号密码发给对方，对方登录后按账号权限使用（看不到管理页）`;
    } else if (status === "starting") {
      el("remote-note").textContent = "正在建立隧道，免费线路一般 5~15 秒…";
    } else {
      el("remote-note").textContent = NOTE_OFF;
    }
    markUpdated("remote");
    return true;
  } catch (error) {
    markFailed("remote", error);
    return false;
  }
}

/* ==========================================================================
 * 运行状态
 * ========================================================================== */

function setBar(key, percent) {
  const value = Number.isFinite(Number(percent)) ? Math.max(0, Math.min(100, Number(percent))) : 0;
  const bar = el(`bar-${key}`);
  const wrap = el(`bar-${key}-wrap`);
  if (bar) {
    bar.style.width = `${value.toFixed(1)}%`;
    bar.className = value >= 85 ? "bad" : value >= 65 ? "warn" : "";
  }
  if (wrap) wrap.setAttribute("aria-valuenow", String(Math.round(value)));
}

async function loadStatus() {
  try {
    const data = await api("/workbench/api/status");
    const queue = data.queue || {};
    const system = data.system || {};
    const disk = data.disk || {};
    const load = data.load || {};
    const running = queue.running || 0;
    const pending = queue.pending || 0;

    const badge = el("status-badge");
    badge.textContent = running ? `生成中 ${running}` : pending ? `排队 ${pending}` : "空闲";
    badge.className = `badge${running ? " ok" : ""}`;

    el("status-queue").textContent = `运行 ${running} · 排队 ${pending}`;
    const queueBadge = el("queue-badge");
    queueBadge.textContent = running ? "运行中" : pending ? "排队中" : "空闲";
    queueBadge.className = `badge${running ? " ok" : pending ? " warn" : ""}`;

    const gpu = load.gpu || {};
    el("status-gpu").textContent =
      gpu.util != null
        ? `${gpu.util}%${gpu.temp != null ? ` · ${gpu.temp}°C` : ""}${gpu.name ? ` · ${gpu.name}` : ""}`
        : "读取不到（需要 nvidia-smi）";
    setBar("gpu", gpu.util != null ? gpu.util : 0);
    el("status-cpu").textContent = load.cpu != null ? `${Math.round(load.cpu)}%` : "-";

    if (system.vram_total) {
      const used = Math.max(0, system.vram_total - (system.vram_free || 0));
      const percent = (used / system.vram_total) * 100;
      el("status-vram").textContent = `${fmtBytes(used)} / ${fmtBytes(system.vram_total)}（${Math.round(percent)}%）`;
      setBar("vram", percent);
    } else {
      el("status-vram").textContent = "-";
      setBar("vram", 0);
    }

    if (system.ram_total) {
      const used = Math.max(0, system.ram_total - (system.ram_free || 0));
      const percent = (used / system.ram_total) * 100;
      el("status-ram").textContent = `${fmtBytes(used)} / ${fmtBytes(system.ram_total)}（${Math.round(percent)}%）`;
      setBar("ram", percent);
    } else {
      el("status-ram").textContent = "-";
      setBar("ram", 0);
    }

    el("status-disk").textContent = disk.total ? `剩余 ${fmtBytes(disk.free)} / ${fmtBytes(disk.total)}` : "-";

    const ts = data.tailscale || {};
    const tsEl = el("status-ts");
    if (!ts.installed) {
      tsEl.textContent = "未安装";
    } else if (ts.online) {
      tsEl.textContent = `在线 · ${ts.ip || "-"}${ts.name ? ` (${ts.name})` : ""}`;
    } else {
      tsEl.textContent = `离线${ts.state ? ` · ${ts.state}` : ""}${ts.error ? ` · ${ts.error}` : ""}`;
    }

    el("status-version").textContent =
      [system.comfyui_version ? `ComfyUI ${system.comfyui_version}` : "", system.device].filter(Boolean).join(" · ") || "-";
    markUpdated("status");
    return true;
  } catch (error) {
    markFailed("status", error);
    return false;
  }
}

/* ==========================================================================
 * 最近运行
 * ========================================================================== */

function runSearchText(run) {
  return [
    run.template_name,
    run.template_id,
    run.owner_name,
    run.addr,
    run.error,
    run.status,
    RUN_STATUS[run.status] || "",
  ]
    .filter(Boolean)
    .join(" ")
    .toLowerCase();
}

function syncRunFilterOptions(runs) {
  const templates = new Map();
  const statuses = new Set();
  for (const run of runs) {
    if (run.template_id) templates.set(run.template_id, run.template_name || run.template_id);
    if (run.status) statuses.add(run.status);
  }
  const signature = JSON.stringify([[...templates.entries()].sort(), [...statuses].sort()]);
  if (signature === runFilterSignature) return;
  runFilterSignature = signature;

  const tplSelect = el("run-tpl-filter");
  const statusSelect = el("run-status-filter");
  const keepTpl = tplSelect.value;
  const keepStatus = statusSelect.value;

  tplSelect.innerHTML =
    '<option value="">全部模板</option>' +
    [...templates.entries()]
      .sort((a, b) => String(a[1]).localeCompare(String(b[1]), "zh-Hans-CN"))
      .map(([id, name]) => `<option value="${escapeHtml(id)}">${escapeHtml(name)}</option>`)
      .join("");
  statusSelect.innerHTML =
    '<option value="">全部状态</option>' +
    [...statuses]
      .map((status) => `<option value="${escapeHtml(status)}">${escapeHtml(RUN_STATUS[status] || status)}</option>`)
      .join("");

  if ([...tplSelect.options].some((option) => option.value === keepTpl)) tplSelect.value = keepTpl;
  if ([...statusSelect.options].some((option) => option.value === keepStatus)) statusSelect.value = keepStatus;
}

function runRow(run) {
  const ok = run.status === "done";
  const bad = run.status === "error" || run.status === "timeout";
  const label = RUN_STATUS[run.status] || run.status;
  const duration = run.duration != null ? `${run.duration}s` : "-";
  const error = run.error || "";
  const ownerName = run.owner_name || (run.owner ? "未知设备" : "本机");
  const ownerBits = [
    run.addr ? `<span class="dev-addr">${escapeHtml(run.addr)}</span>` : "",
  ].join("");
  const errorCell = error
    ? `<span class="run-err" title="${escapeHtml(error)}" aria-label="${escapeHtml(error)}">${escapeHtml(error)}</span>`
    : '<span class="muted">-</span>';
  const active = ["queued", "running"].includes(run.status);
  const actionCell = active
    ? `<button class="danger" data-run-cancel="${escapeHtml(run.id)}">取消</button>`
    : '<span class="muted">-</span>';
  return `<tr>
    <td data-label="时间">${escapeHtml(fmtTime(run.created_at))}</td>
    <td data-label="模板">${escapeHtml(run.template_name || "-")}</td>
    <td data-label="归属"><span class="owner-name">${escapeHtml(ownerName)}</span>${ownerBits}</td>
    <td data-label="状态"><span class="badge${ok ? " ok" : bad ? " bad" : ""}">${escapeHtml(label)}</span></td>
    <td data-label="耗时">${escapeHtml(duration)}</td>
    <td data-label="备注" class="cell-err">${errorCell}</td>
    <td data-label="操作">${actionCell}</td>
  </tr>`;
}

function renderRuns() {
  const runs = state.runs;
  syncRunFilterOptions(runs);

  const templateId = el("run-tpl-filter").value;
  const status = el("run-status-filter").value;
  const query = (el("run-search").value || "").trim().toLowerCase();
  const filtered = runs.filter((run) => {
    if (templateId && run.template_id !== templateId) return false;
    if (status && run.status !== status) return false;
    if (query && !runSearchText(run).includes(query)) return false;
    return true;
  });

  const filtering = Boolean(templateId || status || query);
  el("run-count").textContent = filtering ? `${filtered.length}/${runs.length}` : String(runs.length);

  const body = el("run-body");
  const empty = el("run-empty");
  if (!filtered.length) {
    body.innerHTML = "";
    empty.hidden = false;
    empty.textContent = runs.length ? "没有匹配的运行记录" : "还没有运行记录";
    return;
  }
  empty.hidden = true;
  body.innerHTML = filtered.map(runRow).join("");
}

async function loadRuns() {
  try {
    const data = await api("/workbench/api/runs?limit=30");
    state.runs = Array.isArray(data.runs) ? data.runs : [];
    renderRuns();
    markUpdated("runs");
    return true;
  } catch (error) {
    markFailed("runs", error);
    return false;
  }
}

/* ==========================================================================
 * 模型与空间
 * ========================================================================== */

async function loadModels() {
  try {
    const data = await api("/workbench/api/models");
    const folders = data.folders || {};
    const missing = data.missing || [];
    let bytes = 0;
    let files = 0;
    for (const folder of Object.values(folders)) {
      bytes += folder.bytes || 0;
      files += folder.files || 0;
    }
    el("model-space").textContent = `${fmtBytes(bytes)} · ${files} 个文件`;

    const badge = el("model-badge");
    badge.textContent = missing.length ? `${missing.length} 个缺失` : "正常";
    badge.className = `badge${missing.length ? " bad" : " ok"}`;

    el("model-missing-box").hidden = !missing.length;
    el("model-missing").innerHTML = missing
      .map(
        (item) =>
          `<tr><td data-label="模板">${escapeHtml(item.template)}</td><td data-label="参数">${escapeHtml(item.input)}</td><td data-label="缺失文件" class="err mono">${escapeHtml(item.value)}</td></tr>`,
      )
      .join("");
    markUpdated("models");
    return true;
  } catch (error) {
    markFailed("models", error);
    return false;
  }
}

/* ==========================================================================
 * 磁盘清理
 * ========================================================================== */

function renderDisk(data) {
  const groups = Array.isArray(data.groups) ? data.groups.slice() : [];
  groups.sort((a, b) => String(a.path).localeCompare(String(b.path)));

  el("disk-root").textContent = data.output_root || "-";
  el("disk-total").textContent = data.total ? `剩余 ${fmtBytes(data.free)} / 共 ${fmtBytes(data.total)}` : "-";

  const badge = el("disk-badge");
  badge.textContent = groups.length ? `${groups.length} 个目录` : "没有图";
  badge.className = `badge${groups.length ? "" : " ok"}`;

  const body = el("disk-body");
  const empty = el("disk-empty");
  if (!groups.length) {
    body.innerHTML = "";
    empty.hidden = false;
    empty.textContent = "还没有输出目录";
    return;
  }
  empty.hidden = true;
  body.innerHTML = groups
    .map(
      (group) => `<tr>
      <td data-label="目录"><span class="disk-path">${escapeHtml(group.path)}</span></td>
      <td data-label="张数" class="disk-nowrap">${Number(group.files) || 0}</td>
      <td data-label="体积" class="disk-nowrap">${escapeHtml(fmtBytes(group.bytes))}</td>
      <td data-label="最近" class="disk-nowrap">${escapeHtml(fmtTime(group.mtime))}</td>
      <td class="actions"><button type="button" data-disk-clean="${escapeHtml(group.path)}" aria-label="清理目录 ${escapeHtml(group.path)}">清理</button></td>
    </tr>`,
    )
    .join("");
}

function syncDiskDaysButton() {
  const value = Number.parseInt(el("disk-days").value, 10);
  el("disk-clean-old").textContent = Number.isFinite(value) && value > 0 ? `清理 ${value} 天前的图` : "清理 N 天前的图";
}

async function loadDisk() {
  try {
    const data = await api("/workbench/api/disk");
    state.disk = data;
    renderDisk(data);
    markUpdated("disk");
    return true;
  } catch (error) {
    markFailed("disk", error);
    return false;
  }
}

async function cleanDiskGroup(button, path) {
  await action(
    button,
    `disk:${path}`,
    "试算中…",
    async () => {
      const preview = await api("/workbench/api/disk/cleanup", {
        method: "POST",
        headers: JSON_HEADERS,
        body: JSON.stringify({ path, dry_run: true }),
      });
      if (!preview.removed) {
        wbNotify("这个目录没有可清理的图片", "info");
        return false;
      }
      const ok = await wbConfirm({
        title: `清理 ${path}`,
        body: `将删除 ${preview.removed} 个文件，约 ${fmtBytes(preview.bytes)}。\n\n会同时删掉图库里对应记录，不可恢复。`,
        danger: true,
        confirmText: "确认清理",
      });
      if (!ok) return false;
      if (button) button.textContent = "清理中…";
      const result = await api("/workbench/api/disk/cleanup", {
        method: "POST",
        headers: JSON_HEADERS,
        body: JSON.stringify({ path }),
      });
      wbNotify(`已清理 ${result.removed} 个文件，释放 ${fmtBytes(result.bytes)}`, "ok");
      await loadDisk();
      await loadRuns();
      return true;
    },
    "清理失败",
  );
}

async function cleanOldImages(button) {
  const input = el("disk-days");
  const days = Number.parseInt(input.value, 10);
  if (!Number.isFinite(days) || days < 1 || days > 3650) {
    wbNotify("天数需要填 1~3650 之间", "warn");
    input.focus();
    return;
  }
  await action(
    button,
    "disk:older",
    "试算中…",
    async () => {
      const preview = await api("/workbench/api/disk/cleanup", {
        method: "POST",
        headers: JSON_HEADERS,
        body: JSON.stringify({ older_than_days: days, dry_run: true }),
      });
      if (!preview.removed) {
        wbNotify(`没有 ${days} 天前的图片`, "info");
        return false;
      }
      const ok = await wbConfirm({
        title: `清理 ${days} 天前的图`,
        body: `将按文件修改时间删除 ${days} 天前的 ${preview.removed} 个文件，约 ${fmtBytes(preview.bytes)}。\n\n会同时删掉图库里对应记录，不可恢复。`,
        danger: true,
        confirmText: "确认清理",
      });
      if (!ok) return false;
      if (button) button.textContent = "清理中…";
      const result = await api("/workbench/api/disk/cleanup", {
        method: "POST",
        headers: JSON_HEADERS,
        body: JSON.stringify({ older_than_days: days }),
      });
      wbNotify(`已清理 ${result.removed} 个文件，释放 ${fmtBytes(result.bytes)}`, "ok");
      await loadDisk();
      await loadRuns();
      return true;
    },
    "清理失败",
  );
  syncDiskDaysButton();
}

/* ==========================================================================
 * 已发布模板
 * ========================================================================== */

function renderTemplates() {
  const templates = state.templates;
  const query = (el("tpl-filter").value || "").trim().toLowerCase();
  const visible = query ? templates.filter((template) => String(template.name || "").toLowerCase().includes(query)) : templates;

  el("tpl-count").textContent = templates.length;
  const body = el("tpl-body");
  const empty = el("tpl-empty");
  if (!visible.length) {
    body.innerHTML = "";
    empty.hidden = false;
    empty.textContent = templates.length ? "没有匹配的模板" : "还没有发布任何模板";
    return;
  }
  empty.hidden = true;
  body.innerHTML = visible
    .map(
      (template) => `
      <tr>
        <td data-label="模板名">${escapeHtml(template.name)}</td>
        <td data-label="参数">${escapeHtml(template.param_count)}</td>
        <td data-label="更新时间">${escapeHtml(fmtTime(template.updated_at))}</td>
        <td class="actions">
          <button type="button" data-detail="${escapeHtml(template.id)}" aria-label="查看模板 ${escapeHtml(template.name)} 的详情">详情</button>
          <button type="button" data-rename="${escapeHtml(template.id)}" data-name="${escapeHtml(template.name)}" aria-label="重命名模板 ${escapeHtml(template.name)}">重命名</button>
          <button class="danger" type="button" data-del="${escapeHtml(template.id)}" data-name="${escapeHtml(template.name)}" aria-label="删除模板 ${escapeHtml(template.name)}">删除</button>
        </td>
      </tr>`,
    )
    .join("");
}

async function loadTemplates() {
  try {
    const data = await api("/workbench/api/templates");
    const templates = Array.isArray(data.templates) ? data.templates : [];
    state.templates = templates;
    const signature = JSON.stringify(templates.map((item) => [item.id, item.name, item.param_count, item.updated_at]));
    if (signature !== templatesSignature) {
      templatesSignature = signature;
      renderTemplates();
    } else {
      el("tpl-count").textContent = templates.length;
    }
    // 模板是账号「可见工作流」勾选框的数据源：账号行先渲染、模板后到时必须补一次重画，
    // 否则管理员看到的是「无」和 0 个勾选框（老版本最长要等 15 秒轮询才恢复）。
    if (accState.list.length) renderAccounts();
    markUpdated("templates");
    return true;
  } catch (error) {
    markFailed("templates", error);
    return false;
  }
}

async function toggleTemplateDetail(id) {
  const existing = document.querySelector(`tr.detail[data-for="${id}"]`);
  if (existing) {
    existing.remove();
    return;
  }
  const row = document.querySelector(`[data-detail="${id}"]`)?.closest("tr");
  if (!row) return;
  try {
    const data = await api(`/workbench/api/templates/${encodeURIComponent(id)}`);
    const tpl = data.template || data;
    const params = (tpl.manifest && tpl.manifest.params) || [];
    const items = params
      .map((param) => `<li>${escapeHtml(param.label || param.key || "")}<span class="mono">${escapeHtml(param.key || "")}</span></li>`)
      .join("");
    const detail = document.createElement("tr");
    detail.className = "detail";
    detail.dataset.for = id;
    detail.innerHTML = `<td colspan="4">
        <div class="note">来源：${escapeHtml(tpl.source || "-")}</div>
        <div class="note">暴露给手机的 ${params.length} 个参数：</div>
        <ol class="params">${items || "<li>（无）</li>"}</ol>
      </td>`;
    row.after(detail);
  } catch (error) {
    wbNotify(`读取模板详情失败：${error.message}`, "bad");
  }
}

async function renameTemplate(button, id, currentName) {
  const value = await wbInput({
    title: "重命名模板",
    body: "模板名会显示在手机端的工作流列表里。",
    value: currentName,
    placeholder: "新的模板名",
    confirmText: "保存",
    maxLength: 80,
    validate: (raw) => {
      const name = String(raw || "").trim();
      if (!name) return "模板名不能为空";
      if (name.length > 80) return "最多 80 个字符";
      if (name === currentName) return "和原来的名字一样，不用保存";
      if (state.templates.some((item) => item.id !== id && String(item.name || "").trim() === name)) {
        return "已经有同名模板了";
      }
      return "";
    },
  });
  if (value == null) return;
  const name = value.trim();
  if (!name || name === currentName) return;
  await action(
    button,
    `rename:${id}`,
    "处理中…",
    async () => {
      await api(`/workbench/api/templates/${encodeURIComponent(id)}`, {
        method: "PATCH",
        headers: JSON_HEADERS,
        body: JSON.stringify({ name }),
      });
      await loadTemplates();
      wbNotify(`模板已重命名为「${name}」`, "ok");
      return true;
    },
    "重命名失败",
  );
}

async function deleteTemplate(button, id, name) {
  const ok = await wbConfirm({
    title: "删除模板",
    body: `删除模板「${name}」？\n手机端将不再显示它，历史运行记录不受影响。`,
    danger: true,
    confirmText: "删除",
  });
  if (!ok) return;
  await action(
    button,
    `tpl-del:${id}`,
    "处理中…",
    async () => {
      await api(`/workbench/api/templates/${encodeURIComponent(id)}`, { method: "DELETE" });
      await loadTemplates();
      wbNotify(`模板「${name}」已删除`, "ok");
      return true;
    },
    "删除失败",
  );
}

/* ==========================================================================
 * 日志
 * ========================================================================== */

async function loadLog() {
  const box = el("log-box");
  if (!box || !box.open) return true;
  try {
    const data = await api("/workbench/api/log?lines=200");
    el("log-path").textContent = data.path || "-";
    const lines = Array.isArray(data.lines) ? data.lines : [];
    const view = el("log-view");
    const atBottom = view.dataset.loaded !== "1" || view.scrollHeight - view.scrollTop - view.clientHeight < 40;
    view.innerHTML = lines.length
      ? lines
          .map((line) => {
            const text = String(line == null ? "" : line);
            const bad = /(error|traceback|exception|failed|失败|错误)/i.test(text);
            return `<span class="log-line${bad ? " err-line" : ""}">${escapeHtml(text)}</span>`;
          })
          .join("\n")
      : '<span class="log-line muted">（日志为空）</span>';
    if (atBottom) view.scrollTop = view.scrollHeight;
    view.dataset.loaded = "1";
    el("log-note").textContent = `最近 ${lines.length} 行 · 读取于 ${fmtClock()}`;
    markUpdated("log");
    return true;
  } catch (error) {
    markFailed("log", error);
    el("log-note").textContent = `读取失败：${error.message}`;
    return false;
  }
}

/* ==========================================================================
 * 备份
 * ========================================================================== */

function backupImportPayload(payload) {
  const templates = Array.isArray(payload.templates) ? payload.templates.length : 0;
  const prompts = Array.isArray(payload.prompts) ? payload.prompts.length : 0;
  return { templates, prompts };
}

async function loadPreRestore() {
  const box = el("backup-pre-list");
  const empty = el("backup-pre-empty");
  if (!box) return true;
  try {
    const data = await api("/workbench/api/backup/pre-restore");
    const items = Array.isArray(data.items) ? data.items : [];
    if (empty) {
      empty.textContent = "导入前自动备份会出现在这里，可下载或一键恢复。";
      empty.hidden = items.length > 0;
    }
    box.innerHTML = items.map((item) => {
      const name = escapeHtml(item.name);
      const when = escapeHtml(fmtTime(item.created_at));
      const size = escapeHtml(fmtBytes(item.size || 0));
      return `<div class="backup-pre-row">
        <span class="backup-pre-name">${when} · ${size}</span>
        <span class="backup-pre-actions">
          <a class="mini-link" href="${encodeURI(item.download_url)}" download>下载</a>
          <button type="button" data-pre-restore="${name}">恢复</button>
        </span>
      </div>`;
    }).join("");
    return true;
  } catch (error) {
    if (empty) {
      empty.hidden = false;
      empty.textContent = `读取自动备份失败：${error && error.message ? error.message : "未知错误"}`;
    }
    return false;
  }
}

async function restorePreBackup(name, button) {
  const ok = await wbConfirm({
    title: "恢复这份自动备份？",
    body: "会把这份备份写回本地数据（同 id 模板覆盖，提示词/搭配包按 id 合并）；恢复前还会再自动备份一次当前数据。",
    danger: true,
    confirmText: "恢复",
  });
  if (!ok) return;
  await action(
    button || el("backup-pre-list"),
    `pre-restore:${name}`,
    "恢复中…",
    async () => {
      const result = await api(`/workbench/api/backup/pre-restore/${encodeURIComponent(name)}/restore`, {
        method: "POST",
        headers: JSON_HEADERS,
        body: "{}",
      });
      const skipped = result.skipped ? `，跳过 ${result.skipped} 个` : "";
      wbNotify(`已恢复 ${result.restored} 条记录${skipped}`, "ok", 8000);
      await loadPreRestore();
      await loadTemplates();
      await loadPrompts();
      return true;
    },
    "恢复自动备份失败",
  );
}

async function importBackup(file) {
  let payload;
  try {
    payload = JSON.parse(await file.text());
  } catch {
    wbNotify("这个文件不是合法的 JSON 备份", "bad");
    return;
  }
  if (!payload || typeof payload !== "object" || Array.isArray(payload)) {
    wbNotify("备份内容格式不对", "bad");
    return;
  }

  const counts = backupImportPayload(payload);
  const ok = await wbConfirm({
    title: "导入备份",
    body: `导入会把备份写入本地数据：\n• 模板：${counts.templates} 个\n• 提示词：${counts.prompts} 条\n\n同 id 模板会覆盖，已有提示词/搭配包保留。导入前会自动备份当前数据。`,
    danger: true,
    confirmText: "导入并恢复",
  });
  if (!ok) return;

  await action(
    el("backup-import-btn"),
    "backup:import",
    "导入中…",
    async () => {
      const result = await api("/workbench/api/backup", {
        method: "POST",
        headers: JSON_HEADERS,
        body: JSON.stringify(payload),
      });
      const skipped = result.skipped ? `，跳过 ${result.skipped} 个` : "";
      const where = result.pre_restore ? `到 ${result.pre_restore}` : "";
      el("backup-note").textContent = `最近导入：写入 ${result.restored} 条记录${skipped}。导入前的旧数据已自动备份${where}。`;
      wbNotify(`已写入 ${result.restored} 条记录${skipped}；导入前的旧数据已自动备份${where}`, "ok", 9000);
      markUpdated("backup");
      await loadTemplates();
      await loadPreRestore();
      return true;
    },
    "导入失败",
  );
}

/* ==========================================================================
 * 轮询治理
 * ========================================================================== */

const POLLERS = [
  { key: "status", ms: 3000, run: loadStatus, high: true },
  { key: "runs", ms: 8000, run: loadRuns, high: true },
  { key: "remote", ms: 5000, run: loadRemote, high: true },
  { key: "accounts", ms: 15000, run: loadAccounts, high: true },
  { key: "models", ms: 30000, run: loadModels, high: false },
  { key: "templates", ms: 30000, run: loadTemplates, high: false },
  { key: "prompts", ms: 20000, run: loadPrompts, high: false },
  { key: "disk", ms: 30000, run: loadDisk, high: false },
];

const pollTimers = new Map();

function startPoller(poller) {
  if (pollTimers.has(poller.key)) return;
  pollTimers.set(
    poller.key,
    window.setInterval(() => {
      if (passwordChangeRequired || document.hidden) return;
      poller.run();
    }, poller.ms),
  );
}

function stopPoller(poller) {
  const timer = pollTimers.get(poller.key);
  if (timer) {
    window.clearInterval(timer);
    pollTimers.delete(poller.key);
  }
}

function startPollers(highOnly) {
  for (const poller of POLLERS) {
    if (highOnly && !poller.high) continue;
    startPoller(poller);
  }
}

function stopAllPollers() {
  for (const poller of POLLERS) stopPoller(poller);
}

function setPollState(paused, text) {
  const label = el("poll-state");
  if (!label) return;
  label.textContent = text || (paused ? "页面在后台，已暂停自动刷新" : "自动刷新中");
  label.classList.toggle("paused", paused);
}

function handleVisibilityChange() {
  if (passwordChangeRequired) {
    stopAllPollers();
    setPollState(true, "请先设置新密码");
    return;
  }
  if (document.hidden) {
    stopAllPollers();
    setPollState(true);
    return;
  }
  setPollState(false);
  startPollers(false);
  for (const poller of POLLERS) {
    if (poller.high) poller.run();
  }
}

/* ==========================================================================
 * 刷新全部
 * ========================================================================== */

async function refreshAll(silent) {
  await action(
    el("refresh-all"),
    "refresh",
    "刷新中…",
    async () => {
      const results = await Promise.allSettled([
        loadInfo(),
        loadRemote(),
        loadStatus(),
        loadRuns(),
        loadModels(),
        loadDisk(),
        loadTemplates(),
        loadAccounts(),
        loadPrompts(),
        loadLog(),
        loadPreRestore(),
      ]);
      const failed =
        results.filter((item) => item.status === "rejected").length +
        results.filter((item) => item.status === "fulfilled" && item.value === false).length;
      if (failed) {
        if (!silent) wbNotify(`有 ${failed} 项数据读取失败，已保留上一次结果`, "warn");
      } else if (!silent) {
        wbNotify("已刷新", "ok");
      }
      return true;
    },
    "刷新失败",
  );
}

/* ==========================================================================
 * 事件绑定
 * ========================================================================== */

function bindDialog() {
  el("wb-modal-ok").addEventListener("click", dialogSubmit);
  el("wb-modal-cancel").addEventListener("click", () => dialogFinish(false));
  el("wb-modal").addEventListener("click", (event) => {
    if (event.target === el("wb-modal")) dialogFinish(false);
  });
  el("wb-modal-input").addEventListener("keydown", (event) => {
    if (event.key === "Enter") {
      event.preventDefault();
      dialogSubmit();
    }
  });
  document.addEventListener("keydown", (event) => {
    if (event.key !== "Escape") return;
    if (!el("wb-modal").hidden) {
      event.preventDefault();
      dialogFinish(false);
    }
  });
}

function bindStaticEvents() {
  el("refresh-all").addEventListener("click", () => refreshAll(false));

  el("remote-start").addEventListener("click", async () => {
    await action(
      el("remote-start"),
      "remote:start",
      "开启中…",
      async () => {
        await api("/workbench/api/remote/start", {
          method: "POST",
          headers: JSON_HEADERS,
          body: JSON.stringify({ provider: el("remote-provider").value }),
        });
        wbNotify("隧道启动请求已提交", "info");
        return true;
      },
      "开启失败",
    );
    await loadRemote();
  });

  el("remote-stop").addEventListener("click", async () => {
    await action(
      el("remote-stop"),
      "remote:stop",
      "关闭中…",
      async () => {
        await api("/workbench/api/remote/stop", { method: "POST" });
        wbNotify("公网隧道已关闭", "ok");
        return true;
      },
      "关闭失败",
    );
    await loadRemote();
  });

  el("remote-copy").addEventListener("click", async () => {
    if (!state.remoteUrl) return;
    const ok = await copyText(state.remoteUrl);
    el("remote-copy").textContent = ok ? "已复制" : "复制失败";
    window.setTimeout(() => {
      el("remote-copy").textContent = "复制";
    }, 1200);
  });

  el("remote-open").addEventListener("click", () => {
    if (state.remoteUrl) window.open(state.remoteUrl, "_blank");
  });

  el("log-box").addEventListener("toggle", () => {
    if (el("log-box").open) loadLog();
  });
  el("log-refresh").addEventListener("click", async () => {
    await action(
      el("log-refresh"),
      "log:refresh",
      "读取中…",
      async () => {
        await loadLog();
        return true;
      },
      "读取日志失败",
    );
  });

  el("disk-clean-old").addEventListener("click", () => cleanOldImages(el("disk-clean-old")));
  el("disk-days").addEventListener("input", syncDiskDaysButton);

  el("backup-export").addEventListener("click", async () => {
    await action(
      el("backup-export"),
      "backup:export",
      "准备中…",
      async () => {
        wbNotify("已开始下载备份文件", "info");
        markUpdated("backup");
        window.location.href = "/workbench/api/backup";
        await sleep(600);
        return true;
      },
      "导出失败",
    );
  });
  el("backup-import-btn").addEventListener("click", () => el("backup-import").click());
  el("backup-import").addEventListener("change", async (event) => {
    const file = event.target.files && event.target.files[0];
    if (!file) return;
    try {
      await importBackup(file);
    } finally {
      event.target.value = "";
    }
  });
}

function bindFilters() {
  el("run-tpl-filter").addEventListener("change", renderRuns);
  el("run-status-filter").addEventListener("change", renderRuns);
  el("run-search").addEventListener("input", renderRuns);
  el("tpl-filter").addEventListener("input", renderTemplates);
}

function bindDelegatedClicks() {
  document.addEventListener("click", async (event) => {
    const target = event.target;
    if (!(target instanceof Element)) return;
    const button = target.closest("button");
    if (!button) return;
    const data = button.dataset;

    if (data.runCancel) {
      const runId = data.runCancel;
      button.disabled = true;
      try {
        await api(`/workbench/api/runs/${encodeURIComponent(runId)}/cancel`, {
          method: "POST",
          headers: JSON_HEADERS,
          body: "{}",
        });
        wbNotify("已请求取消任务", "ok");
        await loadRuns();
      } catch (error) {
        wbNotify(`取消失败：${error.message || "未知错误"}`, "err");
        button.disabled = false;
      }
      return;
    }

    if (data.preRestore) {
      await restorePreBackup(data.preRestore, button);
      return;
    }

    if (data.copy) {
      const node = el(data.copy);
      const text = node ? (node.textContent || "").trim() : "";
      if (!text || text === "读取中…" || text === "-") return;
      const ok = await copyText(text);
      button.textContent = ok ? "已复制" : "复制失败";
      window.setTimeout(() => {
        button.textContent = "复制";
      }, 1200);
      return;
    }

    if (data.open) {
      const node = el(data.open);
      const text = node ? (node.textContent || "").trim() : "";
      if (!/^https:\/\//i.test(text)) return;
      window.open(text, "_blank");
      return;
    }

    if (data.detail) {
      await toggleTemplateDetail(data.detail);
      return;
    }

    if (data.rename) {
      await renameTemplate(button, data.rename, data.name || "");
      return;
    }
    if (data.del) {
      await deleteTemplate(button, data.del, data.name || "");
      return;
    }

    if (data.diskClean) {
      await cleanDiskGroup(button, data.diskClean);
    }
  });
}

/* ==========================================================================
 * 启动
 * ========================================================================== */

function bindPanelNav() {
  const panels = [...document.querySelectorAll(".panel[data-panel]")];
  const links = [...document.querySelectorAll("[data-panel-link]")];
  if (!panels.length || !links.length) return;

  const apply = (name, updateHash) => {
    const panel = panels.find((node) => node.dataset.panel === name) || panels[0];
    const key = panel.dataset.panel;
    for (const node of panels) node.hidden = node !== panel;
    for (const link of links) {
      const active = link.dataset.panelLink === key;
      link.classList.toggle("is-active", active && link.classList.contains("nav-item"));
    }
    const activeLink = links.find((link) => link.dataset.panelLink === key && link.dataset.title);
    if (activeLink) {
      el("page-title").textContent = activeLink.dataset.title || "";
      el("page-subtitle").textContent = activeLink.dataset.subtitle || "";
    }
    if (updateHash && location.hash !== `#${key}`) {
      history.replaceState(null, "", `#${key}`);
    }
    window.scrollTo({ top: 0, behavior: "auto" });
  };

  const fromHash = () => {
    const name = (location.hash || "").replace(/^#/, "") || "overview";
    apply(name, false);
  };

  document.addEventListener("click", (event) => {
    const link = event.target instanceof Element ? event.target.closest("[data-panel-link]") : null;
    if (!link) return;
    event.preventDefault();
    apply(link.dataset.panelLink, true);
  });
  window.addEventListener("hashchange", fromHash);
  fromHash();
}

function setPasswordError(message) {
  const box = el("wb-pw-err");
  if (!box) return;
  box.textContent = message || "";
  box.hidden = !message;
}

function showPasswordModal() {
  passwordChangeRequired = true;
  stopAllPollers();
  if (!document.hidden) setPollState(true, "请先设置新密码");
  const modal = el("wb-pw-modal");
  if (!modal) return;
  if (!modal.hidden) return;
  modal.hidden = false;
  setPasswordError("");
  const input = el("wb-pw-new");
  const confirmInput = el("wb-pw-confirm");
  if (input) input.value = "";
  if (confirmInput) confirmInput.value = "";
  if (input) window.setTimeout(() => input.focus(), 0);
}

async function checkPasswordRequirement() {
  try {
    const response = await fetch("/workbench/api/me");
    const data = await response.json().catch(() => ({}));
    if (response.status === 401) {
      redirectToLoginOnce();
      return true;
    }
    if (
      (data && data.password_change_required === true) ||
      (response.status === 403 && data && data.code === "password_change_required")
    ) {
      showPasswordModal();
      return true;
    }
  } catch {
    /* 网络异常交给后续列表请求的失败提示，不要静默卡住 */
  }
  return false;
}

async function submitPasswordChange() {
  if (passwordChangeBusy) return;
  const newInput = el("wb-pw-new");
  const confirmInput = el("wb-pw-confirm");
  const button = el("wb-pw-save");
  const next = newInput ? newInput.value : "";
  const again = confirmInput ? confirmInput.value : "";
  if (next.length < 8) {
    setPasswordError("新密码至少 8 位");
    if (newInput) newInput.focus();
    return;
  }
  if (next !== again) {
    setPasswordError("两次输入的新密码不一致");
    if (confirmInput) confirmInput.focus();
    return;
  }

  passwordChangeBusy = true;
  const originalText = button ? button.textContent : "";
  if (button) {
    button.disabled = true;
    button.textContent = "保存中…";
  }
  setPasswordError("");
  try {
    await api("/workbench/api/me/password", {
      method: "POST",
      headers: JSON_HEADERS,
      body: JSON.stringify({ password: next }),
    });
    passwordChangeRequired = false;
    const modal = el("wb-pw-modal");
    if (modal) modal.hidden = true;
    if (newInput) newInput.value = "";
    if (confirmInput) confirmInput.value = "";
    wbNotify("新密码已设置", "ok");
    if (document.hidden) {
      setPollState(true);
    } else {
      setPollState(false);
      startPollers(false);
    }
    await refreshAll(true);
  } catch (error) {
    if (error && error.status === 401) {
      setPasswordError("会话已失效，请重新登录");
      return;
    }
    // 另一个标签页可能已经完成改密：重新确认服务端状态，已完成就关闭弹窗并恢复刷新。
    try {
      const response = await fetch("/workbench/api/me");
      if (response.ok) {
        const data = await response.json().catch(() => ({}));
        if (data.password_change_required !== true) {
          passwordChangeRequired = false;
          const modal = el("wb-pw-modal");
          if (modal) modal.hidden = true;
          if (newInput) newInput.value = "";
          if (confirmInput) confirmInput.value = "";
          wbNotify("密码已在其它页面设置", "ok");
          if (document.hidden) {
            setPollState(true);
          } else {
            setPollState(false);
            startPollers(false);
          }
          await refreshAll(true);
          return;
        }
      } else if (response.status === 401) {
        setPasswordError("会话已失效，请重新登录");
        redirectToLoginOnce();
        return;
      }
    } catch {
      /* 网络异常按普通错误提示 */
    }
    setPasswordError(`设置失败：${error.message}`);
  } finally {
    passwordChangeBusy = false;
    if (button) {
      button.disabled = false;
      button.textContent = originalText;
    }
  }
}

function bindPasswordModal() {
  const modal = el("wb-pw-modal");
  if (!modal) return;
  const save = el("wb-pw-save");
  if (save) save.addEventListener("click", submitPasswordChange);
  for (const id of ["wb-pw-new", "wb-pw-confirm"]) {
    const input = el(id);
    if (!input) continue;
    input.addEventListener("keydown", (event) => {
      if (event.key === "Enter") {
        event.preventDefault();
        submitPasswordChange();
      }
    });
  }
}

async function init() {
  bindDialog();
  bindStaticEvents();
  bindFilters();
  bindDelegatedClicks();
  bindPanelNav();
  bindPasswordModal();
  bindPromptEvents();

  document.addEventListener("click", async (event) => {
    const menu = event.target instanceof Element ? event.target.closest("details.action-menu") : null;
    for (const node of document.querySelectorAll("details.action-menu[open]")) {
      if (node !== menu) node.open = false;
    }
  });

  document.addEventListener("visibilitychange", handleVisibilityChange);

  markUpdated("backup");
  markUpdated("log");
  syncDiskDaysButton();
  loadPreRestore();

  if (await checkPasswordRequirement()) return;
  if (document.hidden) {
    setPollState(true);
  } else {
    setPollState(false);
    startPollers(false);
  }
  await refreshAll(true);
}

/* ───────────────────────── 账号（权限完全由账号决定） ───────────────────────── */

const accState = { list: [] };
// 展开着的「可见工作流」：重画账号行时恢复，勾选完不会自己收起
const openAccPerms = new Set();

document.addEventListener(
  "toggle",
  (event) => {
    const id = event.target?.dataset?.accPerm || "";
    if (!id) return;
    if (event.target.open) openAccPerms.add(id);
    else openAccPerms.delete(id);
  },
  true,
);

function accTemplateText(account) {
  if (account.role === "admin") return "全部（管理员）";
  if (account.templates === null) return "全部工作流";
  // 模板删掉后账号权限里可能还挂着已删的 id：只统计现在真的存在的（服务端数据不改）
  const known = new Set((state.templates || []).map((item) => item.id));
  const count = (account.templates || []).filter((id) => known.has(id)).length;
  if (!count) return "无";
  return `${count} 个工作流`;
}

function renderAccounts() {
  const body = el("acc-body");
  const empty = el("acc-empty");
  if (!body) return;
  el("acc-count").textContent = accState.list.length;
  if (!accState.list.length) {
    body.innerHTML = "";
    empty.hidden = false;
    return;
  }
  empty.hidden = true;
  const templates = state.templates || [];
  body.innerHTML = accState.list.map((account) => {
    const isAdmin = account.role === "admin";
    const safeAccountId = escapeHtml(account.id);
    const safeRole = escapeHtml(account.role);
    const safeName = escapeHtml(account.username);
    const initial = escapeHtml(String(account.username || "?").trim().slice(0, 1).toUpperCase() || "?");
    const sessions = Number(account.sessions) || 0;
    const disabled = Boolean(account.disabled);
    const boxes = templates.map((template) => {
      const checked = isAdmin || account.templates === null || (account.templates || []).includes(template.id);
      return `<label class="perm-option"><input type="checkbox" data-acc-tpl="${safeAccountId}" value="${escapeHtml(template.id)}"${checked ? " checked" : ""}${isAdmin ? " disabled" : ""} /><span>${escapeHtml(template.name)}</span></label>`;
    }).join("");
    const permission = isAdmin
      ? `<div class="acc-perm-static"><span>全部工作流与图片（管理员权限，不受模板勾选限制）</span></div>`
      : `<div class="acc-perm">
          <span class="acc-perm-label">可见工作流 <b>${escapeHtml(accTemplateText(account))}</b></span>
          <details class="perm" data-acc-perm="${safeAccountId}"${openAccPerms.has(account.id) ? " open" : ""}>
            <summary>调整可见工作流</summary>
            <div class="perm-panel">
              <div class="perm-toolbar">
                <label class="perm-all"><input type="checkbox" data-acc-all="${safeAccountId}"${account.templates === null ? " checked" : ""} /> 全部（含以后新发布的）</label>
                <span class="perm-hint">勾选后自动保存</span>
              </div>
              <div class="perm-grid">${boxes || '<span class="note" style="margin:0">还没有发布模板</span>'}</div>
            </div>
          </details>
        </div>`;
    return `<article class="account-card${isAdmin ? " is-admin" : ""}${disabled ? " is-disabled" : ""}">
      <div class="acc-head">
        <div class="acc-identity">
          <span class="acc-avatar" aria-hidden="true">${initial}</span>
          <div style="min-width:0">
            <div class="acc-name">
              <span>${safeName}</span>
              <span class="badge ${isAdmin ? "ok" : ""}">${isAdmin ? "管理员" : "普通账号"}</span>
              ${disabled ? '<span class="badge bad">已禁用</span>' : ""}
            </div>
            <div class="acc-sub">
              <span class="mono">${safeAccountId}</span>
              <span>最近登录 ${fmtTime(account.last_login)}</span>
              <span>会话 ${sessions}</span>
            </div>
          </div>
        </div>
        <div class="acc-actions">
          <button type="button" data-acc-pw="${safeAccountId}" aria-label="修改 ${safeName} 的密码">改密码</button>
          <button type="button" data-acc-role="${safeAccountId}" data-role="${safeRole}">${isAdmin ? "取消管理员" : "设为管理员"}</button>
          <details class="action-menu">
            <summary>更多</summary>
            <div class="menu">
              <button type="button" data-acc-toggle="${safeAccountId}" data-disabled="${disabled ? 1 : 0}">${disabled ? "启用账号" : "禁用账号"}</button>
              <button type="button" data-acc-kick="${safeAccountId}" data-name="${safeName}" title="让这个账号所有已登录的设备立刻掉线">踢下线</button>
              <button class="danger" type="button" data-acc-del="${safeAccountId}" data-name="${safeName}">删除账号</button>
            </div>
          </details>
        </div>
      </div>
      ${permission}
    </article>`;
  }).join("");
}

async function loadAccounts() {
  try {
    const data = await api("/workbench/api/accounts");
    accState.list = data.accounts || [];
    renderAccounts();
    // 提示词库的「归属」列要用账号名，账号读完重画一次
    if (typeof renderPrompts === "function") renderPrompts();
    markUpdated("acc");
    return true;
  } catch (error) {
    markFailed("acc", error);
    return false;
  }
}

async function createAccount() {
  const name = (el("acc-name").value || "").trim();
  const pass = el("acc-pass").value || "";
  const role = el("acc-role").value || "user";
  el("acc-err").textContent = "";
  if (!name || !pass) {
    el("acc-err").textContent = "用户名和密码都要填";
    return;
  }
  el("acc-add").disabled = true;
  try {
    await api("/workbench/api/accounts", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ username: name, password: pass, role, templates: role === "admin" ? null : [] }),
    });
    el("acc-name").value = "";
    el("acc-pass").value = "";
    wbNotify(`已创建账号「${name}」`, "ok");
    await loadAccounts();
  } catch (error) {
    el("acc-err").textContent = `创建失败：${error.message}`;
  } finally {
    el("acc-add").disabled = false;
  }
}

async function patchAccount(id, patch, message) {
  await api(`/workbench/api/accounts/${encodeURIComponent(id)}`, {
    method: "PATCH",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(patch),
  });
  if (message) wbNotify(message, "ok");
  await loadAccounts();
}

document.addEventListener("click", async (event) => {
  const target = event.target;
  if (target.id === "acc-add") {
    await createAccount();
    return;
  }
  if (target.id === "acc-logout-all") {
    const ok = await wbConfirm({
      title: "让所有账号全部下线？",
      body: "除了你当前这个浏览器，其他所有登录（包括手机 App）都会立刻失效，需要重新输入密码。",
      danger: true,
      confirmText: "全部下线",
    });
    if (!ok) return;
    try {
      const data = await api("/workbench/api/accounts/logout-all", { method: "POST" });
      wbNotify(`已下线 ${Number(data.revoked) || 0} 个会话`, "ok");
      await loadAccounts();
    } catch (error) {
      wbNotify(`全部下线失败：${error.message}`, "bad");
    }
    return;
  }
  const pw = target.dataset?.accPw;
  if (pw) {
    const item = accState.list.find((row) => row.id === pw);
    const value = await wbInput({
      title: `给「${item ? item.username : "账号"}」设置新密码`,
      placeholder: "至少 8 位",
      password: true,
    });
    if (!value) return;
    try {
      await patchAccount(pw, { password: value }, "密码已更新（该账号需要重新登录）");
    } catch (error) {
      wbNotify(`改密码失败：${error.message}`, "error");
    }
    return;
  }
  const role = target.dataset?.accRole;
  if (role) {
    const next = target.dataset.role === "admin" ? "user" : "admin";
    try {
      await patchAccount(role, { role: next }, next === "admin" ? "已设为管理员" : "已取消管理员");
    } catch (error) {
      wbNotify(`改角色失败：${error.message}`, "error");
    }
    return;
  }
  const toggle = target.dataset?.accToggle;
  if (toggle) {
    const next = target.dataset.disabled === "1" ? false : true;
    try {
      await patchAccount(toggle, { disabled: next }, next ? "已禁用（该账号会掉线）" : "已启用");
    } catch (error) {
      wbNotify(`操作失败：${error.message}`, "error");
    }
    return;
  }
  const kick = target.dataset?.accKick;
  if (kick) {
    const item = accState.list.find((row) => row.id === kick);
    const name = item ? item.username : target.dataset.name || "该账号";
    const ok = await wbConfirm({
      title: `让「${name}」全部下线？`,
      body: "这个账号所有已登录的设备 / 浏览器都会立刻掉线，需要重新输入密码才能再登录。",
      danger: true,
      confirmText: "踢下线",
    });
    if (!ok) return;
    try {
      const data = await api(`/workbench/api/accounts/${encodeURIComponent(kick)}/logout`, { method: "POST" });
      wbNotify(`已下线 ${Number(data.revoked) || 0} 个会话`, "ok");
      await loadAccounts();
    } catch (error) {
      wbNotify(`踢下线失败：${error.message}`, "bad");
    }
    return;
  }
  const del = target.dataset?.accDel;
  if (del) {
    const name = target.dataset.name || "";
    const ok = await wbConfirm({
      title: `删除账号「${name}」？`,
      body: "删除后这个账号立刻无法登录，它出的图仍保留在电脑上（只有管理员看得到）。",
      danger: true,
    });
    if (!ok) return;
    try {
      await api(`/workbench/api/accounts/${encodeURIComponent(del)}`, { method: "DELETE" });
      wbNotify("已删除", "ok");
      await loadAccounts();
    } catch (error) {
      wbNotify(`删除失败：${error.message}`, "error");
    }
  }
});

document.addEventListener("change", async (event) => {
  const target = event.target;
  const allId = target.dataset?.accAll;
  if (allId) {
    try {
      await patchAccount(allId, { templates: target.checked ? null : [] }, target.checked ? "已设为全部工作流" : "已清空工作流权限");
    } catch (error) {
      wbNotify(`保存失败：${error.message}`, "error");
    }
    return;
  }
  const tplId = target.dataset?.accTpl;
  if (tplId) {
    const boxes = [...document.querySelectorAll(`[data-acc-tpl="${tplId}"]`)];
    const picked = boxes.filter((box) => box.checked).map((box) => box.value);
    try {
      await patchAccount(tplId, { templates: picked.length === boxes.length ? null : picked }, "权限已保存");
    } catch (error) {
      wbNotify(`保存失败：${error.message}`, "error");
    }
  }
});

/* 账号列表已纳入 POLLERS（15 秒）并跟随页面可见性暂停/恢复 */

/* ───────────────────────── 提示词库（正向 / 反向 + 共享） ───────────────────────── */

const libState = { list: [], kind: "all", theme: "all", query: "", editingId: "" };

const PROMPT_THEME_LABELS = [
  "人像写真", "夏日海边", "冬日雪景", "都市夜景", "街拍日常", "室内居家",
  "校园青春", "古风国风", "二次元动漫", "赛博科幻", "自然旅拍", "职场商务",
  "复古胶片", "美食静物", "通用",
];

function libThemesHtml(item) {
  const themes = Array.isArray(item.themes) ? item.themes.filter(Boolean) : [];
  if (!themes.length) {
    return item.themed === false ? '<span class="lib-themes"><span class="lib-theme pending">分类中</span></span>' : "";
  }
  return `<span class="lib-themes">${themes.slice(0, 3).map((theme) => `<span class="lib-theme">${escapeHtml(theme)}</span>`).join("")}</span>`;
}

function libKindBadge(kind) {
  return kind === "negative"
    ? '<span class="badge warn">反向</span>'
    : '<span class="badge ok">正向</span>';
}

function libOwnerText(owner) {
  if (!owner) return "本机";
  if (owner.startsWith("acct:")) {
    const id = owner.slice(5);
    const account = accState.list.find((row) => row.id === id);
    return account ? escapeHtml(account.username) : `账号 ${escapeHtml(id)}`;
  }
  return escapeHtml(owner);
}

function renderPrompts() {
  const body = el("lib-body");
  const empty = el("lib-empty");
  if (!body) return;
  el("lib-count").textContent = libState.list.length;

  const query = (libState.query || "").trim().toLowerCase();
  const list = libState.list.filter((item) => {
    if (libState.theme && libState.theme !== "all") {
      const themes = Array.isArray(item.themes) ? item.themes : [];
      if (!themes.includes(libState.theme)) return false;
    }
    if (!query) return true;
    const themes = Array.isArray(item.themes) ? item.themes.join(" ") : "";
    return `${item.label || ""} ${item.text || ""} ${item.template || ""} ${themes}`
      .toLowerCase()
      .includes(query);
  });

  if (!list.length) {
    body.innerHTML = "";
    empty.hidden = false;
    empty.textContent = libState.list.length ? "没有匹配的提示词" : "还没有提示词，点「新建提示词」加一条。";
    return;
  }
  empty.hidden = true;
  body.innerHTML = list.map((item) => `<tr>
      <td data-label="提示词">
        <span class="lib-title">${escapeHtml(item.label || "未命名")}${item.shared ? ' <span class="badge">共享</span>' : ""}${item.disabled ? ' <span class="badge warn">已禁用</span>' : ""}</span>
        <span class="lib-text">${escapeHtml(item.text || "")}</span>
        ${libThemesHtml(item)}
      </td>
      <td data-label="类型">${libKindBadge(item.kind)}</td>
      <td data-label="来源模板"><span class="lib-src">${escapeHtml(item.template || "—")}</span></td>
      <td data-label="归属">${libOwnerText(item.owner)}</td>
      <td data-label="更新时间">${fmtTime(item.updated_at || item.created_at)}</td>
      <td class="actions">
        <button data-lib-edit="${escapeHtml(item.id)}">编辑</button>
        <button class="danger" data-lib-del="${escapeHtml(item.id)}" data-name="${escapeHtml(item.label || "")}">删除</button>
      </td>
    </tr>`).join("");
}

async function refreshThemeStatus() {
  const node = el("lib-theme-status");
  if (!node) return;
  try {
    const data = await api("/workbench/api/prompts/themes/status");
    const job = data.job || {};
    const pending = Number(data.pending || 0);
    const total = Number(data.total || 0);
    if (job.running) {
      node.textContent = `主题分类：进行中 ${job.done_groups || 0}/${job.total_groups || "?"} 组 · 待补 ${pending} 条`;
    } else if (pending > 0) {
      node.textContent = `主题分类：待补 ${pending}/${total} 条${job.error ? `（上次失败：${job.error}）` : ""}`;
    } else {
      node.textContent = `主题分类：已完成 ${total} 条`;
    }
  } catch (error) {
    node.textContent = `主题分类：读取失败${error && error.message ? `（${error.message}）` : ""}`;
  }
}

async function loadPrompts() {
  try {
    const kind = libState.kind || "all";
    const data = await api(`/workbench/api/prompts?kind=${encodeURIComponent(kind)}`);
    libState.list = data.prompts || [];
    renderPrompts();
    markUpdated("prompts");
    refreshThemeStatus();
    return true;
  } catch (error) {
    markFailed("prompts", error);
    return false;
  }
}

function libPickedKind() {
  const picked = document.querySelector('input[name="lib-kind"]:checked');
  return picked ? picked.value : "positive";
}

function libSetKind(kind) {
  const value = kind === "negative" ? "negative" : "positive";
  document.querySelectorAll('input[name="lib-kind"]').forEach((box) => {
    box.checked = box.value === value;
  });
}

function openPromptEditor(item) {
  libState.editingId = item ? item.id : "";
  libState.editingCategory = item ? item.category || "" : "";
  el("lib-editor").hidden = false;
  el("lib-text").value = item ? item.text || "" : "";
  el("lib-label").value = item ? item.label || "" : "";
  libSetKind(item ? item.kind : libState.kind === "negative" ? "negative" : "positive");
  el("lib-shared").checked = item ? Boolean(item.shared) : false;
  const categoryEl = el("lib-category");
  if (categoryEl) {
    categoryEl.value = item && item.category ? item.category : "";
    categoryEl.disabled = !item || item.kind === "negative";
  }
  const disabledEl = el("lib-disabled");
  if (disabledEl) disabledEl.checked = item ? Boolean(item.disabled) : false;
  el("lib-err").textContent = "";
  el("lib-editor-hint").textContent = item
    ? `正在编辑「${item.label || "未命名"}」`
    : "新建：填好内容点「保存」。";
  el("lib-editor").scrollIntoView({ behavior: "smooth", block: "nearest" });
  el("lib-text").focus();
}

function closePromptEditor() {
  libState.editingId = "";
  el("lib-editor").hidden = true;
  el("lib-editor-hint").textContent = "新建或编辑时在下面的表单里填内容。";
  el("lib-err").textContent = "";
}

async function savePrompt() {
  const text = (el("lib-text").value || "").trim();
  if (!text) {
    el("lib-err").textContent = "提示词内容不能为空";
    el("lib-text").focus();
    return;
  }
  const body = {
    text,
    label: (el("lib-label").value || "").trim(),
    kind: libPickedKind(),
    shared: el("lib-shared").checked,
  };
  const categoryEl = el("lib-category");
  if (categoryEl && body.kind === "positive" && libState.editingId) {
    const original = libState.editingCategory || "";
    if (categoryEl.value && categoryEl.value !== original) {
      body.category = categoryEl.value;
    } else if (!categoryEl.value && original) {
      // 选择「自动分类」：显式解除手动锁定并触发重新自动分类
      body.category = "";
    }
  }
  const disabledEl = el("lib-disabled");
  if (disabledEl) body.disabled = disabledEl.checked;
  const editingId = libState.editingId;
  await action(
    el("lib-save"),
    "prompt:save",
    "保存中…",
    async () => {
      if (editingId) {
        await api(`/workbench/api/prompts/${encodeURIComponent(editingId)}`, {
          method: "PATCH",
          headers: JSON_HEADERS,
          body: JSON.stringify(body),
        });
        wbNotify("提示词已更新", "ok");
      } else {
        await api("/workbench/api/prompts", {
          method: "POST",
          headers: JSON_HEADERS,
          body: JSON.stringify(body),
        });
        wbNotify("提示词已加入库", "ok");
      }
      closePromptEditor();
      await loadPrompts();
      return true;
    },
    "保存提示词失败",
  );
}

async function deletePrompt(button, id, label) {
  const ok = await wbConfirm({
    title: `删除提示词「${label || "未命名"}」？`,
    body: "删掉后这个提示词就不能再被调用了，工作流本身不受影响。",
    danger: true,
  });
  if (!ok) return;
  await action(
    button,
    `prompt:del:${id}`,
    "删除中…",
    async () => {
      await api(`/workbench/api/prompts/${encodeURIComponent(id)}`, { method: "DELETE" });
      wbNotify("提示词已删除", "ok");
      if (libState.editingId === id) closePromptEditor();
      await loadPrompts();
      return true;
    },
    "删除提示词失败",
  );
}

function bindPromptEvents() {
  const themeFilter = el("lib-theme-filter");
  if (themeFilter) {
    PROMPT_THEME_LABELS.forEach((label) => {
      const option = document.createElement("option");
      option.value = label;
      option.textContent = label;
      themeFilter.appendChild(option);
    });
    themeFilter.addEventListener("change", () => {
      libState.theme = themeFilter.value || "all";
      renderPrompts();
    });
  }
  const themeRun = el("lib-theme-run");
  if (themeRun) {
    themeRun.addEventListener("click", async () => {
      if (themeRun.disabled) return;
      themeRun.disabled = true;
      const original = themeRun.textContent;
      themeRun.textContent = "分类中…";
      try {
        await api("/workbench/api/prompts/themes/classify", {
          method: "POST",
          headers: JSON_HEADERS,
          body: "{}",
        });
        wbNotify("已触发后台主题分类", "ok");
        refreshThemeStatus();
        setTimeout(refreshThemeStatus, 1500);
        setTimeout(() => { loadPrompts(); }, 3000);
      } catch (error) {
        wbNotify(`触发主题分类失败：${error.message || "未知错误"}`, "err");
      } finally {
        themeRun.disabled = false;
        themeRun.textContent = original;
      }
    });
  }
  el("lib-new").addEventListener("click", () => openPromptEditor(null));
  el("lib-cancel").addEventListener("click", closePromptEditor);
  el("lib-save").addEventListener("click", savePrompt);
  el("lib-filter").addEventListener("change", () => {
    libState.kind = el("lib-filter").value || "all";
    loadPrompts();
  });
  el("lib-search").addEventListener("input", () => {
    libState.query = el("lib-search").value || "";
    renderPrompts();
  });

  document.addEventListener("click", async (event) => {
    const target = event.target;
    if (!(target instanceof Element)) return;
    const edit = target.closest("[data-lib-edit]");
    if (edit) {
      const item = libState.list.find((row) => row.id === edit.dataset.libEdit);
      if (item) openPromptEditor(item);
      return;
    }
    const del = target.closest("[data-lib-del]");
    if (del) {
      await deletePrompt(del, del.dataset.libDel || "", del.dataset.name || "");
    }
  });
}

/* 提示词库轮询已纳入 POLLERS（20 秒）并跟随页面可见性暂停/恢复 */

if (document.readyState === "loading") {
  document.addEventListener("DOMContentLoaded", init);
} else {
  init();
}
