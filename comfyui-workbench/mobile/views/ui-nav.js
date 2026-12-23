import { actionbar, adminFrame, adminTab, backBtn, clearPoll, runtime, state, stopPoller, tabbar, titleEl, view } from "./core.js";

export let showListHandler = () => {};
export function setShowListHandler(fn) {
  showListHandler = typeof fn === "function" ? fn : () => {};
}

export function setTab(tab) {
  state.tab = tab;
  for (const button of tabbar.querySelectorAll("button")) {
    button.classList.toggle("active", button.dataset.tab === tab);
  }
}

export function updateAdminTab() {
  if (!adminTab) return;
  adminTab.hidden = !state.admin;
  if (!state.admin && document.body.classList.contains("admin-open")) {
    showListHandler();
  }
}

export function showAdminTab() {
  if (!state.admin || !adminFrame) return;
  runtime.viewGeneration += 1;
  clearPoll();
  stopPoller("queue");
  document.body.classList.add("admin-open");
  view.hidden = true;
  actionbar.hidden = true;
  adminFrame.hidden = false;
  if (!runtime.adminFrameLoaded) {
    adminFrame.src = "/workbench/admin";
    runtime.adminFrameLoaded = true;
  }
  setTab("admin");
  titleEl.textContent = "管理";
  backBtn.hidden = true;
}

export function hideAdminFrame() {
  if (!adminFrame || adminFrame.hidden) return;
  document.body.classList.remove("admin-open");
  adminFrame.hidden = true;
  view.hidden = false;
}
