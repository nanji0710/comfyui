import { actionbar, backBtn, clearPoll, escapeHtml, redirectToLoginOnce, request, runtime, skeletonListMarkup, stopPoller, tabbar, themeLabel, themePreference, titleEl, view } from "./core.js";
import { hideAdminFrame, setTab } from "./ui-nav.js";

export async function showSettings() {
  const generation = ++runtime.viewGeneration;
  clearPoll();
  stopPoller("queue");
  hideAdminFrame();
  setTab("settings");
  tabbar.hidden = false;
  document.body.classList.add("has-tabs");
  actionbar.hidden = true;
  backBtn.hidden = true;
  titleEl.textContent = "设置";
  view.innerHTML = skeletonListMarkup(2);

  let me = null;
  let loadError = null;
  try {
    me = await request("/workbench/api/me");
  } catch (error) {
    loadError = error;
    /* 只有明确 401 才当作会话失效回登录页；网络错误 / 500 等保留页面并提示 */
    if (error && error.status === 401) {
      await redirectToLoginOnce();
      return;
    }
    if (error && error.code === "password_change_required") return;
  }
  if (generation !== runtime.viewGeneration) return;
  if (runtime.passwordChangeRequired) return;
  if (!me) {
    view.innerHTML = `
      <div class="card">
        <div class="name">读取账号信息失败</div>
        <div class="meta">${escapeHtml((loadError && loadError.message) || "请稍后重试")}</div>
      </div>
      <div class="card">
        <div class="card-row">
          <div class="grow">
            <div class="name">退出登录</div>
            <div class="meta">清掉这台设备的登录，服务端会话同时失效</div>
          </div>
          <button class="mini-btn" data-logout>退出</button>
        </div>
      </div>`;
    return;
  }
  const account = me.account || null;
  const admin = me.admin === true;
  // 权限只看账号角色，与公网/局域网/Tailscale 线路无关。
  const who = account
    ? `${escapeHtml(account.username)} · ${admin ? "管理员" : "普通账号"}`
    : "未登录";
  view.innerHTML = `
    <div class="card">
      <div class="name">当前连接</div>
      <div class="meta">${escapeHtml(location.origin)}</div>
    </div>
    <div class="card">
      <div class="name">当前身份</div>
      <div class="meta">${who}</div>
    </div>
    <div class="card">
      <div class="card-row">
        <div class="grow">
          <div class="name">外观</div>
          <div class="meta">当前：${themeLabel(themePreference())}（点击切换 深色 / 浅色 / 跟随系统）</div>
        </div>
        <button class="mini-btn" data-theme-cycle>切换</button>
      </div>
    </div>
    <div class="card">
      <div class="card-row">
        <div class="grow">
          <div class="name">管理</div>
          <div class="meta">${admin ? "发布模板、管账号、看运行状态" : "只有管理员能打开"}</div>
        </div>
        <button class="mini-btn" data-open-admin ${admin ? "" : "disabled"}>打开</button>
      </div>
    </div>
    <div class="card">
      <div class="card-row">
        <div class="grow">
          <div class="name">退出登录</div>
          <div class="meta">清掉这台设备的登录，服务端会话同时失效</div>
        </div>
        <button class="mini-btn" data-logout>退出</button>
      </div>
    </div>`;
}
