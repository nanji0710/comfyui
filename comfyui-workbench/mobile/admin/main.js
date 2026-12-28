"use strict";

/** 工作台 PC 管理页入口：路由、侧栏、主题、改密门禁与面板初始化。 */

import { api, clearDataCaches, el, redirectToLoginOnce, setPasswordRequiredHandler, syncDataCacheScope } from "./api.js";
import { action, bindDialog, setPollState, wbConfirm, wbNotify } from "./ui.js";
import {
  PANEL_META,
  emit,
  enterPanel,
  handleVisibilityChange,
  pausePolling,
  refreshPanel,
  resumePolling,
  state,
} from "./store.js";
import { initOverview } from "./panels/overview.js";
import { initTemplates } from "./panels/templates.js";
import { initPrompts, setPromptTab } from "./panels/prompts.js";
import { initAccounts } from "./panels/accounts.js";
import { initConnection } from "./panels/connection.js";
import { initSystem } from "./panels/system.js";

let passwordChangeRequired = false;
let passwordChangeBusy = false;

/* ══════════ 主题 ══════════ */
const THEME_KEY = "wb-admin-theme";

function systemPrefersDark() {
  return window.matchMedia && window.matchMedia("(prefers-color-scheme: dark)").matches;
}

function currentThemeIsDark() {
  const attr = document.documentElement.dataset.theme;
  if (attr === "dark") return true;
  if (attr === "light") return false;
  return systemPrefersDark();
}

function applyTheme(mode) {
  if (mode === "light" || mode === "dark") document.documentElement.dataset.theme = mode;
  else document.documentElement.removeAttribute("data-theme");
}

function initTheme() {
  let saved = null;
  try {
    saved = localStorage.getItem(THEME_KEY);
  } catch {
    /* localStorage 不可用则跟随系统 */
  }
  applyTheme(saved);
  el("theme-btn")?.addEventListener("click", () => {
    const next = currentThemeIsDark() ? "light" : "dark";
    applyTheme(next);
    try {
      localStorage.setItem(THEME_KEY, next);
    } catch {
      /* ignore */
    }
  });
}

/* ══════════ 侧栏折叠 ══════════ */
const SIDE_KEY = "wb-admin-side-collapsed";

function initSidebar() {
  try {
    if (localStorage.getItem(SIDE_KEY) === "1") document.body.classList.add("side-collapsed");
  } catch {
    /* ignore */
  }
  el("side-toggle")?.addEventListener("click", () => {
    const collapsed = document.body.classList.toggle("side-collapsed");
    try {
      localStorage.setItem(SIDE_KEY, collapsed ? "1" : "0");
    } catch {
      /* ignore */
    }
  });
}

/* ══════════ 账号信息 / 退出 ══════════ */
function applyMe(data) {
  state.me = data || null;
  syncDataCacheScope(data).catch(() => {});
  const account = (data && data.account) || {};
  const name = account.username || (data && data.admin ? "admin" : "用户");
  if (el("side-user-name")) el("side-user-name").textContent = name;
  if (el("side-user-role")) el("side-user-role").textContent = data && data.admin ? "管理员" : "普通账号";
  if (el("side-avatar")) el("side-avatar").textContent = String(name || "?").trim().slice(0, 1).toUpperCase() || "?";
}

function initLogout() {
  el("logout-btn")?.addEventListener("click", async () => {
    const ok = await wbConfirm({
      title: "退出登录？",
      body: "会结束当前管理页会话，需要重新输入账号密码才能继续管理。",
      confirmText: "退出登录",
    });
    if (!ok) return;
    try {
      await api("/workbench/api/logout", { method: "POST" });
    } catch {
      /* 即使请求失败也回到登录页 */
    }
    await clearDataCaches();
    location.href = "/workbench/";
  });
}

/* ══════════ 路由 ══════════ */
function hashFor(name, params) {
  const query = new URLSearchParams();
  for (const [key, value] of Object.entries(params || {})) {
    if (value) query.set(key, value);
  }
  const qs = query.toString();
  return `#${name}${qs ? `?${qs}` : ""}`;
}

function readLocation() {
  const raw = (location.hash || "#overview").replace(/^#/, "");
  const [rawName, query = ""] = raw.split("?");
  const params = {};
  new URLSearchParams(query).forEach((value, key) => {
    params[key] = value;
  });
  const name = PANEL_META[rawName] ? rawName : "overview";
  return { name, params, canonical: rawName !== name || !rawName };
}

function closePromptDrawer() {
  const drawer = el("prompt-drawer");
  const scrim = el("prompt-drawer-scrim");
  if (drawer) {
    drawer.classList.remove("show");
    drawer.setAttribute("aria-hidden", "true");
  }
  if (scrim) scrim.classList.remove("show");
}

async function renderPanel(name, params) {
  const target = PANEL_META[name] ? name : "overview";
  const meta = PANEL_META[target];

  document.querySelectorAll(".panel[data-panel]").forEach((panel) => {
    panel.hidden = panel.dataset.panel !== target;
  });
  document.querySelectorAll(".nav-item[data-panel-link]").forEach((link) => {
    link.classList.toggle("is-active", link.dataset.panelLink === target);
  });
  if (el("page-title")) el("page-title").textContent = meta.title;
  if (el("page-subtitle")) el("page-subtitle").textContent = meta.subtitle;
  document.title = `${meta.title} · 工作台管理`;

  if (target !== "prompts") closePromptDrawer();
  if (target === "prompts") setPromptTab(params.tab === "packs" ? "packs" : "library", false);
  if (target === "system" && params.card === "logs") {
    const box = el("log-box");
    if (box) box.open = true;
    el("log-card")?.scrollIntoView({ block: "start" });
  }

  window.scrollTo({ top: 0, behavior: "auto" });
  await enterPanel(target, params);
}

async function renderFromHash() {
  const { name, params, canonical } = readLocation();
  if (canonical) history.replaceState(null, "", hashFor(name, params));
  await renderPanel(name, params);
}

async function go(name, params = {}) {
  const target = PANEL_META[name] ? name : "overview";
  const hash = hashFor(target, params);
  if (location.hash !== hash) history.pushState(null, "", hash);
  await renderPanel(target, params);
}

let locationFrame = 0;
function scheduleFromLocation() {
  if (locationFrame) cancelAnimationFrame(locationFrame);
  locationFrame = requestAnimationFrame(async () => {
    locationFrame = 0;
    if (passwordChangeRequired) return;
    await renderFromHash();
  });
}

function initNavigation() {
  document.addEventListener("click", (event) => {
    const link = event.target instanceof Element ? event.target.closest("[data-panel-link]") : null;
    if (!link) return;
    event.preventDefault();
    go(link.dataset.panelLink || "overview");
  });
  window.addEventListener("popstate", scheduleFromLocation);
  window.addEventListener("hashchange", scheduleFromLocation);
}

/* ══════════ 改密门禁 ══════════ */
function setPasswordError(message) {
  const box = el("wb-pw-err");
  if (!box) return;
  box.textContent = message || "";
  box.hidden = !message;
}

function showPasswordModal() {
  passwordChangeRequired = true;
  pausePolling("请先设置新密码");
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
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ password: next }),
    });
    passwordChangeRequired = false;
    const modal = el("wb-pw-modal");
    if (modal) modal.hidden = true;
    if (newInput) newInput.value = "";
    if (confirmInput) confirmInput.value = "";
    wbNotify("新密码已设置", "ok");
    resumePolling();
    await renderFromHash();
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
          resumePolling();
          await renderFromHash();
          return;
        }
      } else if (response.status === 401) {
        setPasswordError("会话已失效，请重新登录");
        await redirectToLoginOnce();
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

/** 读取 /api/me：返回 true 表示需要改密（会弹窗并暂停拉取）。 */
async function checkAccount() {
  try {
    const response = await fetch("/workbench/api/me");
    const data = await response.json().catch(() => ({}));
    if (response.status === 401) {
      await redirectToLoginOnce();
      return true;
    }
    if (
      (data && data.password_change_required === true) ||
      (response.status === 403 && data && data.code === "password_change_required")
    ) {
      applyMe(data);
      showPasswordModal();
      return true;
    }
    if (response.ok) applyMe(data);
  } catch {
    /* 网络异常交给后续列表请求的失败提示，不要静默卡住 */
  }
  return false;
}

/* ══════════ 刷新 / 快捷操作 / 事件 ══════════ */
function initActions() {
  el("refresh-all")?.addEventListener("click", async () => {
    const button = el("refresh-all");
    await action(
      button,
      "refresh",
      "刷新中…",
      async () => {
        const failed = await refreshPanel(state.panel, true);
        if (failed) wbNotify(`有 ${failed} 项数据读取失败，已保留上一次结果`, "warn");
        else wbNotify("已刷新", "ok");
        return true;
      },
      "刷新失败",
    );
  });

  document.addEventListener("click", async (event) => {
    const button = event.target instanceof Element ? event.target.closest("[data-quick]") : null;
    if (!button) return;
    const quick = button.dataset.quick;
    if (quick === "accounts") {
      await go("accounts");
    } else if (quick === "new-prompt") {
      await go("prompts");
      emit("prompt:new");
    } else if (quick === "export-backup") {
      await go("system", { card: "backup" });
      el("backup-export")?.click();
    }
  });

  // 点击外部关闭所有「更多」菜单
  document.addEventListener("click", (event) => {
    const menu = event.target instanceof Element ? event.target.closest("details.action-menu") : null;
    for (const node of document.querySelectorAll("details.action-menu[open]")) {
      if (node !== menu) node.open = false;
    }
  });

  document.addEventListener("visibilitychange", () => {
    if (passwordChangeRequired) return;
    handleVisibilityChange();
  });
}

async function init() {
  setPasswordRequiredHandler(showPasswordModal);
  bindDialog();
  bindPasswordModal();
  initTheme();
  initSidebar();
  initLogout();
  initNavigation();
  initActions();

  initTemplates();
  initAccounts();
  initConnection();
  initSystem();
  initPrompts();
  initOverview();

  if (await checkAccount()) {
    if (document.hidden) setPollState(true);
    return;
  }
  if (document.hidden) setPollState(true);
  await renderFromHash();
}

if (document.readyState === "loading") {
  document.addEventListener("DOMContentLoaded", init);
} else {
  init();
}
