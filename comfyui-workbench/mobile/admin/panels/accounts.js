"use strict";

import { api, el, escapeHtml, JSON_HEADERS } from "../api.js";
import { fmtTime, markFailed, markUpdated, wbConfirm, wbInput, wbNotify } from "../ui.js";
import { emit, on, registerPanel, state } from "../store.js";
import { loadTemplates } from "./templates.js";

const accState = { list: [] };
// 展开着的「可见工作流」：重画账号行时恢复，勾选完不会自己收起
const openAccPerms = new Set();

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
  el("acc-count").textContent = String(accState.list.length);
  const navCount = el("nav-acc-count");
  if (navCount) {
    navCount.textContent = String(accState.list.length);
    navCount.hidden = !accState.list.length;
  }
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

export async function loadAccounts() {
  try {
    const data = await api("/workbench/api/accounts");
    accState.list = data.accounts || [];
    state.accounts = accState.list;
    renderAccounts();
    emit("accounts", accState.list);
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
      headers: JSON_HEADERS,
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
    headers: JSON_HEADERS,
    body: JSON.stringify(patch),
  });
  if (message) wbNotify(message, "ok");
  await loadAccounts();
}

export function initAccounts() {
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

  document.addEventListener("click", async (event) => {
    const target = event.target;
    if (!(target instanceof Element)) return;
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

    const button = target.closest("button");
    if (!button) return;
    const menu = button.closest("details.action-menu");
    if (menu) menu.open = false;
    const data = button.dataset;

    if (data.accPw) {
      const item = accState.list.find((row) => row.id === data.accPw);
      const value = await wbInput({
        title: `给「${item ? item.username : "账号"}」设置新密码`,
        placeholder: "至少 8 位",
        password: true,
      });
      if (!value) return;
      try {
        await patchAccount(data.accPw, { password: value }, "密码已更新（该账号需要重新登录）");
      } catch (error) {
        wbNotify(`改密码失败：${error.message}`, "bad");
      }
      return;
    }
    if (data.accRole) {
      const next = data.role === "admin" ? "user" : "admin";
      try {
        await patchAccount(data.accRole, { role: next }, next === "admin" ? "已设为管理员" : "已取消管理员");
      } catch (error) {
        wbNotify(`改角色失败：${error.message}`, "bad");
      }
      return;
    }
    if (data.accToggle) {
      const next = data.disabled === "1" ? false : true;
      try {
        await patchAccount(data.accToggle, { disabled: next }, next ? "已禁用（该账号会掉线）" : "已启用");
      } catch (error) {
        wbNotify(`操作失败：${error.message}`, "bad");
      }
      return;
    }
    if (data.accKick) {
      const item = accState.list.find((row) => row.id === data.accKick);
      const name = item ? item.username : data.name || "该账号";
      const ok = await wbConfirm({
        title: `让「${name}」全部下线？`,
        body: "这个账号所有已登录的设备 / 浏览器都会立刻掉线，需要重新输入密码才能再登录。",
        danger: true,
        confirmText: "踢下线",
      });
      if (!ok) return;
      try {
        const result = await api(`/workbench/api/accounts/${encodeURIComponent(data.accKick)}/logout`, { method: "POST" });
        wbNotify(`已下线 ${Number(result.revoked) || 0} 个会话`, "ok");
        await loadAccounts();
      } catch (error) {
        wbNotify(`踢下线失败：${error.message}`, "bad");
      }
      return;
    }
    if (data.accDel) {
      const name = data.name || "";
      const ok = await wbConfirm({
        title: `删除账号「${name}」？`,
        body: "删除后这个账号立刻无法登录，它出的图仍保留在电脑上（只有管理员看得到）。",
        danger: true,
      });
      if (!ok) return;
      try {
        await api(`/workbench/api/accounts/${encodeURIComponent(data.accDel)}`, { method: "DELETE" });
        wbNotify("已删除", "ok");
        await loadAccounts();
      } catch (error) {
        wbNotify(`删除失败：${error.message}`, "bad");
      }
    }
  });

  document.addEventListener("change", async (event) => {
    const target = event.target;
    const allId = target?.dataset?.accAll;
    if (allId) {
      try {
        await patchAccount(allId, { templates: target.checked ? null : [] }, target.checked ? "已设为全部工作流" : "已清空工作流权限");
      } catch (error) {
        wbNotify(`保存失败：${error.message}`, "bad");
      }
      return;
    }
    const tplId = target?.dataset?.accTpl;
    if (tplId) {
      const boxes = [...document.querySelectorAll(`[data-acc-tpl="${CSS.escape(tplId)}"]`)];
      const picked = boxes.filter((box) => box.checked).map((box) => box.value);
      try {
        await patchAccount(tplId, { templates: picked.length === boxes.length ? null : picked }, "权限已保存");
      } catch (error) {
        wbNotify(`保存失败：${error.message}`, "bad");
      }
    }
  });

  on("templates", () => {
    if (accState.list.length) renderAccounts();
  });

  registerPanel("accounts", {
    loaders: [loadAccounts, loadTemplates],
    pollers: [
      { key: "accounts", ms: 15000, run: loadAccounts },
      { key: "templates", ms: 30000, run: loadTemplates },
    ],
  });
}
