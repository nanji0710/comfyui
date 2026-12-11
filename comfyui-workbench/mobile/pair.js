const deviceEl = document.getElementById("device");
const statusEl = document.getElementById("status");
const titleEl = document.getElementById("title");
const pulseEl = document.getElementById("pulse");
const hintEl = document.getElementById("hint");
const tokenBox = document.getElementById("token-box");
const tokenInput = document.getElementById("token-input");
const tokenSubmit = document.getElementById("token-submit");
const tokenErr = document.getElementById("token-err");
const reapplyBtn = document.getElementById("reapply");

let needToken = false;
let stopped = false;

function hideReapply() {
  if (reapplyBtn) reapplyBtn.hidden = true;
}

function showToken(show, message) {
  needToken = show;
  tokenBox.hidden = !show;
  pulseEl.hidden = show;
  titleEl.textContent = show ? "需要邀请令牌" : "等待电脑确认";
  hintEl.textContent = show
    ? "公网访问要先输入管理员单独发给你的邀请令牌，令牌对了才会出现在电脑的「设备授权」里。"
    : "电脑端打开「工作台管理」页面，在「设备授权」里确认这台设备。确认后本页会自动进入。";
  if (message) tokenErr.textContent = message;
}

async function poll() {
  if (stopped) return;
  try {
    const response = await fetch("/workbench/api/pair", { credentials: "same-origin" });
    const data = await response.json();
    if (!data.ok) throw new Error(data.error || "请求失败");

    if (data.need_token) {
      showToken(true, "");
      statusEl.textContent = "请输入邀请令牌";
      statusEl.classList.remove("err");
      return; // 没有设备记录，等用户提交令牌后再继续轮询
    }
    if (data.blocked) {
      showToken(false, "");
      titleEl.textContent = data.blocked_title || "试用已结束";
      pulseEl.hidden = true;
      statusEl.textContent = data.blocked;
      statusEl.classList.add("err");
      if (data.reapply) {
        if (reapplyBtn) reapplyBtn.hidden = false;
        hintEl.textContent = "管理员在电脑「设备授权」里点「允许」后本页会自动进入；也可以点「重新申请授权」重新排队。";
      } else {
        hintEl.textContent = "管理员续期或加额度后，本页会自动恢复；已生成的图片请联系管理员导出。";
      }
      setTimeout(poll, 5000);
      return;
    }
    hideReapply();
    showToken(false);

    if (data.pairing === false || data.approved) {
      statusEl.textContent = "已授权，正在进入…";
      location.replace("/workbench");
      return;
    }
    if (data.name) deviceEl.textContent = data.name;
    if (data.status === "rejected") {
      statusEl.textContent = "这台设备已被拒绝，请点「重新申请授权」";
      statusEl.classList.add("err");
      if (reapplyBtn) reapplyBtn.hidden = false;
    } else {
      statusEl.textContent = "已发送连接请求，请在电脑上点「允许」";
      statusEl.classList.remove("err");
    }
  } catch (error) {
    statusEl.textContent = `连接失败：${error.message}`;
    statusEl.classList.add("err");
    if (/太多|429/.test(error.message)) {
      stopped = true;
      return;
    }
  }
  setTimeout(poll, 2000);
}

async function submitToken() {
  const value = tokenInput.value.trim();
  if (!value) {
    tokenErr.textContent = "请先输入邀请令牌";
    return;
  }
  tokenSubmit.disabled = true;
  tokenErr.textContent = "";
  try {
    const response = await fetch("/workbench/api/pair", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      credentials: "same-origin",
      body: JSON.stringify({ access: value }),
    });
    const data = await response.json().catch(() => ({}));
    if (!data.ok) throw new Error(data.error || `HTTP ${response.status}`);
    if (data.need_token) {
      showToken(true, data.error || "令牌不对，请再确认一下");
      return;
    }
    tokenInput.value = "";
    showToken(false);
    statusEl.textContent = "已发送连接请求，请在电脑上点「允许」";
    statusEl.classList.remove("err");
    if (data.name) deviceEl.textContent = data.name;
    stopped = false;
    setTimeout(poll, 400);
  } catch (error) {
    showToken(true, `提交失败：${error.message}`);
  } finally {
    tokenSubmit.disabled = false;
  }
}

tokenSubmit.addEventListener("click", submitToken);
tokenInput.addEventListener("keydown", (event) => {
  if (event.key === "Enter") submitToken();
});

// 被拒绝后重新排队（服务端 rejected -> pending，管理员会重新看到这台设备）
async function reapply() {
  if (!reapplyBtn) return;
  reapplyBtn.disabled = true;
  try {
    const response = await fetch("/workbench/api/pair/reapply", {
      method: "POST",
      credentials: "same-origin",
    });
    const data = await response.json().catch(() => ({}));
    if (!data.ok) throw new Error(data.error || `HTTP ${response.status}`);
    reapplyBtn.hidden = true;
    titleEl.textContent = "等待电脑确认";
    pulseEl.hidden = false;
    statusEl.textContent = data.reapplied
      ? "已重新申请，请在电脑「设备授权」里点「允许」"
      : (data.blocked || "已重新检查");
    statusEl.classList.remove("err");
    hintEl.textContent = "电脑端打开「工作台管理」→「设备授权」，找到这台设备点「允许」，本页会自动进入。";
    stopped = false;
    setTimeout(poll, 600);
  } catch (error) {
    statusEl.textContent = `重新申请失败：${error.message}`;
    statusEl.classList.add("err");
    hintEl.textContent = "如果是刚升级：请先重启 ComfyUI（这个接口要重启后才生效）；也可以直接在电脑「设备授权」里找到这台设备点「允许」。";
  } finally {
    reapplyBtn.disabled = false;
  }
}

reapplyBtn?.addEventListener("click", reapply);

poll();
