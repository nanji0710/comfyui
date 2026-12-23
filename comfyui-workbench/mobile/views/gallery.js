import { actionbar, backBtn, clearPoll, dayKey, escapeHtml, imageKey, imageUrl, isLimited, request, runtime, skeletonGridMarkup, state, stopPoller, tabbar, timeLabel, titleEl, toast, view } from "./core.js";
import { hideAdminFrame, setTab } from "./ui-nav.js";
import { galleryState, toggleFavoriteImage } from "./gallery-state.js";
import { openCompare } from "./viewer.js";

export function galleryCells() {
  const cells = [];
  for (const run of galleryState.runs) {
    // 「按模板筛选」下拉：选了模板就只留这个模板出的图（change 后 renderGallery 重绘）
    if (galleryState.template && run.template_name !== galleryState.template) continue;
    for (const image of run.images || []) {
      const favorite = galleryState.favorites.has(imageKey(image));
      if (galleryState.filter === "fav" && !favorite) continue;
      cells.push({ run, image, favorite });
    }
  }
  return cells;
}

export function galleryBarMarkup() {
  const names = [...new Set(galleryState.runs.map((run) => run.template_name))].filter(Boolean);
  const options = names
    .map(
      (name) =>
        `<option value="${escapeHtml(name)}" ${galleryState.template === name ? "selected" : ""}>${escapeHtml(name)}</option>`,
    )
    .join("");
  return `
    <div class="gal-bar">
      <button class="chip ${galleryState.filter === "all" ? "active" : ""}" data-gal-filter="all">全部</button>
      <button class="chip ${galleryState.filter === "fav" ? "active" : ""}" data-gal-filter="fav">♥ 收藏</button>
      <select id="gal-template" class="gal-select">
        <option value="">全部模板</option>${options}
      </select>
      <button class="chip ${galleryState.selecting ? "active" : ""}" data-gal-select>
        ${galleryState.selecting ? "退出选择" : "选择"}
      </button>
    </div>
    ${galleryState.selecting ? selectionBarMarkup() : ""}`;
}

export function selectionBarMarkup() {
  const count = galleryState.selected.size;
  return `
    <div class="sel-bar">
      <span class="sel-count">已选 ${count} 张</span>
      <button data-sel-action="compare" ${count === 2 ? "" : "disabled"}>对比</button>
      <button data-sel-action="fav" ${count ? "" : "disabled"}>♥ 收藏</button>
      <button data-sel-action="unfav" ${count ? "" : "disabled"}>取消收藏</button>
      ${isLimited() ? "" : `<button class="danger" data-sel-action="delete" ${count ? "" : "disabled"}>删除</button>`}
    </div>`;
}

export function renderGallery() {
  const cells = galleryCells();
  if (!cells.length) {
    state.galleryItems = [];
    view.innerHTML = `
      ${galleryBarMarkup()}
      <div class="empty">
        <span class="empty-icon">🖼️</span>
        ${galleryState.runs.length ? "没有符合条件的图片" : "还没有生成记录<br />去「生成」页试试"}
      </div>`;
    return;
  }

  state.galleryItems = cells.map(({ run, image }) => ({
    image,
    prompt: run.prompt || "",
    negative: run.negative || "",
    template_name: run.template_name,
    created_at: run.created_at,
    image_index: (run.images || []).indexOf(image) + 1,
    template_id: run.template_id,
    params: run.params || {},
  }));

  const groups = new Map();
  cells.forEach((cell, index) => {
    const key = dayKey(cell.run.created_at);
    if (!groups.has(key)) groups.set(key, []);
    groups.get(key).push({ ...cell, index });
  });

  let html = galleryBarMarkup();
  for (const [day, dayCells] of groups) {
    html += `<div class="day-title">${escapeHtml(day)}</div><div class="gallery-grid">`;
    for (const cell of dayCells) {
      const selected = galleryState.selected.has(cell.index);
      html += `
        <div class="g-cell${selected ? " sel" : ""}">
          <button class="g-item" data-gallery="${cell.index}">
            <img src="${imageUrl(cell.image, 480)}" loading="lazy" alt="" />
          </button>
          <button class="g-fav${cell.favorite ? " on" : ""}" data-fav="${cell.index}"
                  title="${cell.favorite ? "取消收藏" : "收藏"}">${cell.favorite ? "♥" : "♡"}</button>
          <div class="g-meta">${escapeHtml(timeLabel(cell.run.created_at))} · ${escapeHtml(cell.run.template_name)}</div>
        </div>`;
    }
    html += "</div>";
  }
  view.innerHTML = html;
}

export async function toggleFavorite(index) {
  const item = state.galleryItems[index];
  if (!item) return;
  const generation = runtime.viewGeneration;
  const on = await toggleFavoriteImage(item.image);
  if (generation !== runtime.viewGeneration) return;
  if (on === null) return;
  // 在「收藏」筛选下取消收藏会让格子消失，选中集跟着清空免得错位
  galleryState.selected.clear();
  renderGallery();
  toast(on ? "已收藏" : "已取消收藏");
}

export async function applySelectionAction(action) {
  const picked = [...galleryState.selected].map((index) => state.galleryItems[index]).filter(Boolean);
  if (!picked.length) return;
  const generation = runtime.viewGeneration;

  if (action === "compare") {
    if (picked.length === 2) openCompare(picked[0], picked[1]);
    return;
  }

  if (action === "delete") {
    if (!window.confirm(`删除选中的 ${picked.length} 张图？文件会从磁盘删掉，不可恢复。`)) return;
    try {
      const data = await request("/workbench/api/images/delete", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ items: picked.map((item) => item.image) }),
      });
      if (generation !== runtime.viewGeneration) return;
      galleryState.selected.clear();
      toast(`已删除 ${data.removed} 张`);
      await reloadGallery(generation);
    } catch (error) {
      if (generation !== runtime.viewGeneration) return;
      toast(`删除失败：${error.message}`, true);
    }
    return;
  }

  const on = action === "fav";
  try {
    for (const item of picked) {
      await request("/workbench/api/favorites", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ ...item.image, on }),
      });
      if (generation !== runtime.viewGeneration) return;
      const key = imageKey(item.image);
      if (on) galleryState.favorites.add(key);
      else galleryState.favorites.delete(key);
    }
    if (generation !== runtime.viewGeneration) return;
    galleryState.selected.clear();
    renderGallery();
    toast(on ? "已收藏" : "已取消收藏");
  } catch (error) {
    if (generation !== runtime.viewGeneration) return;
    toast(`操作失败：${error.message}`, true);
  }
}

export async function reloadGallery(expectedGeneration = runtime.viewGeneration) {
  const generation = expectedGeneration;
  const [data, favData] = await Promise.all([
    request("/workbench/api/gallery?limit=120"),
    request("/workbench/api/favorites").then((value) => value, () => null),
  ]);
  if (generation !== runtime.viewGeneration) return;
  galleryState.runs = data.runs || [];
  // 收藏接口临时失败时保留已有收藏集合，避免一次抖动把所有爱心清空。
  if (favData) galleryState.favorites = new Set(favData.favorites || []);
  renderGallery();
}

export async function showGallery() {
  const generation = ++runtime.viewGeneration;
  clearPoll();
  stopPoller("queue");
  hideAdminFrame();
  setTab("gallery");
  tabbar.hidden = false;
  document.body.classList.add("has-tabs");
  actionbar.hidden = true;
  backBtn.hidden = true;
  titleEl.textContent = "图库";
  galleryState.selecting = false;
  galleryState.selected.clear();
  view.innerHTML = skeletonGridMarkup();

  try {
    await reloadGallery(generation);
  } catch (error) {
    if (generation !== runtime.viewGeneration) return;
    view.innerHTML = `<div class="empty">加载失败：${escapeHtml(error.message)}</div>`;
  }
}

