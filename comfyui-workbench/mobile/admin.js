const el = (id) => document.getElementById(id);

const state = { info: null, templates: [], devices: [], remoteUrl: "", tokens: [], publicLink: "" };
let templatesSignature = "";

const REMOTE_LABEL = {
  off: "关闭",
  starting: "建立中…",
  running: "已开启",
  stopped: "已关闭",
  error: "失败",
};

async function loadRemote() {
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
    if (providerEl?.value === "tailscale" && data.tailnet_host) {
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

    if (status === "error") {
      el("remote-note").textContent = `失败：${remote.error || "未知原因"}（可以再点一次「开启」重试）`;
    } else if (running) {
      el("remote-note").textContent = `线路：${remote.provider || "-"} · 把地址和邀请令牌发给对方，之后在下面点「允许」`;
    } else if (status === "starting") {
      el("remote-note").textContent = "正在建立隧道，免费线路一般 5~15 秒…";
    } else {
      el("remote-note").textContent = "临时给朋友试用：开启后把地址和邀请令牌发给对方。";
    }
  } catch (error) {
    el("remote-badge").textContent = "读取失败";
    el("remote-badge").className = "badge bad";
    el("remote-note").textContent = error.message;
  }
}

function escapeHtml(value) {
  return String(value ?? "").replace(/[&<>"']/g, (ch) => ({
    "&": "&amp;",
    "<": "&lt;",
    ">": "&gt;",
    '"': "&quot;",
    "'": "&#39;",
  }[ch]));
}

async function api(path, options) {
  const response = await fetch(path, options);
  const data = await response.json().catch(() => ({}));
  if (!response.ok || data.ok === false) {
    throw new Error(data.error || `HTTP ${response.status}`);
  }
  return data;
}

function fmtTime(timestamp) {
  if (!timestamp) return "-";
  const date = new Date(timestamp * 1000);
  const pad = (value) => String(value).padStart(2, "0");
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

async function copyText(text) {
  try {
    await navigator.clipboard.writeText(text);
    return true;
  } catch {
    const area = document.createElement("textarea");
    area.value = text;
    document.body.appendChild(area);
    area.select();
    const ok = document.execCommand("copy");
    area.remove();
    return ok;
  }
}

async function loadInfo() {
  try {
    const data = await api("/workbench/api/info");
    state.info = data;
    const lan = data.lan_ip ? `http://${data.lan_ip}:${data.lan_port}/workbench` : `${location.origin}/workbench`;
    el("lan-url").textContent = lan;

    if (data.tailscale_ip) {
      el("ts-url").textContent = `http://${data.tailscale_ip}:${data.lan_port}/workbench`;
      el("ts-note").hidden = false;
    } else {
      el("ts-url").textContent = "未安装 / 未登录 Tailscale";
    }
    el("token-note").textContent = data.token_enabled
      ? "已开启访问口令（口令在 ComfyUI/user/workbench/config.json 的 token 字段）"
      : "⚠ 未设置访问口令，公网暴露时任何拿到地址的人都能用你的显卡";
  } catch (error) {
    el("lan-url").textContent = `读取失败：${error.message}`;
  }
}

function fmtBytes(bytes) {
  if (!bytes) return "-";
  const gb = bytes / 1024 / 1024 / 1024;
  return gb >= 1 ? `${gb.toFixed(1)} GB` : `${Math.round(bytes / 1024 / 1024)} MB`;
}

const RUN_STATUS = {
  done: "完成",
  running: "生成中",
  queued: "排队",
  partial: "部分完成",
  cancelled: "已取消",
  timeout: "超时",
  error: "失败",
};

async function loadStatus() {
  try {
    const data = await api("/workbench/api/status");
    const queue = data.queue || {};
    const system = data.system || {};
    const disk = data.disk || {};
    const running = queue.running || 0;
    const pending = queue.pending || 0;

    const badge = el("status-badge");
    badge.textContent = running ? `生成中 ${running}` : pending ? `排队 ${pending}` : "空闲";
    badge.className = `badge${running ? " ok" : ""}`;

    el("status-queue").textContent = `运行 ${running} · 排队 ${pending}`;

    const load = data.load || {};
    const gpu = load.gpu || {};
    el("status-gpu").textContent =
      gpu.util != null
        ? `${gpu.util}%${gpu.temp != null ? ` · ${gpu.temp}°C` : ""}${gpu.name ? ` · ${gpu.name}` : ""}`
        : "读取不到（需要 nvidia-smi）";
    el("status-cpu").textContent = load.cpu != null ? `${Math.round(load.cpu)}%` : "-";

    if (system.vram_total) {
      const used = Math.max(0, system.vram_total - (system.vram_free || 0));
      el("status-vram").textContent = `${fmtBytes(used)} / ${fmtBytes(system.vram_total)}`;
    } else {
      el("status-vram").textContent = "-";
    }
    if (system.ram_total) {
      const used = Math.max(0, system.ram_total - (system.ram_free || 0));
      el("status-ram").textContent = `${fmtBytes(used)} / ${fmtBytes(system.ram_total)}`;
    } else {
      el("status-ram").textContent = "-";
    }
    el("status-disk").textContent = disk.total
      ? `剩余 ${fmtBytes(disk.free)} / ${fmtBytes(disk.total)}`
      : "-";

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
      [system.comfyui_version ? `ComfyUI ${system.comfyui_version}` : "", system.device]
        .filter(Boolean)
        .join(" · ") || "-";
  } catch (error) {
    const badge = el("status-badge");
    badge.textContent = `读取失败：${error.message}`;
    badge.className = "badge bad";
  }
}

async function loadRuns() {
  try {
    const data = await api("/workbench/api/runs?limit=15");
    const runs = data.runs || [];
    el("run-count").textContent = runs.length;
    const body = el("run-body");
    const empty = el("run-empty");
    if (!runs.length) {
      body.innerHTML = "";
      empty.hidden = false;
      return;
    }
    empty.hidden = true;
    body.innerHTML = runs.map((run) => {
      const ok = run.status === "done";
      const bad = run.status === "error" || run.status === "timeout";
      const label = RUN_STATUS[run.status] || run.status;
      const duration = run.duration != null ? `${run.duration}s` : "-";
      return `<tr>
        <td data-label="时间">${escapeHtml(fmtTime(run.created_at))}</td>
        <td data-label="模板">${escapeHtml(run.template_name || "-")}</td>
        <td data-label="状态"><span class="badge${ok ? " ok" : bad ? " bad" : ""}">${escapeHtml(label)}</span></td>
        <td data-label="耗时">${escapeHtml(duration)}</td>
        <td data-label="备注" class="err">${escapeHtml(run.error || "")}</td>
      </tr>`;
    }).join("");
  } catch {
    el("run-count").textContent = "!";
  }
}

async function loadModels() {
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
  } catch (error) {
    el("model-badge").textContent = "读取失败";
    el("model-badge").className = "badge bad";
    el("model-space").textContent = error.message;
  }
}

let devicesSignature = "";
const openPerms = new Set();

function devicesSignatureOf(devices) {
  return JSON.stringify(devices.map((item) => [item.id, item.name, item.status, item.admin, item.templates, item.created_at]));
}

function permCell(device) {
  const admin = !!device.admin;
  // 后端还没重启时没有这两个字段，按「全部」显示，别把整张表搞崩
  const listed = Array.isArray(device.templates) ? device.templates : null;
  const all = listed === null;
  const count = all ? state.templates.length : listed.length;
  const summary = admin ? "全部（管理员）" : all ? "全部工作流" : count ? `${count} 个工作流` : "无";
  const boxes = state.templates.map((template) => {
    const checked = all || listed.includes(template.id);
    return `<label><input type="checkbox" data-dev-tpl="${device.id}" value="${template.id}"${checked ? " checked" : ""}${admin ? " disabled" : ""} /> ${escapeHtml(template.name)}</label>`;
  }).join("");
  return `<label class="chk"><input type="checkbox" data-dev-admin="${device.id}"${admin ? " checked" : ""} /> 管理员</label>
      <details class="perm" data-perm="${device.id}"${openPerms.has(device.id) ? " open" : ""}>
        <summary>可见工作流：${escapeHtml(summary)}</summary>
        <div class="perm-list">
          <label class="all"><input type="checkbox" data-dev-all="${device.id}"${all && !admin ? " checked" : ""}${admin ? " disabled" : ""} /> 全部（新发布的自动可见）</label>
          ${boxes || '<span class="note">还没有发布任何模板</span>'}
        </div>
      </details>`;
}

function renderDevices(devices) {
  el("dev-count").textContent = devices.filter((item) => item.status === "pending").length;
  const body = el("dev-body");
  const empty = el("dev-empty");
  if (!devices.length) {
    body.innerHTML = "";
    empty.hidden = false;
    return;
  }
  empty.hidden = true;
  body.innerHTML = devices.map((device) => {
    const statusText = device.status === "approved" ? "已授权" : "待确认";
    const actions = device.status === "approved"
      ? `<button class="danger" data-revoke="${device.id}">撤销</button>`
      : `<button class="primary" data-approve="${device.id}">允许</button>
         <button data-reject="${device.id}">拒绝</button>`;
    return `
      <tr>
        <td data-label="设备">${escapeHtml(device.name)}${device.addr ? `<span class="dev-addr">${escapeHtml(device.addr)}</span>` : ""}${device.invite ? `<span class="dev-addr">🔑 ${escapeHtml(device.invite)}</span>` : ""}</td>
        <td data-label="状态"><span class="badge ${device.status === "approved" ? "ok" : ""}">${statusText}</span></td>
        <td data-label="权限" class="perm-cell">${permCell(device)}</td>
        <td data-label="首次请求">${fmtTime(device.created_at)}</td>
        <td class="actions">${actions}</td>
      </tr>`;
  }).join("");
}

async function saveDevice(id, patch) {
  const device = state.devices.find((item) => item.id === id);
  try {
    const data = await api(`/workbench/api/devices/${encodeURIComponent(id)}`, {
      method: "PATCH",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(patch),
    });
    if (device && data.device) Object.assign(device, data.device);
  } catch (error) {
    alert(`保存权限失败：${error.message}`);
  }
  devicesSignature = devicesSignatureOf(state.devices);
  renderDevices(state.devices);
}

async function loadDevices(force = false) {
  try {
    const data = await api("/workbench/api/devices");
    const devices = data.devices || [];
    state.devices = devices;
    const signature = devicesSignatureOf(devices);
    if (!force && signature === devicesSignature) return;
    devicesSignature = signature;
    renderDevices(devices);
  } catch (error) {
    el("dev-empty").hidden = false;
    el("dev-empty").textContent = `读取失败：${error.message}`;
  }
}

function inviteText(item) {
  const link = item.link ? `${item.link.replace(/\/$/, "")}/workbench` : "（链接已失效，重新开启公网后再建一个令牌）";
  const bits = [];
  if (item.quota != null) bits.push(`最多 ${item.quota} 张`);
  if (item.expires_at) bits.push(`${fmtTime(item.expires_at)} 前有效`);
  const extra = bits.length ? `\n额度：${bits.join("，")}` : "";
  return `ComfyUI 工作台（临时试用）\n地址：${link}\n邀请令牌：${item.token}${extra}\n打开后输入这个令牌，我在电脑上点「允许」后你就能用。`;
}

function toLocalInput(timestamp) {
  if (!timestamp) return "";
  const date = new Date(timestamp * 1000);
  const pad = (value) => String(value).padStart(2, "0");
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

let editingTokenId = "";

function openTokenEdit(id) {
  const item = state.tokens.find((token) => token.id === id);
  if (!item) return;
  editingTokenId = id;
  el("tok-edit-expires").value = toLocalInput(item.expires_at);
  el("tok-edit-images").value = item.quota == null ? "" : String(item.quota);
  el("tok-edit").hidden = false;
}

function closeTokenEdit() {
  editingTokenId = "";
  el("tok-edit").hidden = true;
}

async function loadTokens() {
  try {
    const data = await api("/workbench/api/tokens");
    const tokens = data.tokens || [];
    const current = data.link || "";
    state.tokens = tokens;
    state.publicLink = current;

    el("tok-link").textContent = current ? current.replace(/^https?:\/\//, "") : "未开启（先在「公网试用」里点开启）";
    el("tok-add").disabled = !current;
    el("tok-new").disabled = !current;
    el("tok-label").disabled = !current;
    el("tok-expires").disabled = !current;
    el("tok-images").disabled = !current;
    el("tok-clear").disabled = !current;
    el("tok-count").textContent = tokens.length;

    const body = el("tok-body");
    const empty = el("tok-empty");
    if (!tokens.length) {
      body.innerHTML = "";
      empty.hidden = false;
      return;
    }
    empty.hidden = true;
    const currentHost = (current || "").replace(/^https?:\/\//, "").replace(/\/$/, "");
    body.innerHTML = tokens.map((item) => {
      let status;
      if (item.expired) {
        status = { text: "已过期", cls: "bad" };
      } else if (item.device_id) {
        status = { text: `已绑定 ${escapeHtml(item.device_name || item.device_id)}`, cls: "ok" };
      } else if (!current) {
        status = { text: "待用（公网未开）", cls: "" };
      } else if (!item.active) {
        status = { text: "失效（链接变了）", cls: "bad" };
      } else if (item.exhausted) {
        status = { text: "已用完", cls: "bad" };
      } else {
        status = { text: "未使用", cls: "" };
      }
      const quota = item.quota == null ? "不限张数" : `${item.used || 0} / ${item.quota} 张`;
      const expiry = item.expires_at ? `${fmtTime(item.expires_at)} 到期` : "永久有效";
      return `<tr>
        <td data-label="令牌"><span class="tok">${escapeHtml(item.token)}</span>${item.link_host && item.link_host !== currentHost ? `<span class="dev-addr">${escapeHtml(item.link_host)}</span>` : ""}</td>
        <td data-label="备注">${escapeHtml(item.label || "-")}</td>
        <td data-label="状态"><span class="badge ${status.cls}">${status.text}</span></td>
        <td data-label="额度">${escapeHtml(quota)}<span class="dev-addr">${escapeHtml(expiry)}</span></td>
        <td data-label="最近使用">${fmtTime(item.last_used)}</td>
        <td class="actions">
          <button data-tok-invite="${item.id}">复制邀请</button>
          <button data-tok-limit="${item.id}">改限额</button>
          ${item.used ? `<button data-tok-usage="${item.id}">清零</button>` : ""}
          ${item.device_id ? `<button data-tok-reset="${item.id}">重置</button>` : ""}
          <button class="danger" data-tok-del="${item.id}" data-tok-name="${escapeHtml(item.token)}">删除</button>
        </td>
      </tr>`;
    }).join("");
  } catch (error) {
    el("tok-empty").hidden = false;
    el("tok-empty").textContent = `读取失败：${error.message}`;
  }
}

document.addEventListener("toggle", (event) => {
  const id = event.target?.dataset?.perm;
  if (!id) return;
  if (event.target.open) openPerms.add(id);
  else openPerms.delete(id);
}, true);

document.addEventListener("change", async (event) => {
  const target = event.target;

  const adminId = target.dataset?.devAdmin;
  if (adminId) {
    await saveDevice(adminId, { admin: target.checked });
    return;
  }

  const allId = target.dataset?.devAll;
  if (allId) {
    await saveDevice(allId, { templates: target.checked ? null : [] });
    return;
  }

  const devId = target.dataset?.devTpl;
  if (devId) {
    const boxes = [...document.querySelectorAll(`[data-dev-tpl="${devId}"]`)];
    const picked = boxes.filter((box) => box.checked).map((box) => box.value);
    await saveDevice(devId, { templates: picked.length === boxes.length ? null : picked });
  }
});

async function loadTemplates() {
  try {
    const data = await api("/workbench/api/templates");
    const templates = data.templates || [];
    state.templates = templates;
    const signature = JSON.stringify(templates.map((item) => [item.id, item.name, item.param_count, item.updated_at]));
    if (signature === templatesSignature) return;
    templatesSignature = signature;
    el("tpl-count").textContent = templates.length;
    const body = el("tpl-body");
    const empty = el("tpl-empty");

    if (!templates.length) {
      body.innerHTML = "";
      empty.hidden = false;
    } else {
      empty.hidden = true;
      body.innerHTML = templates.map((template) => `
      <tr>
        <td data-label="模板名">${escapeHtml(template.name)}</td>
        <td data-label="参数">${template.param_count}</td>
        <td data-label="更新时间">${fmtTime(template.updated_at)}</td>
        <td class="actions">
          <button data-detail="${template.id}">详情</button>
          <button data-rename="${template.id}" data-name="${escapeHtml(template.name)}">重命名</button>
          <button class="danger" data-del="${template.id}" data-name="${escapeHtml(template.name)}">删除</button>
        </td>
      </tr>`).join("");
    }
    // 模板增删会改变「可见工作流」的选项，设备表跟着重画
    if (state.devices.length) renderDevices(state.devices);
  } catch (error) {
    el("tpl-empty").hidden = false;
    el("tpl-empty").textContent = `读取失败：${error.message}`;
  }
}

async function toggleTemplateDetail(id) {
  const existing = document.querySelector(`tr.detail[data-for="${id}"]`);
  if (existing) {
    existing.remove();
    return;
  }
  const row = document.querySelector(`[data-detail="${id}"]`)?.closest("tr");
  if (!row) return;
  try {
    const data = await api(`/workbench/api/templates/${id}`);
    const tpl = data.template || data;
    const params = tpl.manifest?.params || [];
    const items = params
      .map(
        (param) =>
          `<li>${escapeHtml(param.label || param.key || "")}<span class="mono">${escapeHtml(param.key || "")}</span></li>`,
      )
      .join("");
    const detail = document.createElement("tr");
    detail.className = "detail";
    detail.dataset.for = id;
    detail.innerHTML = `<td colspan="4">
        <div class="note">来源：${escapeHtml(tpl.source || "-")}</div>
        <div class="note">暴露给手机的 ${params.length} 个参数：</div>
        <ol class="params">${items || "<li>（无）</li>"}</ol>
      </td>`;
    row.after(detail);
  } catch (error) {
    alert(`读取详情失败：${error.message}`);
  }
}

document.addEventListener("click", async (event) => {
  const target = event.target;

  const detailId = target.dataset?.detail;
  if (detailId) {
    await toggleTemplateDetail(detailId);
    return;
  }

  const copyId = target.dataset?.copy;
  if (copyId) {
    const text = el(copyId).textContent;
    if (!text || text === "未连接") return;
    const ok = await copyText(text);
    const original = target.textContent;
    target.textContent = ok ? "已复制" : "复制失败";
    setTimeout(() => (target.textContent = original), 1200);
    return;
  }

  const openId = target.dataset?.open;
  if (openId) {
    const text = el(openId).textContent;
    if (!text || text === "未连接") return;
    window.open(text, "_blank");
    return;
  }

  const approveId = target.dataset?.approve;
  if (approveId) {
    const device = state.devices.find((item) => item.id === approveId);
    if (device && !device.admin && Array.isArray(device.templates) && device.templates.length === 0) {
      if (!window.confirm("这台设备还没有勾选任何工作流，允许后它只能看到空页面。仍然允许？")) return;
    }
    try {
      await api(`/workbench/api/devices/${approveId}/approve`, { method: "POST" });
    } catch (error) {
      alert(`允许失败：${error.message}`);
    }
    await loadDevices();
    return;
  }

  const rejectId = target.dataset?.reject;
  if (rejectId) {
    try {
      await api(`/workbench/api/devices/${rejectId}/reject`, { method: "POST" });
    } catch (error) {
      alert(`拒绝失败：${error.message}`);
    }
    await loadDevices();
    return;
  }

  const revokeId = target.dataset?.revoke;
  if (revokeId) {
    if (!window.confirm("撤销后这台设备需要重新确认，继续？")) return;
    try {
      await api(`/workbench/api/devices/${revokeId}`, { method: "DELETE" });
    } catch (error) {
      alert(`撤销失败：${error.message}`);
    }
    await loadDevices();
    await loadTokens();
    return;
  }

  const tokenInvite = target.dataset?.tokInvite;
  if (tokenInvite) {
    const item = state.tokens.find((token) => token.id === tokenInvite);
    if (item) {
      const ok = await copyText(inviteText(item));
      const original = target.textContent;
      target.textContent = ok ? "已复制" : "复制失败";
      setTimeout(() => (target.textContent = original), 1200);
    }
    return;
  }

  const tokenLimit = target.dataset?.tokLimit;
  if (tokenLimit) {
    openTokenEdit(tokenLimit);
    return;
  }

  const tokenUsage = target.dataset?.tokUsage;
  if (tokenUsage) {
    if (!window.confirm("把这台设备的已用张数清零？")) return;
    try {
      await api(`/workbench/api/tokens/${tokenUsage}/clear-usage`, { method: "POST" });
    } catch (error) {
      alert(`清零失败：${error.message}`);
    }
    await loadTokens();
    return;
  }

  const tokenReset = target.dataset?.tokReset;
  if (tokenReset) {
    if (!window.confirm("重置后这个令牌可以再绑一台新设备（当前那台不受影响），继续？")) return;
    try {
      await api(`/workbench/api/tokens/${tokenReset}/reset`, { method: "POST" });
    } catch (error) {
      alert(`重置失败：${error.message}`);
    }
    await loadTokens();
    await loadDevices(true);
    return;
  }

  const tokenDelete = target.dataset?.tokDel;
  if (tokenDelete) {
    const name = target.dataset.tokName || "";
    if (
      !window.confirm(
        `删除令牌「${name}」？\n\n通过这个令牌进来的设备（包括被「重置」解绑过的那台）都会被撤销授权，对方立刻不能访问。\n如果只是想换设备用，请点「重置」。`,
      )
    ) {
      return;
    }
    try {
      await api(`/workbench/api/tokens/${tokenDelete}`, { method: "DELETE" });
    } catch (error) {
      alert(`删除失败：${error.message}`);
    }
    await loadTokens();
    await loadDevices(true);
    return;
  }

  const renameId = target.dataset?.rename;
  if (renameId) {
    const current = target.dataset.name || "";
    const name = window.prompt("新的模板名", current);
    if (!name || name === current) return;
    try {
      await api(`/workbench/api/templates/${renameId}`, {
        method: "PATCH",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ name }),
      });
      await loadTemplates();
    } catch (error) {
      alert(`重命名失败：${error.message}`);
    }
    return;
  }

  const deleteId = target.dataset?.del;
  if (deleteId) {
    const name = target.dataset.name || "";
    if (!window.confirm(`删除模板「${name}」？手机端将不再显示它。`)) return;
    try {
      await api(`/workbench/api/templates/${deleteId}`, { method: "DELETE" });
      await loadTemplates();
    } catch (error) {
      alert(`删除失败：${error.message}`);
    }
  }
});

loadInfo();
loadStatus();
loadRuns();
loadModels();
loadRemote();
loadTokens();
loadTemplates().then(() => loadDevices(true));
setInterval(loadStatus, 3000);
setInterval(loadRuns, 8000);
setInterval(loadModels, 30000);
setInterval(loadTemplates, 30000);
setInterval(loadRemote, 5000);
setInterval(loadTokens, 15000);
setInterval(() => loadDevices(), 5000);

async function addToken() {
  const token = el("tok-new").value.trim();
  if (!token) {
    el("tok-new").focus();
    return;
  }
  el("tok-add").disabled = true;
  el("tok-err").textContent = "";
  try {
    await api("/workbench/api/tokens", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        token,
        label: el("tok-label").value.trim(),
        expires_at: el("tok-expires").value,
        images: el("tok-images").value.trim(),
      }),
    });
    el("tok-new").value = "";
    el("tok-label").value = "";
    el("tok-expires").value = "";
    el("tok-images").value = "";
    await loadTokens();
  } catch (error) {
    el("tok-err").textContent = `添加失败：${error.message}`;
  } finally {
    el("tok-add").disabled = !state.publicLink;
  }
}

el("tok-add").addEventListener("click", addToken);
el("tok-new").addEventListener("keydown", (event) => {
  if (event.key === "Enter") addToken();
});
el("tok-label").addEventListener("keydown", (event) => {
  if (event.key === "Enter") addToken();
});

el("tok-edit-cancel").addEventListener("click", closeTokenEdit);
el("tok-edit").addEventListener("click", (event) => {
  if (event.target === el("tok-edit")) closeTokenEdit();
});
el("tok-edit-save").addEventListener("click", async () => {
  if (!editingTokenId) return;
  try {
    await api(`/workbench/api/tokens/${editingTokenId}`, {
      method: "PATCH",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        expires_at: el("tok-edit-expires").value,
        images: el("tok-edit-images").value,
      }),
    });
    closeTokenEdit();
    await loadTokens();
  } catch (error) {
    alert(`改限额失败：${error.message}`);
  }
});

el("remote-start").addEventListener("click", async () => {
  el("remote-start").disabled = true;
  el("remote-note").textContent = "正在建立隧道…";
  try {
    await api("/workbench/api/remote/start", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ provider: el("remote-provider").value }),
    });
  } catch (error) {
    el("remote-note").textContent = `开启失败：${error.message}`;
  }
  await loadRemote();
  await loadTokens();
});

el("remote-stop").addEventListener("click", async () => {
  try {
    await api("/workbench/api/remote/stop", { method: "POST" });
  } catch (error) {
    alert(`关闭失败：${error.message}`);
  }
  await loadRemote();
  await loadTokens();
});

el("tok-clear").addEventListener("click", async () => {
  const stale = (state.tokens || []).filter((item) => !item.active && !item.device_id);
  if (!stale.length) {
    alert("没有失效的令牌");
    return;
  }
  if (!window.confirm(`清空 ${stale.length} 个失效令牌？`)) return;
  for (const item of stale) {
    await api(`/workbench/api/tokens/${item.id}`, { method: "DELETE" }).catch(() => {});
  }
  await loadTokens();
});

el("remote-copy").addEventListener("click", async () => {
  if (!state.remoteUrl) return;
  const ok = await copyText(state.remoteUrl);
  el("remote-copy").textContent = ok ? "已复制" : "复制失败";
  setTimeout(() => (el("remote-copy").textContent = "复制"), 1200);
});

el("remote-open").addEventListener("click", () => {
  if (state.remoteUrl) window.open(state.remoteUrl, "_blank");
});

el("backup-export").addEventListener("click", () => {
  window.location.href = "/workbench/api/backup";
});
el("backup-import-btn").addEventListener("click", () => el("backup-import").click());
el("backup-import").addEventListener("change", async (event) => {
  const file = event.target.files?.[0];
  if (!file) return;
  try {
    const payload = JSON.parse(await file.text());
    const result = await api("/workbench/api/backup", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(payload),
    });
    el("backup-note").textContent = `已恢复 ${result.restored} 个模板${
      result.skipped ? `，跳过 ${result.skipped} 个` : ""
    }`;
    await loadTemplates();
  } catch (error) {
    el("backup-note").textContent = `导入失败：${error.message}`;
  } finally {
    event.target.value = "";
  }
});
