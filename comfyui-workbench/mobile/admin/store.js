"use strict";

/** 面板状态、事件总线、按面板轮询调度与刷新。 */

import { setPollState, wbNotify } from "./ui.js";

export const state = {
  panel: "overview",
  panelParams: {},
  me: null,
  accounts: [],
  templates: [],
  runs: [],
  info: null,
  remoteUrl: "",
  disk: null,
};

export const PANEL_META = {
  overview: { title: "概览", subtitle: "运行状态与最近任务" },
  templates: { title: "模板", subtitle: "已发布模板与来源工作流" },
  prompts: { title: "提示词库", subtitle: "正向 / 反向提示词、分类与主题" },
  accounts: { title: "账号", subtitle: "创建账号并设置可见工作流" },
  connection: { title: "连接与公网", subtitle: "局域网地址、Tailscale 固定地址与公网试用" },
  system: { title: "系统", subtitle: "模型与空间、磁盘清理、备份与日志" },
};

/* ───────── 轻量事件总线：面板之间解耦 ───────── */
const listeners = new Map();

export function on(event, fn) {
  if (!listeners.has(event)) listeners.set(event, new Set());
  listeners.get(event).add(fn);
  return () => listeners.get(event)?.delete(fn);
}

export function emit(event, payload) {
  const bucket = listeners.get(event);
  if (!bucket) return;
  for (const fn of bucket) {
    try {
      fn(payload);
    } catch (error) {
      console.error(`[admin] event ${event} handler failed`, error);
    }
  }
}

/* ───────── 面板注册与轮询 ───────── */
const panels = new Map();
const timers = new Map();
let pollingBlocked = false;

export function registerPanel(name, def) {
  panels.set(name, {
    loaders: Array.isArray(def.loaders) ? def.loaders : [],
    pollers: Array.isArray(def.pollers) ? def.pollers : [],
  });
}

function stopTimers() {
  for (const timer of timers.values()) window.clearInterval(timer);
  timers.clear();
}

function startTimers() {
  if (pollingBlocked || document.hidden) return;
  const def = panels.get(state.panel);
  if (!def) return;
  for (const poller of def.pollers) {
    if (timers.has(poller.key)) continue;
    timers.set(
      poller.key,
      window.setInterval(() => {
        if (pollingBlocked || document.hidden) return;
        poller.run();
      }, poller.ms),
    );
  }
}

/** 暂停自动刷新（后台标签页 / 改密弹窗期间）。 */
export function pausePolling(text) {
  pollingBlocked = true;
  stopTimers();
  setPollState(true, text);
}

/** 恢复自动刷新并重启当前面板的轮询器。 */
export function resumePolling() {
  pollingBlocked = false;
  if (document.hidden) {
    stopTimers();
    setPollState(true);
    return;
  }
  setPollState(false);
  startTimers();
}

export function isPollingBlocked() {
  return pollingBlocked;
}

/** 刷新指定面板的全部 loader；silent=true 时不弹「已刷新」toast。 */
export async function refreshPanel(name, silent) {
  const def = panels.get(name);
  if (!def) return 0;
  const results = await Promise.allSettled(def.loaders.map((fn) => Promise.resolve().then(() => fn())));
  const failed = results.filter((item) => item.status === "rejected" || (item.status === "fulfilled" && item.value === false)).length;
  if (!silent) {
    if (failed) wbNotify(`有 ${failed} 项数据读取失败，已保留上一次结果`, "warn");
    else wbNotify("已刷新", "ok");
  }
  return failed;
}

/** 进入面板：切换轮询器（切走即停），并按需拉取该面板数据。 */
export async function enterPanel(name, params) {
  const target = panels.has(name) ? name : "overview";
  state.panel = target;
  state.panelParams = params || {};
  stopTimers();
  if (!pollingBlocked && !document.hidden) {
    setPollState(false);
    startTimers();
  }
  await refreshPanel(target, true);
}

/** 页面可见性变化：隐藏即停，回来只刷新当前面板并重启其轮询。 */
export async function handleVisibilityChange() {
  if (pollingBlocked) return;
  if (document.hidden) {
    stopTimers();
    setPollState(true);
    return;
  }
  setPollState(false);
  startTimers();
  await refreshPanel(state.panel, true);
}
