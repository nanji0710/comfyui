"use strict";

import { api, el, escapeHtml, JSON_HEADERS } from "../api.js";
import { action, fmtBytes, fmtClock, fmtTime, markFailed, markUpdated, sleep, wbConfirm, wbNotify } from "../ui.js";
import { registerPanel, state } from "../store.js";
import { loadTemplates } from "./templates.js";
import { loadPrompts } from "./prompts.js";

/* ───────── 模型与空间 ───────── */

export async function loadModels() {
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

/* ───────── 磁盘清理 ───────── */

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

export async function loadDisk() {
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
      return true;
    },
    "清理失败",
  );
  syncDiskDaysButton();
}

/* ───────── 日志 ───────── */

export async function loadLog() {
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

/* ───────── 备份 ───────── */

function backupImportPayload(payload) {
  const templates = Array.isArray(payload.templates) ? payload.templates.length : 0;
  const prompts = Array.isArray(payload.prompts) ? payload.prompts.length : 0;
  return { templates, prompts };
}

export async function loadPreRestore() {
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
      await loadPrompts();
      await loadPreRestore();
      return true;
    },
    "导入失败",
  );
}

export function initSystem() {
  markUpdated("backup");
  markUpdated("log");
  syncDiskDaysButton();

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

  document.addEventListener("click", async (event) => {
    const button = event.target instanceof Element ? event.target.closest("button") : null;
    if (!button) return;
    if (button.dataset.preRestore) {
      await restorePreBackup(button.dataset.preRestore, button);
      return;
    }
    if (button.dataset.diskClean) {
      await cleanDiskGroup(button, button.dataset.diskClean);
    }
  });

  registerPanel("system", {
    loaders: [loadModels, loadDisk, loadPreRestore, loadLog],
    pollers: [
      { key: "models", ms: 30000, run: loadModels },
      { key: "disk", ms: 30000, run: loadDisk },
      { key: "preRestore", ms: 60000, run: loadPreRestore },
    ],
  });
}
