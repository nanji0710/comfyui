"use strict";

/** 格式化 / toast / 自绘确认框与输入框 / 按钮防连点。 */

import { el } from "./api.js";

export function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

export function pad2(value) {
  return String(value).padStart(2, "0");
}

export function fmtClock(date) {
  const now = date || new Date();
  return `${pad2(now.getHours())}:${pad2(now.getMinutes())}:${pad2(now.getSeconds())}`;
}

export function fmtTime(timestamp) {
  if (!timestamp) return "-";
  const date = new Date(Number(timestamp) * 1000);
  if (Number.isNaN(date.getTime())) return "-";
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())} ${pad2(date.getHours())}:${pad2(date.getMinutes())}`;
}

export function fmtBytes(bytes) {
  const value = Number(bytes);
  if (!Number.isFinite(value) || value < 0) return "-";
  if (value >= 1024 ** 3) return `${(value / 1024 ** 3).toFixed(1)} GB`;
  if (value >= 1024 ** 2) return `${(value / 1024 ** 2).toFixed(1)} MB`;
  if (value >= 1024) return `${(value / 1024).toFixed(1)} KB`;
  return `${Math.round(value)} B`;
}

export async function copyText(text) {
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

/* ───────── toast ───────── */

const TOAST_TONE = { ok: "ok", success: "ok", bad: "bad", error: "bad", err: "bad", warn: "warn", info: "info" };

export function wbNotify(text, type = "info", timeout) {
  const box = el("wb-toasts");
  if (!box) return () => {};
  const tone = TOAST_TONE[type] || "info";
  const node = document.createElement("div");
  node.className = `toast ${tone}`;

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

  const ms = timeout != null ? timeout : tone === "bad" ? 8000 : tone === "warn" ? 6000 : 4500;
  timer = window.setTimeout(remove, ms);
  return remove;
}

/* ───────── 自绘确认框 / 输入框 ───────── */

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
    okButton.className = `btn ${options.danger ? "danger" : "primary"}`;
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

export function dialogFinish(value) {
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

export function dialogSubmit() {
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

export function wbConfirm(options) {
  const config = options || {};
  return dialogOpen({
    title: config.title,
    body: config.body,
    danger: config.danger,
    confirmText: config.confirmText,
    cancelText: config.cancelText,
  }).then((value) => value === true);
}

export function wbInput(options) {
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

export function bindDialog() {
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

/* ───────── 卡片更新时间 / 读取失败标记 ───────── */

export function markUpdated(key) {
  const upd = document.querySelector(`[data-upd="${key}"]`);
  if (upd) upd.textContent = `更新于 ${fmtClock()}`;
  const err = document.querySelector(`[data-err="${key}"]`);
  if (err) {
    err.hidden = true;
    err.removeAttribute("title");
  }
}

export function markFailed(key, error) {
  const err = document.querySelector(`[data-err="${key}"]`);
  if (err) {
    err.hidden = false;
    err.title = (error && error.message) || String(error || "读取失败");
  }
}

/* ───────── 按钮 loading / 防连点 ───────── */

export const inFlight = new Set();

export async function action(button, key, label, task, failPrefix) {
  if (key && inFlight.has(key)) return false;
  if (key) inFlight.add(key);

  const wasDisabled = button ? button.disabled : false;
  const originalContent = button ? button.innerHTML : "";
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
      button.innerHTML = originalContent;
      button.disabled = wasDisabled;
    }
  }
}

/* ───────── 自动刷新状态 ───────── */

export function setPollState(paused, text) {
  const label = el("poll-state");
  if (!label) return;
  label.textContent = text || (paused ? "页面在后台，已暂停自动刷新" : "自动刷新中");
  label.classList.toggle("paused", paused);
}
