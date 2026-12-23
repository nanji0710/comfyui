import { THEME_CYCLE, THEME_KEY, actionbar, adminFrame, applyThemePreference, backBtn, batchGroup, closeReferenceGallery, generateBtn, isLimited, onSaveValues, perfChip, perfPanel, request, runtime, saveBtn, setResetHandler, startPerfPoll, state, stopAllAppPolling, tabbar, themeLabel, themePreference, toast, view, viewerReuse } from "./views/core.js";
import { hideAdminFrame, showAdminTab } from "./views/ui-nav.js";
import { loadLimit, renderBatchButtons, showList, startLimitPoll } from "./views/list.js";
import { ensureFavorites, galleryState } from "./views/gallery-state.js";
import { applySelectionAction, renderGallery, showGallery, toggleFavorite } from "./views/gallery.js";
import { closeCompare, closeViewer, openViewer, viewerItem } from "./views/viewer.js";
import { reloadQueue, showQueue } from "./views/queue.js";
import { showSettings } from "./views/settings.js";
import { closePromptLibrary } from "./views/prompt-library.js";
import { cancelActiveRun, onGenerate, openTemplate, resumeActiveRun } from "./views/form.js";

// 装成 App 需要 service worker；只在安全上下文（HTTPS / 127.0.0.1）里能注册。
// 放在外部脚本里才能让 CSP 使用严格的 script-src 'self'。
if ("serviceWorker" in navigator) {
  navigator.serviceWorker.register("/workbench/sw.js", { scope: "/workbench/" }).catch(() => {});
}

viewerReuse.addEventListener("click", () => {
  const item = viewerItem();
  if (!item || !item.template_id) return;
  const preset = { ...(item.params || {}) };
  closeViewer();
  openTemplate(item.template_id, preset);
});

tabbar.addEventListener("click", (event) => {
  const button = event.target.closest("button[data-tab]");
  if (!button) return;
  const tab = button.dataset.tab;
  if (tab === "admin") {
    showAdminTab();
    return;
  }
  hideAdminFrame();
  if (tab === "templates") {
    showList();
  } else if (tab === "gallery") {
    showGallery();
  } else if (tab === "queue") {
    showQueue();
  } else if (tab === "settings") {
    showSettings();
  }
});

view.addEventListener("click", async (event) => {
  const queueCancel = event.target.closest("[data-qcancel]");
  if (queueCancel) {
    const generation = runtime.viewGeneration;
    try {
      await request(`/workbench/api/runs/${queueCancel.dataset.qcancel}/cancel`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: "{}",
      });
      if (generation !== runtime.viewGeneration) return;
      toast("已取消");
      await reloadQueue(generation);
    } catch (error) {
      if (generation !== runtime.viewGeneration) return;
      toast(`取消失败：${error.message}`, true);
    }
    return;
  }

  const themeButton = event.target.closest("[data-theme-cycle]");
  if (themeButton) {
    const next = THEME_CYCLE[(THEME_CYCLE.indexOf(themePreference()) + 1) % THEME_CYCLE.length];
    try {
      localStorage.setItem(THEME_KEY, next);
    } catch {
      /* 无痕模式禁用存储时只在本次生效 */
    }
    applyThemePreference(next);
    const meta = themeButton.closest(".card")?.querySelector(".meta");
    if (meta) meta.textContent = `当前：${themeLabel(next)}（点击切换 深色 / 浅色 / 跟随系统）`;
    return;
  }

  if (event.target.closest("[data-open-admin]")) {
    showAdminTab();
    return;
  }

  if (event.target.closest("[data-logout]")) {
    if (!window.confirm("退出登录？这台设备需要重新输入账号密码。")) return;
    try {
      await request("/workbench/api/logout", { method: "POST" });
    } catch {
      /* 服务端会话已经失效也不影响：本地照样回登录页 */
    }
    if (window.caches) {
      try {
        const keys = await caches.keys();
        await Promise.all(keys.filter((key) => key.startsWith("workbench-data-")).map((key) => caches.delete(key)));
      } catch {
        /* 清缓存失败不阻塞退出 */
      }
    }
    location.href = "/workbench/";
    return;
  }

  const cancelBtn = event.target.closest("[data-cancel]");
  if (cancelBtn) {
    await cancelActiveRun();
    return;
  }

  const favButton = event.target.closest("[data-fav]");
  if (favButton) {
    await toggleFavorite(Number(favButton.dataset.fav));
    return;
  }

  const filterButton = event.target.closest("[data-gal-filter]");
  if (filterButton) {
    galleryState.filter = filterButton.dataset.galFilter;
    galleryState.selected.clear();
    renderGallery();
    return;
  }

  const selectButton = event.target.closest("[data-gal-select]");
  if (selectButton) {
    galleryState.selecting = !galleryState.selecting;
    galleryState.selected.clear();
    renderGallery();
    return;
  }

  const selAction = event.target.closest("[data-sel-action]");
  if (selAction) {
    await applySelectionAction(selAction.dataset.selAction);
    return;
  }

  const galleryButton = event.target.closest("[data-gallery]");
  if (galleryButton) {
    const index = Number(galleryButton.dataset.gallery);
    if (galleryState.selecting) {
      if (galleryState.selected.has(index)) galleryState.selected.delete(index);
      else galleryState.selected.add(index);
      renderGallery();
      return;
    }
    openViewer(state.galleryItems, index);
    return;
  }

  const resultButton = event.target.closest("[data-result]");
  if (resultButton) {
    openViewer(state.resultItems, Number(resultButton.dataset.result));
    return;
  }

  const openButton = event.target.closest("[data-open]");
  if (openButton) {
    await openTemplate(openButton.dataset.open);
    return;
  }

  const deleteButton = event.target.closest("[data-del]");
  if (deleteButton) {
    const confirmed = window.confirm("删除这个模板？");
    if (!confirmed) return;
    try {
      await request(`/workbench/api/templates/${deleteButton.dataset.del}`, { method: "DELETE" });
      await showList();
    } catch (error) {
      window.alert(`删除失败：${error.message}`);
    }
  }
});

backBtn.addEventListener("click", () => showList());

view.addEventListener("change", (event) => {
  if (event.target.id !== "gal-template") return;
  galleryState.template = event.target.value;
  galleryState.selected.clear();
  renderGallery();
});
generateBtn.addEventListener("click", onGenerate);
saveBtn.addEventListener("click", onSaveValues);

batchGroup.addEventListener("click", (event) => {
  const button = event.target.closest("button[data-batch]");
  if (!button || button.disabled) return;
  state.batch = Number(button.dataset.batch) || 1;
  renderBatchButtons();
});

async function boot() {
  await loadLimit();
  if (runtime.passwordChangeRequired) return;
  startLimitPoll();
  ensureFavorites();
  startPerfPoll();
  // 到期或张数用完：只给图库（能看能存自己的图），不让人卡在生成页
  if (isLimited()) {
    toast("试用已结束，现在只能查看和保存已生成的图片", true);
    await showGallery();
    return;
  }
  await showList();
  resumeActiveRun();
}


setResetHandler(async () => {
  runtime.viewGeneration += 1;
  stopAllAppPolling();
  state.templates = [];
  state.template = null;
  state.admin = false;
  state.limit = null;
  state.values = {};
  state.randomSeeds = {};
  state.activeRunId = null;
  state.resultItems = [];
  state.galleryItems = [];
  state.queueRuns = [];
  state.batch = 1;
  galleryState.runs = [];
  galleryState.favorites = new Set();
  galleryState.selected.clear();
  galleryState.selecting = false;
  galleryState.template = "";
  galleryState.filter = "all";
  runtime.favoritesPromise = null;
  hideAdminFrame();
  if (adminFrame) {
    adminFrame.src = "about:blank";
    runtime.adminFrameLoaded = false;
  }
  closeViewer();
  closeCompare();
  closePromptLibrary();
  closeReferenceGallery();
  if (runtime.limitBanner) {
    runtime.limitBanner.remove();
    runtime.limitBanner = null;
  }
  if (actionbar) actionbar.hidden = true;
  if (tabbar) tabbar.hidden = false;
  if (perfChip) perfChip.hidden = true;
  if (perfPanel) perfPanel.hidden = true;
  await boot();
});

boot();
