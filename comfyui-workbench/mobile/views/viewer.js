import { cmpA, cmpB, cmpSlider, compareBox, dayKey, downloadName, downloadUrl, escapeHtml, fileSizeLabel, imageKey, imageUrl, isLimited, timeLabel, toast, viewer, viewerCaption, viewerFav, viewerImg, viewerReuse, viewerSave, viewerScroll } from "./core.js";
import { galleryState, toggleFavoriteImage } from "./gallery-state.js";

/* ------------------------------------------------------------------ 全屏查看 */

export const viewerState = {
  items: [],
  index: 0,
  scale: 1,
  tx: 0,
  ty: 0,
  mode: null,
  startX: 0,
  startY: 0,
  startTx: 0,
  startTy: 0,
  startDist: 0,
  startScale: 1,
  moved: false,
  lastTap: 0,
  zoomed: false,
  pullY: 0,
  startScrollTop: 0,
  pressTimer: 0,
};

export function applyViewerPull(dy) {
  viewer.style.transition = "none";
  viewer.style.transform = `translate3d(0, ${dy}px, 0)`;
}

export function resetViewerPull(animated = true) {
  viewer.style.transition = animated ? "transform .2s ease" : "none";
  viewer.style.transform = "";
}

export function applyViewerTransform(animated = false) {
  viewerImg.style.transition = animated ? "transform .18s ease" : "none";
  viewerImg.style.transform = `translate3d(${viewerState.tx}px, ${viewerState.ty}px, 0) scale(${viewerState.scale})`;
}

export function resetViewerTransform(animated = false) {
  viewerState.scale = 1;
  viewerState.tx = 0;
  viewerState.ty = 0;
  applyViewerTransform(animated);
}

export function viewerItem() {
  return viewerState.items[viewerState.index] || null;
}

export function renderViewer() {
  const item = viewerItem();
  if (!item) return;

  viewerImg.src = imageUrl(item.image, 2048);

  // 预加载左右相邻两张，滑动时不至于白等
  for (const offset of [-1, 1]) {
    const neighbor = viewerState.items[viewerState.index + offset];
    if (!neighbor) continue;
    const preload = new Image();
    preload.src = imageUrl(neighbor.image, 2048);
  }
  const name = downloadName(item);
  viewerSave.href = downloadUrl(item.image, name);
  viewerSave.setAttribute("download", name);

  const isFav = galleryState.favorites.has(imageKey(item.image));
  viewerFav.hidden = false;
  viewerFav.textContent = isFav ? "♥" : "♡";
  viewerFav.classList.toggle("on", isFav);

  const clean = (value) => String(value || "").replace(/\n{3,}/g, "\n\n").trim();

  const blocks = [];
  const image = item.image || {};
  const meta = [];
  if (image.width && image.height) meta.push(`${image.width} × ${image.height}`);
  const sizeLabel = fileSizeLabel(Number(image.bytes));
  if (sizeLabel) meta.push(sizeLabel);
  if (item.template_name) meta.push(item.template_name);
  if (item.created_at) meta.push(`${dayKey(item.created_at)} ${timeLabel(item.created_at)}`);
  if (meta.length) {
    blocks.push(`<div class="cap-meta">${escapeHtml(meta.join(" · "))}</div>`);
  }

  const positive = clean(item.prompt);
  const negative = clean(item.negative);
  if (positive) {
    blocks.push(`
      <div class="cap-block">
        <div class="cap-label">正向提示词</div>
        <div class="cap-text">${escapeHtml(positive)}</div>
      </div>`);
  }
  if (negative) {
    blocks.push(`
      <div class="cap-block neg">
        <div class="cap-label">反向提示词</div>
        <div class="cap-text">${escapeHtml(negative)}</div>
      </div>`);
  }
  viewerCaption.innerHTML = blocks.join("");
  viewerCaption.hidden = blocks.length === 0;

  viewerReuse.hidden =
    isLimited() || !(item.template_id && item.params && Object.keys(item.params).length);

  viewerScroll.scrollTop = 0;
  resetViewerTransform();
  resetViewerPull(false);
  viewerScroll.classList.remove("zoomed");
  viewerState.zoomed = false;
}

export function openViewer(items, index) {
  if (!Array.isArray(items) || !items.length) return;
  viewerState.items = items;
  viewerState.index = Math.max(0, Math.min(index || 0, items.length - 1));
  viewer.hidden = false;
  renderViewer();
}

export function closeViewer() {
  viewer.hidden = true;
  viewerImg.src = "";
  viewerCaption.hidden = true;
  resetViewerTransform();
  resetViewerPull(false);
  clearTimeout(viewerState.pressTimer);
  viewerState.pullY = 0;
  viewerScroll.classList.remove("zoomed");
  viewerState.zoomed = false;
}

export function saveCurrentImage() {
  if (!viewerItem() || !viewerSave.href) return;
  viewerState.lastTap = 0;
  viewerSave.click();
  toast("已开始保存原图");
}

/* ---------------- 两图对比（左滑分割线） ---------------- */

export function applyCompareSplit() {
  const percent = Math.max(0, Math.min(100, Number(cmpSlider?.value) || 50));
  if (cmpB) cmpB.style.clipPath = `inset(0 ${100 - percent}% 0 0)`;
}

export function openCompare(first, second) {
  if (!compareBox || !cmpA || !cmpB) return;
  cmpA.src = imageUrl(first.image, 2048);
  cmpB.src = imageUrl(second.image, 2048);
  compareBox.hidden = false;
  if (cmpSlider) cmpSlider.value = "50";
  applyCompareSplit();
}

export function closeCompare() {
  if (!compareBox) return;
  compareBox.hidden = true;
  if (cmpA) cmpA.src = "";
  if (cmpB) cmpB.src = "";
}

if (cmpSlider) cmpSlider.addEventListener("input", applyCompareSplit);
if (compareBox) {
  compareBox.addEventListener("click", (event) => {
    if (event.target === compareBox || event.target.closest("[data-close-compare]")) {
      closeCompare();
    }
  });
}

export function viewerStep(delta) {
  const next = viewerState.index + delta;
  if (next < 0 || next >= viewerState.items.length) return false;
  viewerState.index = next;
  renderViewer();
  return true;
}

export function setZoomLock(locked) {
  viewerState.zoomed = locked;
  viewerScroll.classList.toggle("zoomed", locked);
}

viewerScroll.addEventListener("touchstart", (event) => {
  if (event.touches.length === 2) {
    const [a, b] = event.touches;
    viewerState.mode = "pinch";
    viewerState.startDist = Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY) || 1;
    viewerState.startScale = viewerState.scale;
    viewerState.moved = true;
    setZoomLock(true);
    return;
  }

  const touch = event.touches[0];
  if (!touch) return;
  viewerState.mode = viewerState.scale > 1.02 ? "pan" : "idle";
  viewerState.startX = touch.clientX;
  viewerState.startY = touch.clientY;
  viewerState.startTx = viewerState.tx;
  viewerState.startTy = viewerState.ty;
  viewerState.moved = false;
  viewerState.startScrollTop = viewerScroll.scrollTop;
  clearTimeout(viewerState.pressTimer);
  if (viewerState.mode === "idle") {
    // 长按就地保存原图
    viewerState.pressTimer = setTimeout(() => {
      if (viewerState.mode !== "idle" || viewerState.moved) return;
      saveCurrentImage();
    }, 550);
  }
}, { passive: true });

viewerScroll.addEventListener("touchmove", (event) => {
  if (viewerState.mode === "pinch" && event.touches.length === 2) {
    event.preventDefault();
    const [a, b] = event.touches;
    const dist = Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY) || 1;
    const scale = viewerState.startScale * (dist / viewerState.startDist);
    viewerState.scale = Math.min(5, Math.max(1, scale));
    applyViewerTransform();
    return;
  }

  const touch = event.touches[0];
  if (!touch) return;
  const dx = touch.clientX - viewerState.startX;
  const dy = touch.clientY - viewerState.startY;

  if (Math.abs(dx) > 10 || Math.abs(dy) > 10) {
    clearTimeout(viewerState.pressTimer);
    viewerState.moved = true;
  }

  if (viewerState.mode === "pan") {
    event.preventDefault();
    viewerState.tx = viewerState.startTx + dx;
    viewerState.ty = viewerState.startTy + dy;
    applyViewerTransform();
    viewerState.moved = true;
    return;
  }

  if (viewerState.mode === "idle") {
    const atTop = viewerState.startScrollTop <= 0 && viewerScroll.scrollTop <= 0;
    if (!viewerState.zoomed && dy > 6 && Math.abs(dy) > Math.abs(dx) * 1.2 && atTop) {
      // 已经滚到顶部还往下拉 = 关闭
      viewerState.mode = "pull";
      viewerState.moved = true;
    } else if (Math.abs(dx) > 8 && Math.abs(dx) > Math.abs(dy) * 1.2) {
      // 竖向为主时交给页面滚动，横向为主才接管成切图
      viewerState.mode = "swipe";
      viewerState.moved = true;
    } else {
      return;
    }
  }

  if (viewerState.mode === "pull") {
    event.preventDefault();
    viewerState.pullY = Math.max(0, dy);
    applyViewerPull(viewerState.pullY * 0.55);
    return;
  }

  if (viewerState.mode === "swipe") {
    event.preventDefault();
    viewerImg.style.transition = "none";
    viewerImg.style.transform = `translate3d(${dx * 0.3}px, 0, 0) scale(1)`;
  }
}, { passive: false });

viewerScroll.addEventListener("touchend", (event) => {
  clearTimeout(viewerState.pressTimer);
  const mode = viewerState.mode;
  viewerState.mode = null;

  if (mode === "pull") {
    if (viewerState.pullY > 110) {
      closeViewer();
    } else {
      resetViewerPull(true);
    }
    viewerState.pullY = 0;
    return;
  }

  if (mode === "pinch" || mode === "pan") {
    if (viewerState.scale <= 1.05) {
      resetViewerTransform(true);
      setZoomLock(false);
    }
    return;
  }

  const touch = event.changedTouches[0];
  if (!touch) return;
  const dx = touch.clientX - viewerState.startX;
  const dy = touch.clientY - viewerState.startY;

  if (mode === "swipe") {
    if (Math.abs(dx) > 55 && Math.abs(dx) > Math.abs(dy)) {
      if (!viewerStep(dx < 0 ? 1 : -1)) resetViewerTransform(true);
      return;
    }
    resetViewerTransform(true);
    return;
  }

  if (!viewerState.moved) {
    const now = Date.now();
    if (now - viewerState.lastTap < 300) {
      viewerState.lastTap = 0;
      // 双击循环 1x → 2x → 3x → 1x
      const next = viewerState.scale < 1.5 ? 2 : viewerState.scale < 2.5 ? 3 : 1;
      if (next === 1) {
        resetViewerTransform(true);
        setZoomLock(false);
      } else {
        viewerState.scale = next;
        applyViewerTransform(true);
        setZoomLock(true);
      }
      return;
    }
    viewerState.lastTap = now;
  }
}, { passive: true });

// 长按保存要占用长按手势，屏蔽系统图片菜单
viewerImg.addEventListener("contextmenu", (event) => event.preventDefault());

viewerFav.addEventListener("click", async (event) => {
  event.stopPropagation();
  const item = viewerItem();
  if (!item) return;
  const on = await toggleFavoriteImage(item.image);
  if (on === null) return;
  const isFav = galleryState.favorites.has(imageKey(item.image));
  viewerFav.textContent = isFav ? "♥" : "♡";
  viewerFav.classList.toggle("on", isFav);
  toast(on ? "已收藏" : "已取消收藏");
});

viewerScroll.addEventListener("wheel", (event) => {
  if (viewer.hidden || !event.ctrlKey) return;
  event.preventDefault();
  const next = viewerState.scale * (event.deltaY < 0 ? 1.12 : 0.9);
  viewerState.scale = Math.min(5, Math.max(1, next));
  if (viewerState.scale <= 1.02) {
    viewerState.tx = 0;
    viewerState.ty = 0;
  }
  setZoomLock(viewerState.scale > 1.02);
  applyViewerTransform();
}, { passive: false });

viewer.addEventListener("click", (event) => {
  if (event.target === viewer || event.target.closest("[data-close]")) {
    closeViewer();
  }
});
