"use strict";

import { api, el, escapeHtml, JSON_HEADERS } from "../api.js";
import { fmtBytes, fmtTime, markFailed, markUpdated, wbNotify } from "../ui.js";
import { registerPanel, state } from "../store.js";

const RUN_STATUS = {
  done: "完成",
  running: "生成中",
  queued: "排队",
  partial: "部分完成",
  cancelled: "已取消",
  timeout: "超时",
  error: "失败",
};

let runFilterSignature = "";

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
  const ownerBits = run.addr ? `<span class="dev-addr">${escapeHtml(run.addr)}</span>` : "";
  const errorCell = error
    ? `<span class="run-err" title="${escapeHtml(error)}" aria-label="${escapeHtml(error)}">${escapeHtml(error)}</span>`
    : '<span class="muted">-</span>';
  const active = ["queued", "running"].includes(run.status);
  const actionCell = active
    ? `<button class="danger" type="button" data-run-cancel="${escapeHtml(run.id)}">取消</button>`
    : '<span class="muted">-</span>';
  return `<tr>
    <td data-label="时间">${escapeHtml(fmtTime(run.created_at))}</td>
    <td data-label="模板">${escapeHtml(run.template_name || "-")}</td>
    <td data-label="归属"><span class="owner-name">${escapeHtml(ownerName)}</span>${ownerBits}</td>
    <td data-label="状态"><span class="badge${ok ? " ok" : bad ? " bad" : run.status === "running" ? " blue" : ""}">${escapeHtml(label)}</span></td>
    <td data-label="耗时">${escapeHtml(duration)}</td>
    <td data-label="备注" class="cell-err">${errorCell}</td>
    <td data-label="操作" class="actions">${actionCell}</td>
  </tr>`;
}

function updateTodayKpi() {
  const runs = state.runs || [];
  const start = new Date();
  start.setHours(0, 0, 0, 0);
  const today = runs.filter((run) => Number(run.created_at) * 1000 >= start.getTime());
  const ok = today.filter((run) => run.status === "done").length;
  const bad = today.filter((run) => run.status === "error" || run.status === "timeout").length;
  const value = el("kpi-today");
  const sub = el("kpi-today-sub");
  if (value) value.textContent = String(today.length);
  if (sub) sub.textContent = today.length ? `完成 ${ok} · 失败 ${bad}` : "最近 30 条中今天暂无运行";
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

export async function loadRuns() {
  try {
    const data = await api("/workbench/api/runs?limit=30");
    state.runs = Array.isArray(data.runs) ? data.runs : [];
    renderRuns();
    updateTodayKpi();
    markUpdated("runs");
    return true;
  } catch (error) {
    markFailed("runs", error);
    return false;
  }
}

function setBarWidth(barId, percent) {
  const value = Number.isFinite(Number(percent)) ? Math.max(0, Math.min(100, Number(percent))) : 0;
  const bar = el(barId);
  if (bar) {
    bar.style.width = `${value.toFixed(1)}%`;
    bar.className = value >= 85 ? "bad" : value >= 65 ? "warn" : "";
  }
  return value;
}

function setBar(key, percent) {
  const value = setBarWidth(`bar-${key}`, percent);
  const wrap = el(`bar-${key}-wrap`);
  if (wrap) wrap.setAttribute("aria-valuenow", String(Math.round(value)));
}

function gb(bytes) {
  const value = Number(bytes);
  if (!Number.isFinite(value) || value < 0) return "-";
  return `${(value / 1024 ** 3).toFixed(1)} GB`;
}

export async function loadStatus() {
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

    const queueKpi = el("kpi-queue");
    const queueSub = el("kpi-queue-sub");
    if (queueKpi) queueKpi.textContent = String(running + pending);
    if (queueSub) queueSub.textContent = `运行 ${running} · 排队 ${pending}`;

    const gpu = load.gpu || {};
    el("status-gpu").textContent =
      gpu.util != null
        ? `${gpu.util}%${gpu.temp != null ? ` · ${gpu.temp}°C` : ""}${gpu.name ? ` · ${gpu.name}` : ""}`
        : "读取不到（需要 nvidia-smi）";
    setBar("gpu", gpu.util != null ? gpu.util : 0);
    const kpiGpu = el("kpi-gpu");
    const kpiGpuSub = el("kpi-gpu-sub");
    if (kpiGpu) kpiGpu.textContent = gpu.util != null ? `${gpu.util}%` : "-";
    if (kpiGpuSub) kpiGpuSub.textContent = gpu.temp != null ? `${gpu.name ? `${gpu.name} · ` : ""}${gpu.temp}°C` : gpu.name || "读取不到（需要 nvidia-smi）";
    setBarWidth("kpi-gpu-bar", gpu.util != null ? gpu.util : 0);
    el("status-cpu").textContent = load.cpu != null ? `${Math.round(load.cpu)}%` : "-";

    if (system.vram_total) {
      const used = Math.max(0, system.vram_total - (system.vram_free || 0));
      const percent = (used / system.vram_total) * 100;
      el("status-vram").textContent = `${fmtBytes(used)} / ${fmtBytes(system.vram_total)}（${Math.round(percent)}%）`;
      setBar("vram", percent);
      const kpiVram = el("kpi-vram");
      const kpiVramSub = el("kpi-vram-sub");
      if (kpiVram) kpiVram.textContent = `${gb(used)} / ${gb(system.vram_total)}`;
      if (kpiVramSub) kpiVramSub.textContent = `占用 ${Math.round(percent)}%`;
      setBarWidth("kpi-vram-bar", percent);
    } else {
      el("status-vram").textContent = "-";
      setBar("vram", 0);
      if (el("kpi-vram")) el("kpi-vram").textContent = "-";
      if (el("kpi-vram-sub")) el("kpi-vram-sub").textContent = "-";
      setBarWidth("kpi-vram-bar", 0);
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

async function cancelRun(button, runId) {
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
    wbNotify(`取消失败：${error.message || "未知错误"}`, "bad");
    button.disabled = false;
  }
}

export function initOverview() {
  el("run-tpl-filter").addEventListener("change", renderRuns);
  el("run-status-filter").addEventListener("change", renderRuns);
  el("run-search").addEventListener("input", renderRuns);

  document.addEventListener("click", async (event) => {
    const target = event.target instanceof Element ? event.target.closest("[data-run-cancel]") : null;
    if (!target) return;
    await cancelRun(target, target.dataset.runCancel);
  });

  registerPanel("overview", {
    loaders: [loadStatus, loadRuns],
    pollers: [
      { key: "status", ms: 3000, run: loadStatus },
      { key: "runs", ms: 8000, run: loadRuns },
    ],
  });
}
