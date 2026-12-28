"use strict";

/** 基础 DOM / 请求封装。 */

export const el = (id) => document.getElementById(id);
export const JSON_HEADERS = { "Content-Type": "application/json" };

const hooks = { passwordRequired: null };

/** 由 main.js 注入：接口返回「必须先改密码」时打开改密弹窗。 */
export function setPasswordRequiredHandler(handler) {
  hooks.passwordRequired = typeof handler === "function" ? handler : null;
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

export function makeApiError(response, data) {
  const error = new Error((data && data.error) || `HTTP ${response.status}`);
  error.status = response ? response.status : 0;
  error.code = (data && data.code) || "";
  return error;
}

export const CACHE_SCOPE_KEY = "wb_cache_scope";

export async function clearDataCaches() {
  try {
    localStorage.removeItem(CACHE_SCOPE_KEY);
  } catch {
    /* ignore */
  }
  if (!window.caches) return;
  try {
    const keys = await caches.keys();
    await Promise.all(keys.filter((key) => key.startsWith("workbench-data-")).map((key) => caches.delete(key)));
  } catch {
    /* ignore */
  }
}

/** 管理页不写离线 API 缓存；/api/me 账号变化时清掉旧账号的离线缓存并更新作用域。 */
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
      /* ignore */
    }
  }
}

export async function redirectToLoginOnce() {
  if (!navigator.onLine || window.__wbKicked) return;
  window.__wbKicked = true;
  await clearDataCaches();
  location.href = "/workbench/";
}

export async function api(path, options) {
  const response = await fetch(path, options);
  const data = await response.json().catch(() => ({}));
  if (response.status === 401) await redirectToLoginOnce();
  if (
    (data && data.code === "password_change_required") ||
    (data && data.password_change_required === true) ||
    (response.status === 403 && data && data.error === "请先设置新密码")
  ) {
    if (hooks.passwordRequired) hooks.passwordRequired();
  }
  if (!response.ok || data.ok === false) {
    throw makeApiError(response, data);
  }
  return data;
}
