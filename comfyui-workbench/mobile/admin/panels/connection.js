"use strict";

import { api, el, JSON_HEADERS } from "../api.js";
import { action, copyText, markFailed, markUpdated, wbNotify } from "../ui.js";
import { registerPanel, state } from "../store.js";

const REMOTE_LABEL = {
  off: "关闭",
  starting: "建立中…",
  running: "已开启",
  stopped: "已关闭",
  error: "失败",
};

const NOTE_OFF =
  "开启后把公网地址 + 账号密码发给对方（账号在「账号」面板里建），对方打开后登录就能用；管理权限只看账号角色，公网和局域网/Tailscale 一致。";

export async function loadInfo() {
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
    if (!state.info) el("lan-url").textContent = "读取失败，点右上角「刷新当前页」重试";
    return false;
  }
}

export async function loadRemote() {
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
    if (providerEl) providerEl.disabled = status === "starting";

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

export function initConnection() {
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

  document.addEventListener("click", async (event) => {
    const button = event.target instanceof Element ? event.target.closest("button") : null;
    if (!button) return;
    const data = button.dataset;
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
    }
  });

  registerPanel("connection", {
    loaders: [loadInfo, loadRemote],
    pollers: [
      { key: "remote", ms: 5000, run: loadRemote },
      { key: "info", ms: 30000, run: loadInfo },
    ],
  });
}
