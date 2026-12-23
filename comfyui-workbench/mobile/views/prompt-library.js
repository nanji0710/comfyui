import { autoGrow, escapeHtml, request, state, toast } from "./core.js";

export function closePromptLibrary() {
  const modal = document.getElementById("lib-modal");
  if (modal) modal.remove();
}

/* 提示词库分正向 / 反向：按字段标签或连接名判断，认不出来的按正向处理 */
export function promptKindOf(param) {
  const text = `${param?.label || ""} ${param?.input || ""} ${param?.key || ""}`.toLowerCase();
  return /反向|negative|反相/.test(text) ? "negative" : "positive";
}

export const PROMPT_THEME_LABELS = [
  "人像写真", "夏日海边", "冬日雪景", "都市夜景", "街拍日常", "室内居家",
  "校园青春", "古风国风", "二次元动漫", "赛博科幻", "自然旅拍", "职场商务",
  "复古胶片", "美食静物", "通用",
];

export function promptThemesOf(prompt) {
  return Array.isArray(prompt?.themes) ? prompt.themes.filter(Boolean) : [];
}

export async function fetchPrompts(kind) {
  try {
    const query = kind && kind !== "all" ? `?kind=${encodeURIComponent(kind)}` : "";
    const data = await request(`/workbench/api/prompts${query}`);
    return data.prompts || [];
  } catch {
    return [];
  }
}

export async function openPromptLibrary(param, textarea) {
  closePromptLibrary();

  const fieldKind = promptKindOf(param);
  let kindFilter = fieldKind;
  let themeFilter = "all";

  const modal = document.createElement("div");
  modal.id = "lib-modal";
  modal.className = "lib-modal";
  modal.innerHTML = `
    <div class="lib-panel">
      <div class="lib-head">
        <h2>提示词库</h2>
        <button class="mini-btn" data-lib-close>✕</button>
      </div>
      <div class="lib-filter-row">
        <button class="lib-seg${fieldKind === "positive" ? " on" : ""}" type="button" data-lib-kind="positive">正向</button>
        <button class="lib-seg${fieldKind === "negative" ? " on" : ""}" type="button" data-lib-kind="negative">反向</button>
        <button class="lib-seg" type="button" data-lib-kind="all">全部</button>
      </div>
      <div class="lib-theme-row" id="lib-theme-row"></div>
      <div class="lib-search-row">
        <input id="lib-search" type="search" placeholder="搜索名字、内容或主题…" autocomplete="off" />
      </div>
      <div class="lib-list" id="lib-list"><div class="lib-empty">加载中…</div></div>
      <div class="lib-actions">
        <select id="lib-mode" class="lib-mode" aria-label="插入方式">
          <option value="replace">替换</option>
          <option value="append">追加</option>
        </select>
        <button id="lib-save">保存当前内容</button>
        <button class="primary" id="lib-cancel">关闭</button>
      </div>
    </div>`;
  document.body.appendChild(modal);

  const list = modal.querySelector("#lib-list");
  const searchEl = modal.querySelector("#lib-search");
  const themeRow = modal.querySelector("#lib-theme-row");
  let cache = [];

  const renderThemeRow = () => {
    themeRow.innerHTML = [
      `<button class="lib-theme-chip${themeFilter === "all" ? " on" : ""}" type="button" data-lib-theme="all">全部主题</button>`,
      ...PROMPT_THEME_LABELS.map((label) =>
        `<button class="lib-theme-chip${themeFilter === label ? " on" : ""}" type="button" data-lib-theme="${escapeHtml(label)}">${escapeHtml(label)}</button>`,
      ),
    ].join("");
  };
  renderThemeRow();

  const render = () => {
    const query = (searchEl.value || "").trim().toLowerCase();
    const prompts = cache.filter((item) => {
      if (item.disabled) return false;
      const themes = promptThemesOf(item);
      if (themeFilter !== "all" && !themes.includes(themeFilter)) return false;
      if (!query) return true;
      return `${item.label || ""} ${item.text || ""} ${item.template || ""} ${themes.join(" ")}`
        .toLowerCase()
        .includes(query);
    });

    if (!prompts.length) {
      const placeholder = cache.length
        ? "没有匹配的提示词"
        : kindFilter === "all"
          ? "还没有保存的提示词<br />写一段内容后点「保存当前内容」"
          : "这个类型还没有提示词<br />写一段内容后点「保存当前内容」";
      list.innerHTML = `<div class="lib-empty">${placeholder}</div>`;
      return;
    }

    // 按模板分组，找起来快
    const groups = new Map();
    for (const prompt of prompts) {
      const group = prompt.template || "未分组";
      if (!groups.has(group)) groups.set(group, []);
      groups.get(group).push(prompt);
    }
    let html = "";
    for (const [group, items] of groups) {
      html += `<div class="lib-group">${escapeHtml(group)}</div>`;
      html += items.map((prompt) => {
        const kind = prompt.kind === "negative" ? "negative" : "positive";
        const deletable = prompt.can_manage !== false;
        const themes = promptThemesOf(prompt);
        const themeHtml = themes.length
          ? `<div class="lib-themes">${themes.map((theme) => `<span class="lib-theme">${escapeHtml(theme)}</span>`).join("")}</div>`
          : prompt.themed === false
            ? '<div class="lib-themes"><span class="lib-theme pending">分类中</span></div>'
            : "";
        return `
      <div class="lib-item" data-pick="${escapeHtml(prompt.id)}">
        ${deletable ? `<button class="lib-del" data-del="${escapeHtml(prompt.id)}" title="删除">✕</button>` : ""}
        <div class="t">
          <span class="lib-kind ${kind}">${kind === "negative" ? "反向" : "正向"}</span>
          <span class="lib-label">${escapeHtml(prompt.label || "未命名")}</span>
          ${prompt.shared ? '<span class="lib-shared">共享</span>' : ""}
        </div>
        <div class="x">${escapeHtml(prompt.text)}</div>
        ${themeHtml}
      </div>`;
      }).join("");
    }
    list.innerHTML = html;
  };

  const reload = async () => {
    cache = await fetchPrompts(kindFilter);
    render();
  };

  await reload();
  searchEl.addEventListener("input", render);

  modal.addEventListener("click", async (event) => {
    if (
      event.target === modal
      || event.target.closest("[data-lib-close]")
      || event.target.id === "lib-cancel"
    ) {
      closePromptLibrary();
      return;
    }

    const seg = event.target.closest("[data-lib-kind]");
    if (seg) {
      const next = seg.dataset.libKind || "all";
      if (next !== kindFilter) {
        kindFilter = next;
        modal.querySelectorAll("[data-lib-kind]").forEach((node) => {
          node.classList.toggle("on", node === seg);
        });
        await reload();
      }
      return;
    }

    const themeBtn = event.target.closest("[data-lib-theme]");
    if (themeBtn) {
      themeFilter = themeBtn.dataset.libTheme || "all";
      renderThemeRow();
      render();
      return;
    }

    const del = event.target.closest("[data-del]");
    if (del) {
      try {
        await request(`/workbench/api/prompts/${del.dataset.del}`, { method: "DELETE" });
        await reload();
        toast("已删除提示词");
      } catch (error) {
        toast(`删除失败：${error.message}`, true);
      }
      return;
    }

    const pick = event.target.closest("[data-pick]");
    if (pick) {
      const found = cache.find((item) => item.id === pick.dataset.pick);
      if (found) {
        const modeEl = modal.querySelector("#lib-mode");
        const mode = modeEl ? modeEl.value : "replace";
        const current = textarea.value || "";
        if (mode === "append" && current.trim()) {
          const joiner = current.endsWith("\n") ? "" : "\n";
          textarea.value = `${current}${joiner}${found.text}`;
        } else {
          textarea.value = found.text;
        }
        state.values[param.key] = textarea.value;
        textarea.dispatchEvent(new Event("input", { bubbles: true }));
        autoGrow(textarea);
        closePromptLibrary();
        toast(`${mode === "append" ? "已追加" : "已插入"}「${found.label || "未命名"}」`);
      }
    }
  });

  modal.querySelector("#lib-save").addEventListener("click", async (event) => {
    event.stopPropagation();
    const text = textarea.value.trim();
    if (!text) {
      toast("当前内容为空", true);
      return;
    }
    const label = window.prompt("给这段内容起个名字（可留空）", param.label || "");
    if (label === null) return;
    try {
      await request("/workbench/api/prompts", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          text,
          label,
          kind: fieldKind,
          template: state.template?.name || "",
        }),
      });
      await reload();
      toast(`已保存到提示词库（${fieldKind === "negative" ? "反向" : "正向"}）`);
    } catch (error) {
      toast(`保存失败：${error.message}`, true);
    }
  });
}

/* ------------------------------------------------------------------ 事件 */
