import { actionbar, backBtn, batchGroup, clearPoll, escapeHtml, isLimited, registerPollerStopper, request, runtime, skeletonListMarkup, state, stopPoller, tabbar, titleEl, toast, view } from "./core.js";
import { hideAdminFrame, setShowListHandler, setTab, updateAdminTab } from "./ui-nav.js";
import { showGallery } from "./gallery.js";

export function stopLimitPoll() {
  if (runtime.limitTimer) {
    clearInterval(runtime.limitTimer);
    runtime.limitTimer = null;
  }
}


/* ---------------- 试用额度提醒（临期 / 只剩 1 张） ---------------- */



export function limitWarningText(limit) {
  if (!limit) return "";
  if (limit.expired) return "试用已过期：现在只能查看和保存已生成的图片，续期后才能继续生成";
  if (limit.remaining === 0) return "试用张数已用完：现在只能查看和保存已生成的图片，加额度后才能继续生成";
  const bits = [];
  if (limit.remaining === 1) bits.push("只剩 1 张额度");
  if (limit.expires_at) {
    const minutes = Math.round((limit.expires_at * 1000 - Date.now()) / 60000);
    if (minutes <= 5) bits.push(`还有约 ${Math.max(1, minutes)} 分钟到期`);
  }
  return bits.length ? `试用${bits.join("、")}，记得先把已生成的图保存到手机` : "";
}

export function renderLimitBanner() {
  const text = limitWarningText(state.limit);
  if (!text) {
    if (runtime.limitBanner) {
      runtime.limitBanner.remove();
      runtime.limitBanner = null;
    }
    return;
  }
  if (!runtime.limitBanner) {
    runtime.limitBanner = document.createElement("div");
    runtime.limitBanner.className = "limit-banner";
    document.body.appendChild(runtime.limitBanner);
  }
  runtime.limitBanner.textContent = text;
  runtime.limitBanner.classList.toggle(
    "danger",
    Boolean(state.limit.expired) || state.limit.remaining === 0,
  );
}

export function renderBatchButtons() {
  if (!batchGroup) return;
  const remaining = state.limit && state.limit.remaining != null ? state.limit.remaining : null;
  let picked = false;
  for (const button of batchGroup.querySelectorAll("button")) {
    const value = Number(button.dataset.batch) || 1;
    const allowed = remaining == null || value <= remaining;
    button.disabled = !allowed;
    if (allowed && value === state.batch) picked = true;
  }
  if (!picked) {
    // 剩余额度不够当前选择：退到还允许的最大值
    const allowed = [...batchGroup.querySelectorAll("button")]
      .map((button) => Number(button.dataset.batch) || 1)
      .filter((value) => remaining == null || value <= remaining);
    state.batch = allowed.length ? allowed[allowed.length - 1] : 1;
  }
  for (const button of batchGroup.querySelectorAll("button")) {
    button.classList.toggle("active", Number(button.dataset.batch) === state.batch);
  }
}

export async function loadLimit() {
  try {
    const data = await request("/workbench/api/me");
    if (runtime.passwordChangeRequired || data.password_change_required === true) return;
    state.limit = data.limit || null;
    if (typeof data.admin === "boolean") {
      state.admin = data.admin;
      updateAdminTab();
    }
  } catch (error) {
    /* 已经失效时接口会 403，保留上一次的提示 */
    if (runtime.passwordChangeRequired || (error && error.code === "password_change_required")) return;
  }
  renderLimitBanner();
  renderBatchButtons();
  // 正在看模板时到期/用完：直接领到图库，免得卡在生成页
  if (isLimited() && state.template) {
    state.template = null;
    toast("试用已结束，现在只能查看和保存已生成的图片", true);
    showGallery();
  }
}

export function startLimitPoll() {
  if (runtime.limitTimer || runtime.passwordChangeRequired) return;
  runtime.limitTimer = setInterval(() => {
    if (!document.hidden && !runtime.passwordChangeRequired) loadLimit();
  }, 20000);
}

export function limitTimeText(timestamp) {
  const date = new Date(timestamp * 1000);
  const pad = (value) => String(value).padStart(2, "0");
  return `${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

export function limitNoteMarkup(limit) {
  if (!limit) return "";
  const bits = [];
  if (limit.expired) bits.push("试用已过期，找管理员续期");
  else if (limit.remaining != null) bits.push(`本轮还剩 ${limit.remaining} 张`);
  if (limit.expires_at) bits.push(`${limitTimeText(limit.expires_at)} 到期`);
  if (!bits.length) return "";
  return `<div class="lock-note">${escapeHtml(bits.join(" · "))}</div>`;
}

export async function showList() {
  const generation = ++runtime.viewGeneration;
  clearPoll();
  stopPoller("queue");
  hideAdminFrame();
  state.template = null;
  state.values = {};
  state.randomSeeds = {};
  setTab("templates");
  tabbar.hidden = false;
  document.body.classList.add("has-tabs");
  actionbar.hidden = true;
  backBtn.hidden = true;
  titleEl.textContent = "工作台";
  view.innerHTML = skeletonListMarkup();

  try {
    const data = await request("/workbench/api/templates");
    if (generation !== runtime.viewGeneration) return;
    state.templates = data.templates;
    state.admin = data.admin === true;
    updateAdminTab();
    if (!data.templates.length) {
      view.innerHTML = data.restricted
        ? `
        <div class="empty">
          <span class="empty-icon">🔒</span>
          这个账号还没有开通工作流<br />
          在电脑上打开管理页 →「账号」→<br />
          勾选这个账号能用的工作流
        </div>`
        : `
        <div class="empty">
          <span class="empty-icon">📱</span>
          还没有模板<br />
          在 ComfyUI 里点「📱 发布到工作台」，<br />
          选一条工作流并勾选参数
        </div>`;
      return;
    }
    view.innerHTML = limitNoteMarkup(data.limit) + data.templates.map((tpl) => `
      <div class="card">
        <div class="card-row">
          <button class="card grow" data-open="${escapeHtml(tpl.id)}" style="margin:0;border:none;background:transparent;padding:0">
            <div class="name">${escapeHtml(tpl.name)}</div>
            <div class="meta">${tpl.param_count} 个参数</div>
          </button>
          ${data.admin ? `<button class="mini-btn" data-del="${escapeHtml(tpl.id)}" title="删除模板">✕</button>` : ""}
        </div>
      </div>`).join("");
  } catch (error) {
    if (generation !== runtime.viewGeneration) return;
    view.innerHTML = isLimited()
      ? `<div class="empty">
          <span class="empty-icon">🔒</span>
          试用已结束<br />
          现在只能查看「图库」并保存已生成的图片
        </div>`
      : `<div class="empty">加载失败：${escapeHtml(error.message)}</div>`;
  }
}


setShowListHandler(showList);
registerPollerStopper("limit", stopLimitPoll);
