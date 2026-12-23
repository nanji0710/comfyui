import { actionbar, backBtn, clearPoll, escapeHtml, registerPollerStopper, request, runtime, skeletonListMarkup, state, tabbar, titleEl, view } from "./core.js";
import { hideAdminFrame, setTab } from "./ui-nav.js";


export const RUN_STATUS_LABEL = {
  queued: "排队中",
  running: "生成中",
  done: "已完成",
  partial: "部分完成",
  error: "失败",
  cancelled: "已取消",
  timeout: "超时",
};

export function stopQueuePoll() {
  if (runtime.queueTimer) {
    clearInterval(runtime.queueTimer);
    runtime.queueTimer = null;
  }
}

export function queueTimeText(timestamp) {
  if (!timestamp) return "";
  const date = new Date(timestamp * 1000);
  const pad = (value) => String(value).padStart(2, "0");
  return `${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

export function renderQueue() {
  if (!state.queueRuns.length) {
    view.innerHTML = `
      <div class="empty">
        <span class="empty-icon">📋</span>
        队列里还没有任务<br />
        去「生成」页提交一张
      </div>`;
    return;
  }
  view.innerHTML = state.queueRuns
    .map((run) => {
      const status = RUN_STATUS_LABEL[run.status] || run.status || "未知";
      const running = run.status === "queued" || run.status === "running";
      const bits = [status, queueTimeText(run.created_at)];
      if (run.image_count) bits.push(`${run.image_count} 张`);
      if (run.addr) bits.push(run.addr);
      const error = run.status === "error" && run.error ? `<div class="lock-note">${escapeHtml(run.error)}</div>` : "";
      return `
        <div class="card">
          <div class="card-row">
            <div class="grow">
              <div class="name">${escapeHtml(run.template_name || "未命名模板")}</div>
              <div class="meta">${escapeHtml(bits.filter(Boolean).join(" · "))}</div>
              ${error}
            </div>
            ${running ? `<button class="cancel-btn" data-qcancel="${escapeHtml(run.id)}">取消</button>` : ""}
          </div>
        </div>`;
    })
    .join("");
}

export async function reloadQueue(expectedGeneration = runtime.viewGeneration) {
  const generation = expectedGeneration;
  const data = await request("/workbench/api/runs?limit=30");
  if (generation !== runtime.viewGeneration) return;
  state.queueRuns = data.runs || [];
  renderQueue();
}

export async function showQueue() {
  const generation = ++runtime.viewGeneration;
  clearPoll();
  stopQueuePoll();
  hideAdminFrame();
  setTab("queue");
  tabbar.hidden = false;
  document.body.classList.add("has-tabs");
  actionbar.hidden = true;
  backBtn.hidden = true;
  titleEl.textContent = "队列";
  view.innerHTML = skeletonListMarkup(3);

  try {
    await reloadQueue(generation);
  } catch (error) {
    if (generation !== runtime.viewGeneration) return;
    view.innerHTML = `<div class="empty">加载失败：${escapeHtml(error.message)}</div>`;
  }
  if (generation !== runtime.viewGeneration) return;
  // 停在队列页时 4 秒一刷；切走后回调自己退出，不会打空请求
  runtime.queueTimer = setInterval(() => {
    if (document.hidden || runtime.passwordChangeRequired || state.tab !== "queue" || generation !== runtime.viewGeneration) return;
    reloadQueue(generation).catch(() => {});
  }, 4000);
}


registerPollerStopper("queue", stopQueuePoll);
