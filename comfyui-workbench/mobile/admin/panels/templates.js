"use strict";

import { api, el, escapeHtml, JSON_HEADERS } from "../api.js";
import { action, fmtTime, markFailed, markUpdated, wbConfirm, wbInput, wbNotify } from "../ui.js";
import { emit, registerPanel, state } from "../store.js";

let templatesSignature = "";

function setNavCount(id, count) {
  const node = el(id);
  if (!node) return;
  node.textContent = String(count);
  node.hidden = !count;
}
let sourceSignature = "";
const PALETTES = ["", "p", "o", "g"];

function templateIconSvg(hasImage) {
  return hasImage
    ? '<svg viewBox="0 0 24 24" aria-hidden="true"><rect x="3" y="4" width="18" height="16" rx="3"/><circle cx="8.5" cy="9.5" r="1.6"/><path d="m4 17 5-5 4 4 2.5-2.5L20 18"/></svg>'
    : '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 3c.7 4.6 2.4 6.3 7 7-4.6.7-6.3 2.4-7 7-.7-4.6-2.4-6.3-7-7 4.6-.7 6.3-2.4 7-7Z"/><path d="M19 15c.3 1.8 1 2.5 2.8 2.8-1.8.3-2.5 1-2.8 2.8-.3-1.8-1-2.5-2.8-2.8 1.8-.3 2.5-1 2.8-2.8Z"/></svg>';
}

function syncSourceOptions(templates) {
  const values = [...new Set(templates.map((item) => String(item.source || "")).filter(Boolean))].sort();
  const signature = JSON.stringify(values);
  if (signature === sourceSignature) return;
  sourceSignature = signature;
  const select = el("tpl-source-filter");
  if (!select) return;
  const keep = select.value;
  select.innerHTML = '<option value="">全部来源</option>' + values.map((value) => `<option value="${escapeHtml(value)}">${escapeHtml(value)}</option>`).join("");
  if (values.includes(keep)) select.value = keep;
}

function renderTemplates() {
  const templates = state.templates || [];
  syncSourceOptions(templates);

  const query = (el("tpl-filter").value || "").trim().toLowerCase();
  const source = el("tpl-source-filter").value || "";
  const visible = templates.filter((template) => {
    if (source && String(template.source || "") !== source) return false;
    if (!query) return true;
    return `${template.name || ""} ${template.source || ""}`.toLowerCase().includes(query);
  });

  el("tpl-count").textContent = String(templates.length);
  setNavCount("nav-tpl-count", templates.length);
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
    .map((template, index) => {
      const name = escapeHtml(template.name);
      const id = escapeHtml(template.id);
      const caps = [
        template.has_text ? '<span class="badge blue">提示词</span>' : "",
        template.has_image ? '<span class="badge purple">参考图</span>' : "",
      ].filter(Boolean).join("");
      const sourceText = template.source ? `来源：${escapeHtml(template.source)}` : "来源：-";
      return `<tr>
        <td data-label="模板名"><div class="tpl-cell"><span class="tpl-ico ${PALETTES[index % PALETTES.length]}">${templateIconSvg(template.has_image)}</span><div><span class="t-strong">${name}</span><span class="t-sub">${sourceText}</span></div></div></td>
        <td data-label="参数">${escapeHtml(template.param_count)}</td>
        <td data-label="能力"><div class="tpl-caps">${caps || '<span class="muted">—</span>'}</div></td>
        <td data-label="更新时间" class="t-mono">${escapeHtml(fmtTime(template.updated_at))}</td>
        <td data-label="操作" class="actions">
          <button type="button" data-detail="${id}" aria-label="查看模板 ${name} 的详情">详情</button>
          <details class="action-menu">
            <summary aria-label="模板 ${name} 的更多操作">更多</summary>
            <div class="menu">
              <button type="button" data-rename="${id}" data-name="${name}">重命名</button>
              <button class="danger" type="button" data-del="${id}" data-name="${name}">删除</button>
            </div>
          </details>
        </td>
      </tr>`;
    })
    .join("");
}

export async function loadTemplates() {
  try {
    const data = await api("/workbench/api/templates");
    const templates = Array.isArray(data.templates) ? data.templates : [];
    state.templates = templates;
    const signature = JSON.stringify(
      templates.map((item) => [item.id, item.name, item.param_count, item.updated_at, item.source, item.has_image, item.has_text]),
    );
    if (signature !== templatesSignature) {
      templatesSignature = signature;
      renderTemplates();
    } else {
      el("tpl-count").textContent = String(templates.length);
      setNavCount("nav-tpl-count", templates.length);
    }
    emit("templates", templates);
    markUpdated("templates");
    return true;
  } catch (error) {
    markFailed("templates", error);
    return false;
  }
}

async function toggleTemplateDetail(id) {
  const existing = document.querySelector(`tr.detail[data-for="${CSS.escape(id)}"]`);
  if (existing) {
    existing.remove();
    return;
  }
  const trigger = [...document.querySelectorAll("[data-detail]")].find((node) => node.dataset.detail === id);
  const row = trigger ? trigger.closest("tr") : null;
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
    detail.innerHTML = `<td colspan="5">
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
      if ((state.templates || []).some((item) => item.id !== id && String(item.name || "").trim() === name)) {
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

export function initTemplates() {
  el("tpl-filter").addEventListener("input", renderTemplates);
  el("tpl-source-filter").addEventListener("change", renderTemplates);

  document.addEventListener("click", async (event) => {
    const button = event.target instanceof Element ? event.target.closest("button") : null;
    if (!button) return;
    const menu = button.closest("details.action-menu");
    if (menu) menu.open = false;
    const data = button.dataset;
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
    }
  });

  registerPanel("templates", {
    loaders: [loadTemplates],
    pollers: [{ key: "templates", ms: 30000, run: loadTemplates }],
  });
}
