"use strict";

import { api, el, escapeHtml, JSON_HEADERS } from "../api.js";
import { action, fmtTime, markFailed, markUpdated, wbConfirm, wbNotify } from "../ui.js";
import { on, registerPanel, state } from "../store.js";
import { loadAccounts } from "./accounts.js";

const libState = {
  list: [],
  packs: [],
  kind: "all",
  theme: "all",
  query: "",
  editingId: "",
  editingCategory: "",
  tab: "library",
};

const PROMPT_THEME_LABELS = [
  "人像写真", "夏日海边", "冬日雪景", "都市夜景", "街拍日常", "室内居家",
  "校园青春", "古风国风", "二次元动漫", "赛博科幻", "自然旅拍", "职场商务",
  "复古胶片", "美食静物", "通用",
];

const CATEGORY_LABELS = {
  character: "人物",
  clothing: "服装配饰",
  pose: "姿势",
  action: "动作",
  expression: "表情",
  scene: "场景环境",
  camera: "镜头构图",
  lighting: "光线氛围",
  style: "画质风格",
};

function libThemesHtml(item) {
  const themes = Array.isArray(item.themes) ? item.themes.filter(Boolean) : [];
  if (!themes.length) {
    return item.themed === false ? '<span class="lib-themes"><span class="lib-theme pending">分类中</span></span>' : '<span class="muted">—</span>';
  }
  return `<span class="lib-themes">${themes.slice(0, 3).map((theme) => `<span class="lib-theme">${escapeHtml(theme)}</span>`).join("")}</span>`;
}

function libKindBadge(kind) {
  return kind === "negative"
    ? '<span class="badge warn">反向</span>'
    : '<span class="badge blue">正向</span>';
}

function libOwnerText(owner) {
  if (!owner) return "本机";
  if (owner.startsWith("acct:")) {
    const id = owner.slice(5);
    const account = (state.accounts || []).find((row) => row.id === id);
    return account ? escapeHtml(account.username) : `账号 ${escapeHtml(id)}`;
  }
  return escapeHtml(owner);
}

function renderPrompts() {
  const body = el("lib-body");
  const empty = el("lib-empty");
  if (!body) return;
  el("lib-count").textContent = String(libState.list.length);
  const navCount = el("nav-prompt-count");
  if (navCount) {
    navCount.textContent = String(libState.list.length);
    navCount.hidden = !libState.list.length;
  }

  const query = (libState.query || "").trim().toLowerCase();
  const list = libState.list.filter((item) => {
    if (libState.theme && libState.theme !== "all") {
      const themes = Array.isArray(item.themes) ? item.themes : [];
      if (!themes.includes(libState.theme)) return false;
    }
    if (!query) return true;
    const themes = Array.isArray(item.themes) ? item.themes.join(" ") : "";
    return `${item.label || ""} ${item.text || ""} ${item.template || ""} ${themes}`
      .toLowerCase()
      .includes(query);
  });

  if (!list.length) {
    body.innerHTML = "";
    empty.hidden = false;
    empty.textContent = libState.list.length ? "没有匹配的提示词" : "还没有提示词，点「新建提示词」加一条。";
    return;
  }
  empty.hidden = true;
  body.innerHTML = list.map((item) => `<tr>
      <td data-label="提示词">
        <span class="lib-title">${escapeHtml(item.label || "未命名")}${item.shared ? ' <span class="badge">共享</span>' : ""}${item.disabled ? ' <span class="badge warn">已禁用</span>' : ""}</span>
        <span class="lib-text" title="${escapeHtml(item.text || "")}">${escapeHtml(item.text || "")}</span>
      </td>
      <td data-label="类型">${libKindBadge(item.kind)}</td>
      <td data-label="分类">${item.category && CATEGORY_LABELS[item.category] ? escapeHtml(CATEGORY_LABELS[item.category]) : '<span class="muted">—</span>'}</td>
      <td data-label="主题">${libThemesHtml(item)}</td>
      <td data-label="归属">${libOwnerText(item.owner)}</td>
      <td data-label="更新时间" class="t-mono">${escapeHtml(fmtTime(item.updated_at || item.created_at))}</td>
      <td data-label="操作" class="actions">
        <button type="button" data-lib-edit="${escapeHtml(item.id)}">编辑</button>
        <details class="action-menu">
          <summary aria-label="提示词 ${escapeHtml(item.label || "未命名")} 的更多操作">更多</summary>
          <div class="menu">
            <button class="danger" type="button" data-lib-del="${escapeHtml(item.id)}" data-name="${escapeHtml(item.label || "")}">删除</button>
          </div>
        </details>
      </td>
    </tr>`).join("");
}

function renderPacks() {
  const body = el("pack-body");
  const empty = el("pack-empty");
  const status = el("pack-status");
  if (!body) return;
  const packs = libState.packs || [];
  if (status) status.textContent = `主题与搭配包：${packs.length} 个`;
  if (!packs.length) {
    body.innerHTML = "";
    empty.hidden = false;
    return;
  }
  empty.hidden = true;
  body.innerHTML = packs.map((pack) => {
    const slotItems = (pack.slots || []).reduce((sum, slot) => sum + ((slot.items && slot.items.length) || 0), 0);
    const extra = (pack.supplements || []).length;
    const desc = pack.description || (slotItems || extra ? `${slotItems} 条片段${extra ? ` · ${extra} 条补充` : ""}` : "-");
    return `<tr>
      <td data-label="搭配包"><span class="t-strong">${escapeHtml(pack.name)}</span>${pack.shared ? ' <span class="badge">共享</span>' : ""}</td>
      <td data-label="说明"><span class="t-sub">${escapeHtml(desc)}</span></td>
      <td data-label="工作流">${escapeHtml(pack.template || "通用")}</td>
      <td data-label="归属">${libOwnerText(pack.owner)}</td>
      <td data-label="更新时间" class="t-mono">${escapeHtml(fmtTime(pack.updated_at || pack.created_at))}</td>
      <td data-label="操作" class="actions">
        <button class="danger" type="button" data-pack-del="${escapeHtml(pack.id)}" data-name="${escapeHtml(pack.name)}">删除</button>
      </td>
    </tr>`;
  }).join("");
}

async function loadPromptPacks() {
  try {
    const data = await api("/workbench/api/prompt-packs");
    libState.packs = Array.isArray(data.packs) ? data.packs : [];
    renderPacks();
    return true;
  } catch (error) {
    const status = el("pack-status");
    if (status) status.textContent = `主题与搭配包：读取失败（${error.message}）`;
    return false;
  }
}

async function refreshThemeStatus() {
  const node = el("lib-theme-status");
  if (!node) return;
  try {
    const data = await api("/workbench/api/prompts/themes/status");
    const job = data.job || {};
    const pending = Number(data.pending || 0);
    const total = Number(data.total || 0);
    if (job.running) {
      node.textContent = `主题分类：进行中 ${job.done_groups || 0}/${job.total_groups || "?"} 组 · 待补 ${pending} 条`;
    } else if (pending > 0) {
      node.textContent = `主题分类：待补 ${pending}/${total} 条${job.error ? `（上次失败：${job.error}）` : ""}`;
    } else {
      node.textContent = `主题分类：已完成 ${total} 条`;
    }
  } catch (error) {
    node.textContent = `主题分类：读取失败${error && error.message ? `（${error.message}）` : ""}`;
  }
}

export async function loadPrompts() {
  try {
    const kind = libState.kind || "all";
    const data = await api(`/workbench/api/prompts?kind=${encodeURIComponent(kind)}`);
    libState.list = data.prompts || [];
    renderPrompts();
    markUpdated("prompts");
    refreshThemeStatus();
    if (libState.tab === "packs") loadPromptPacks();
    return true;
  } catch (error) {
    markFailed("prompts", error);
    return false;
  }
}

function libPickedKind() {
  const picked = document.querySelector('input[name="lib-kind"]:checked');
  return picked ? picked.value : "positive";
}

function libSetKind(kind) {
  const value = kind === "negative" ? "negative" : "positive";
  document.querySelectorAll('input[name="lib-kind"]').forEach((box) => {
    box.checked = box.value === value;
  });
  syncCategoryEnabled();
}

function syncCategoryEnabled() {
  const categoryEl = el("lib-category");
  if (!categoryEl) return;
  categoryEl.disabled = !libState.editingId || libPickedKind() === "negative";
}

function setLibError(message) {
  const box = el("lib-err");
  if (!box) return;
  box.textContent = message || "";
  box.hidden = !message;
}

function openDrawer() {
  const drawer = el("prompt-drawer");
  const scrim = el("prompt-drawer-scrim");
  if (!drawer) return;
  drawer.classList.add("show");
  drawer.setAttribute("aria-hidden", "false");
  if (scrim) scrim.classList.add("show");
  window.setTimeout(() => el("lib-text")?.focus(), 40);
}

function closeDrawer() {
  const drawer = el("prompt-drawer");
  const scrim = el("prompt-drawer-scrim");
  if (!drawer) return;
  drawer.classList.remove("show");
  drawer.setAttribute("aria-hidden", "true");
  if (scrim) scrim.classList.remove("show");
}

function openPromptEditor(item) {
  libState.editingId = item ? item.id : "";
  libState.editingCategory = item ? item.category || "" : "";
  el("lib-editor-title").textContent = item ? "编辑提示词" : "新建提示词";
  el("lib-text").value = item ? item.text || "" : "";
  el("lib-label").value = item ? item.label || "" : "";
  libSetKind(item ? item.kind : libState.kind === "negative" ? "negative" : "positive");
  el("lib-shared").checked = item ? Boolean(item.shared) : false;
  const categoryEl = el("lib-category");
  if (categoryEl) categoryEl.value = item && item.category ? item.category : "";
  syncCategoryEnabled();
  const disabledEl = el("lib-disabled");
  if (disabledEl) disabledEl.checked = item ? Boolean(item.disabled) : false;
  setLibError("");
  el("lib-editor-hint").textContent = item ? `正在编辑「${item.label || "未命名"}」` : "新建：填好内容点「保存」。";
  openDrawer();
}

function closePromptEditor() {
  libState.editingId = "";
  libState.editingCategory = "";
  setLibError("");
  closeDrawer();
}

async function savePrompt() {
  const text = (el("lib-text").value || "").trim();
  if (!text) {
    setLibError("提示词内容不能为空");
    el("lib-text").focus();
    return;
  }
  const body = {
    text,
    label: (el("lib-label").value || "").trim(),
    kind: libPickedKind(),
    shared: el("lib-shared").checked,
  };
  const categoryEl = el("lib-category");
  if (categoryEl && body.kind === "positive" && libState.editingId) {
    const original = libState.editingCategory || "";
    if (categoryEl.value && categoryEl.value !== original) {
      body.category = categoryEl.value;
    } else if (!categoryEl.value && original) {
      // 选择「自动分类」：显式解除手动锁定并触发重新自动分类
      body.category = "";
    }
  }
  const disabledEl = el("lib-disabled");
  if (disabledEl) body.disabled = disabledEl.checked;
  const editingId = libState.editingId;
  await action(
    el("lib-save"),
    "prompt:save",
    "保存中…",
    async () => {
      if (editingId) {
        await api(`/workbench/api/prompts/${encodeURIComponent(editingId)}`, {
          method: "PATCH",
          headers: JSON_HEADERS,
          body: JSON.stringify(body),
        });
        wbNotify("提示词已更新", "ok");
      } else {
        await api("/workbench/api/prompts", {
          method: "POST",
          headers: JSON_HEADERS,
          body: JSON.stringify(body),
        });
        wbNotify("提示词已加入库", "ok");
      }
      closePromptEditor();
      await loadPrompts();
      return true;
    },
    "保存提示词失败",
  );
}

async function deletePrompt(button, id, label) {
  const ok = await wbConfirm({
    title: `删除提示词「${label || "未命名"}」？`,
    body: "删掉后这个提示词就不能再被调用了，工作流本身不受影响。",
    danger: true,
  });
  if (!ok) return;
  await action(
    button,
    `prompt:del:${id}`,
    "删除中…",
    async () => {
      await api(`/workbench/api/prompts/${encodeURIComponent(id)}`, { method: "DELETE" });
      wbNotify("提示词已删除", "ok");
      if (libState.editingId === id) closePromptEditor();
      await loadPrompts();
      return true;
    },
    "删除提示词失败",
  );
}

async function deletePack(button, id, name) {
  const ok = await wbConfirm({
    title: `删除搭配包「${name || "未命名"}」？`,
    body: "删除后手机端抽卡 / 搭配时不再出现这个搭配包，已生成的图片不受影响。",
    danger: true,
  });
  if (!ok) return;
  await action(
    button,
    `pack:del:${id}`,
    "删除中…",
    async () => {
      await api(`/workbench/api/prompt-packs/${encodeURIComponent(id)}`, { method: "DELETE" });
      wbNotify("搭配包已删除", "ok");
      await loadPromptPacks();
      return true;
    },
    "删除搭配包失败",
  );
}

export function setPromptTab(tab, updateHash = true) {
  const value = tab === "packs" ? "packs" : "library";
  libState.tab = value;
  document.querySelectorAll("[data-prompt-tab]").forEach((button) => {
    const active = button.dataset.promptTab === value;
    button.classList.toggle("is-active", active);
    button.setAttribute("aria-selected", active ? "true" : "false");
  });
  const library = el("prompt-library-view");
  const packs = el("prompt-packs-view");
  if (library) library.hidden = value !== "library";
  if (packs) packs.hidden = value !== "packs";
  if (value === "packs") loadPromptPacks();
  if (updateHash) {
    const next = value === "packs" ? "#prompts?tab=packs" : "#prompts";
    if (location.hash !== next) history.replaceState(null, "", next);
  }
}

export function initPrompts() {
  const themeFilter = el("lib-theme-filter");
  if (themeFilter) {
    PROMPT_THEME_LABELS.forEach((label) => {
      const option = document.createElement("option");
      option.value = label;
      option.textContent = label;
      themeFilter.appendChild(option);
    });
    themeFilter.addEventListener("change", () => {
      libState.theme = themeFilter.value || "all";
      renderPrompts();
    });
  }

  const themeRun = el("lib-theme-run");
  if (themeRun) {
    themeRun.addEventListener("click", async () => {
      if (themeRun.disabled) return;
      themeRun.disabled = true;
      const original = themeRun.textContent;
      themeRun.textContent = "分类中…";
      try {
        await api("/workbench/api/prompts/themes/classify", {
          method: "POST",
          headers: JSON_HEADERS,
          body: "{}",
        });
        wbNotify("已触发后台主题分类", "ok");
        refreshThemeStatus();
        window.setTimeout(refreshThemeStatus, 1500);
        window.setTimeout(() => {
          loadPrompts();
        }, 3000);
      } catch (error) {
        wbNotify(`触发主题分类失败：${error.message || "未知错误"}`, "bad");
      } finally {
        themeRun.disabled = false;
        themeRun.textContent = original;
      }
    });
  }

  el("lib-new").addEventListener("click", () => openPromptEditor(null));
  el("lib-cancel").addEventListener("click", closePromptEditor);
  el("lib-drawer-close").addEventListener("click", closePromptEditor);
  el("prompt-drawer-scrim").addEventListener("click", closePromptEditor);
  el("lib-save").addEventListener("click", savePrompt);

  document.querySelectorAll('input[name="lib-kind"]').forEach((radio) => {
    radio.addEventListener("change", syncCategoryEnabled);
  });

  document.querySelectorAll("[data-prompt-tab]").forEach((button) => {
    button.addEventListener("click", () => setPromptTab(button.dataset.promptTab));
  });

  el("lib-filter").addEventListener("change", () => {
    libState.kind = el("lib-filter").value || "all";
    loadPrompts();
  });
  el("lib-search").addEventListener("input", () => {
    libState.query = el("lib-search").value || "";
    renderPrompts();
  });

  document.addEventListener("keydown", (event) => {
    if (event.key !== "Escape") return;
    const drawer = el("prompt-drawer");
    if (drawer && drawer.classList.contains("show") && el("wb-modal").hidden) {
      event.preventDefault();
      closePromptEditor();
    }
  });

  document.addEventListener("click", async (event) => {
    const target = event.target instanceof Element ? event.target : null;
    if (!target) return;
    const menu = target.closest("details.action-menu");
    if (menu && target.closest(".menu")) menu.open = false;

    const edit = target.closest("[data-lib-edit]");
    if (edit) {
      const item = libState.list.find((row) => row.id === edit.dataset.libEdit);
      if (item) openPromptEditor(item);
      return;
    }
    const del = target.closest("[data-lib-del]");
    if (del) {
      await deletePrompt(del, del.dataset.libDel || "", del.dataset.name || "");
      return;
    }
    const packDel = target.closest("[data-pack-del]");
    if (packDel) {
      await deletePack(packDel, packDel.dataset.packDel || "", packDel.dataset.name || "");
    }
  });

  on("accounts", () => {
    renderPrompts();
    renderPacks();
  });

  on("prompt:new", () => {
    openPromptEditor(null);
  });

  registerPanel("prompts", {
    loaders: [loadAccounts, loadPrompts],
    pollers: [{ key: "prompts", ms: 20000, run: loadPrompts }],
  });
}
