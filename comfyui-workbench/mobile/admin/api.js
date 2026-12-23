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

export function redirectToLoginOnce() {
  if (!navigator.onLine || window.__wbKicked) return;
  window.__wbKicked = true;
  if (window.caches) {
    caches
      .keys()
      .then((keys) => keys.filter((key) => key.startsWith("workbench-data-")).forEach((key) => caches.delete(key)))
      .catch(() => {});
  }
  location.href = "/workbench/";
}

export async function api(path, options) {
  const response = await fetch(path, options);
  const data = await response.json().catch(() => ({}));
  if (response.status === 401) redirectToLoginOnce();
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
