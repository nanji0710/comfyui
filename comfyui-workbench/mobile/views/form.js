import { actionbar, autoGrow, backBtn, clearPoll, escapeHtml, friendlyError, imageUrl, isLimited, openReferenceGallery, orderParams, request, runtime, saveBtn, setBusy, skeletonListMarkup, state, tabbar, textParamValue, titleEl, toast, uploadReferenceFile, view } from "./core.js";
import { loadLimit, renderBatchButtons } from "./list.js";
import { showGallery } from "./gallery.js";
import { openPromptLibrary } from "./prompt-library.js";

/* ------------------------------------------------------------------ 表单 */

/* 模型/采样/分块这类不常改的参数，默认折进「高级参数」，免得一屏拉不完 */
export const ADVANCED_PATTERN =
  /(sampler|scheduler|cfg|sampling|shift|weight_dtype|unet|clip_name|lora|strength|vae_name|tile_|mask_blur|seam_fix|mode_type|force_uniform|tiled_decode|vram_threshold|cleaning_interval|strict_mode|batch_size|loader)/i;

export function isAdvancedParam(param) {
  const text = `${param.input || ""} ${param.key || ""} ${param.label || ""}`;
  return ADVANCED_PATTERN.test(text);
}

/* 非管理员可以改提示词、参考图和随机种子（服务端同样允许），其余参数由管理员锁定 */
export function canEditParam(param) {
  if (state.admin) return true;
  if (param.type === "text" || param.type === "image") return true;
  return param.type === "number" && Boolean(param.random);
}

export const LOCK_TAG = '<span class="lock-tag">🔒</span>';

export function fieldMarkup(param, index) {
  const id = `param-${index}`;
  const value = param.type === "image"
    ? (state.values[param.key] ?? "")
    : (state.values[param.key] ?? param.default ?? "");
  const label = escapeHtml(param.label || param.input || param.key);
  const locked = !canEditParam(param);
  const tag = locked ? LOCK_TAG : "";
  const off = locked ? " disabled" : "";

  if (param.type === "text") {
    return `
      <div class="field">
        <div class="lib-row">
          <label for="${id}"><span>${label}</span></label>
          <button class="lib-btn" type="button" data-lib="${index}" title="提示词库">📚</button>
        </div>
        <textarea id="${id}" data-key="${escapeHtml(param.key)}">${escapeHtml(value)}</textarea>
      </div>`;
  }

  if (param.type === "number") {
    const numberAttr = (raw, fallback = "") => {
      if (raw === null || raw === undefined || raw === "") return fallback;
      const num = Number(raw);
      return Number.isFinite(num) ? String(num) : fallback;
    };
    const min = escapeHtml(numberAttr(param.min, ""));
    const max = escapeHtml(numberAttr(param.max, ""));
    const rawStep = param.step ?? (param.integer ? 1 : "any");
    const step = escapeHtml(
      String(rawStep).trim().toLowerCase() === "any"
        ? "any"
        : numberAttr(rawStep, param.integer ? "1" : "any"),
    );
    if (param.random) {
      // 种子锁定后仍然保留「每次随机」，否则每次都是同一张图
      const randomChecked = state.randomSeeds?.[param.key] !== false;
      return `
        <div class="field${locked ? " locked" : ""}">
          <div class="field-head">
            <label for="${id}">${label}${tag}</label>
            <label class="inline-check"><input id="${id}-random" type="checkbox" ${randomChecked ? "checked" : ""} /> 每次随机</label>
          </div>
          <input id="${id}" type="number" data-key="${escapeHtml(param.key)}"
                 value="${escapeHtml(value)}" min="${min}" max="${max}" step="${step}"${off} />
        </div>`;
    }
    // 有明确区间就配一条滑块，手指比数字输入框好调得多
    const lo = Number(param.min);
    const hi = Number(param.max);
    const useSlider =
      Number.isFinite(lo) && Number.isFinite(hi) && hi > lo && hi - lo <= 10000;
    if (useSlider) {
      return `
        <div class="field${locked ? " locked" : ""}">
          <label for="${id}"><span>${label}${tag}</span></label>
          <div class="number-row">
            <input id="${id}-range" class="range" type="range"
                   min="${min}" max="${max}" step="${step}" value="${escapeHtml(value)}"${off} />
            <input id="${id}" class="num" type="number" data-key="${escapeHtml(param.key)}"
                   value="${escapeHtml(value)}" min="${min}" max="${max}" step="${step}"${off} />
          </div>
        </div>`;
    }
    return `
      <div class="field${locked ? " locked" : ""}">
        <label for="${id}"><span>${label}${tag}</span></label>
        <input id="${id}" type="number" data-key="${escapeHtml(param.key)}"
               value="${escapeHtml(value)}" min="${min}" max="${max}" step="${step}"${off} />
      </div>`;
  }

  if (param.type === "bool") {
    return `
      <div class="field${locked ? " locked" : ""}">
        <label><span>${label}${tag}</span></label>
        <div class="switch">
          <input id="${id}" type="checkbox" data-key="${escapeHtml(param.key)}" ${value ? "checked" : ""}${off} />
          <span>${value ? "开启" : "关闭"}</span>
        </div>
      </div>`;
  }

  if (param.type === "select") {
    const notes = param.option_notes && typeof param.option_notes === "object" ? param.option_notes : {};
    const options = (param.options || []).map((option) => {
      const selected = String(option) === String(value) ? "selected" : "";
      return `<option value="${escapeHtml(option)}" ${selected}>${escapeHtml(option)}</option>`;
    }).join("");
    const note = notes[String(value)] || "";
    return `
      <div class="field${locked ? " locked" : ""}">
        <label for="${id}"><span>${label}${tag}</span></label>
        <select id="${id}" data-key="${escapeHtml(param.key)}"${off}>${options}</select>
        <div class="hint param-option-note" id="${id}-note"${note ? "" : " hidden"}>${escapeHtml(note)}</div>
      </div>`;
  }

  if (param.type === "image") {
    return `
      <div class="field">
        <label><span>${label}</span><span class="value" id="${id}-hint">${value ? "已上传" : "未选择"}</span></label>
        <div class="file-row">
          <input id="${id}" type="file" accept="image/*" data-key="${escapeHtml(param.key)}" />
          <button class="mini-btn ref-gallery-btn" type="button" data-ref-gallery="${index}">从作品选择</button>
          <img id="${id}-thumb" class="thumb" alt="" ${value ? `src="${imageUrl({ filename: value, type: "input" }, 160)}"` : 'style="display:none"'} />
        </div>
      </div>`;
  }

  return "";
}

/* ---------------- 参数预设：一个模板存多套参数 ---------------- */

export function presetKey(templateId) {
  return `wb_presets:${templateId}`;
}

export function loadPresets(templateId) {
  try {
    const list = JSON.parse(localStorage.getItem(presetKey(templateId)) || "[]");
    return Array.isArray(list) ? list : [];
  } catch {
    return [];
  }
}

export function savePresets(templateId, presets) {
  try {
    localStorage.setItem(presetKey(templateId), JSON.stringify(presets));
  } catch {
    /* 隐私模式下忽略 */
  }
}

export function presetBarMarkup(templateId) {
  const presets = loadPresets(templateId);
  const options = presets
    .map((preset, index) => `<option value="${index}">${escapeHtml(preset.name)}</option>`)
    .join("");
  return `
    <div class="preset-bar">
      <select id="preset-select" class="gal-select">
        <option value="">预设 ${presets.length ? `（${presets.length}）` : ""}</option>${options}
      </select>
      <button class="chip" type="button" data-preset="save">＋存为预设</button>
      <button class="chip" type="button" data-preset="delete">删除</button>
    </div>`;
}

export function applyPresetValues(values) {
  const params = orderParams(state.template?.manifest?.params || []);
  params.forEach((param, index) => {
    if (!canEditParam(param)) return;
    const input = document.getElementById(`param-${index}`);
    if (!input) return;
    if (param.random && param.type === "number") {
      const toggle = document.getElementById(`param-${index}-random`);
      if (!toggle) return;
      const hasFixed = Boolean(
        values
        && Object.prototype.hasOwnProperty.call(values, param.key)
        && values[param.key] !== null
        && values[param.key] !== undefined
        && values[param.key] !== "",
      );
      toggle.checked = !hasFixed;
      state.randomSeeds[param.key] = !hasFixed;
      if (hasFixed) input.value = values[param.key];
      else {
        input.value = param.default ?? "";
        delete state.values[param.key];
      }
      toggle.dispatchEvent(new Event("change", { bubbles: true }));
      return;
    }
    if (!values || !(param.key in values)) return;
    if (param.type === "image") {
      // 文件输入框不能由脚本赋值：直接把已上传文件名写回状态并刷新提示与缩略图
      const selected = values[param.key];
      if (typeof selected === "string" && selected.trim()) {
        state.values[param.key] = selected;
        const hint = document.getElementById(`param-${index}-hint`);
        if (hint) hint.textContent = "已上传";
        const thumb = document.getElementById(`param-${index}-thumb`);
        if (thumb) {
          thumb.src = `${imageUrl({ filename: selected, type: "input" }, 160)}&t=${Date.now()}`;
          thumb.style.display = "";
        }
      }
      return;
    }
    if (param.type === "bool") input.checked = Boolean(values[param.key]);
    else input.value = values[param.key];
    const range = document.getElementById(`param-${index}-range`);
    if (range) range.value = input.value;
    input.dispatchEvent(new Event("input", { bubbles: true }));
  });
}

export function bindPresetBar(templateId) {
  const bar = view.querySelector(".preset-bar");
  if (!bar) return;

  bar.addEventListener("change", (event) => {
    if (event.target.id !== "preset-select") return;
    if (!event.target.value) return;
    const presets = loadPresets(templateId);
    const preset = presets[Number(event.target.value)];
    if (!preset) return;
    applyPresetValues(preset.values);
    toast(`已套用预设「${preset.name}」`);
  });

  bar.addEventListener("click", (event) => {
    const button = event.target.closest("[data-preset]");
    if (!button) return;
    const presets = loadPresets(templateId);
    const select = document.getElementById("preset-select");
    const selectedValue = select?.value ?? "";
    const index = selectedValue === "" ? NaN : Number(selectedValue);

    if (button.dataset.preset === "save") {
      const suggested = Number.isInteger(index) && presets[index] ? presets[index].name : "";
      const name = window.prompt("给这套参数起个名字（同名会覆盖）", suggested);
      if (!name || !name.trim()) return;
      const values = {};
      for (const [key, value] of Object.entries(state.values)) {
        if (value !== "" && value !== null && value !== undefined) values[key] = value;
      }
      const entry = { name: name.trim().slice(0, 20), values };
      const exist = presets.findIndex((preset) => preset.name === entry.name);
      if (exist >= 0) presets[exist] = entry;
      else presets.push(entry);
      savePresets(templateId, presets);
      refreshPresetBar(templateId);
      toast(`已保存预设「${entry.name}」`);
      return;
    }

    if (!Number.isInteger(index) || !presets[index]) {
      toast("先在下拉里选一个预设", true);
      return;
    }
    const name = presets[index].name;
    if (!window.confirm(`删除预设「${name}」？`)) return;
    presets.splice(index, 1);
    savePresets(templateId, presets);
    refreshPresetBar(templateId);
    toast("已删除预设");
  });
}

export function refreshPresetBar(templateId) {
  const bar = view.querySelector(".preset-bar");
  if (!bar) return;
  bar.outerHTML = presetBarMarkup(templateId);
  bindPresetBar(templateId);
}

export async function openTemplate(id, preset = null) {
  const generation = ++runtime.viewGeneration;
  clearPoll();
  view.innerHTML = skeletonListMarkup(5);
  try {
    const data = await request(`/workbench/api/templates/${id}`);
    if (generation !== runtime.viewGeneration) return;
    state.template = data.template;
    state.admin = data.template.admin === true;
    state.values = {};

    const allParams = data.template.manifest?.params || [];
    state.randomSeeds = {};
    if (preset && typeof preset === "object") {
      // 被锁住的参数不吃「用这张的参数再生成」，免得看起来能改其实改不了
      const validKeys = new Set(allParams.filter(canEditParam).map((item) => item.key));
      for (const [key, value] of Object.entries(preset)) {
        if (validKeys.has(key) && value !== null && value !== undefined) {
          state.values[key] = value;
        }
      }
    }
    // 显式跟踪每个随机参数的开关：preset/复用里带了具体种子值 = 固定种子，其余按随机。
    for (const param of allParams) {
      if (!param.random || param.type !== "number") continue;
      const raw = state.values[param.key];
      const hasFixed = Object.prototype.hasOwnProperty.call(state.values, param.key)
        && raw !== null && raw !== undefined && raw !== "";
      state.randomSeeds[param.key] = !hasFixed;
      if (!hasFixed) delete state.values[param.key];
    }

    titleEl.textContent = data.template.name;
    backBtn.hidden = false;
    tabbar.hidden = true;
    document.body.classList.remove("has-tabs");
    actionbar.hidden = false;
    saveBtn.hidden = !state.admin;
    renderBatchButtons();
    setBusy(false);

    const params = orderParams(data.template.manifest?.params || []);
    const entries = params.map((param, index) => ({ param, index }));
    const basic = entries.filter((entry) => !isAdvancedParam(entry.param));
    const advanced = entries.filter((entry) => isAdvancedParam(entry.param));
    view.innerHTML = `
      ${presetBarMarkup(data.template.id)}
      ${state.admin ? "" : '<div class="lock-note">🔒 管理员已锁定生成参数，你可以改提示词、传参考图，调好点「生成」即可</div>'}
      ${basic.map((entry) => fieldMarkup(entry.param, entry.index)).join("")}
      ${
        advanced.length
          ? `<details class="adv"><summary>高级参数（${advanced.length}）</summary>
               ${advanced.map((entry) => fieldMarkup(entry.param, entry.index)).join("")}
             </details>`
          : ""
      }
      <div id="result"></div>
      <div class="foot-note">数据只在这台电脑上，不上传云端</div>`;

    bindFields(params);
    bindPresetBar(data.template.id);
    view.querySelectorAll("textarea").forEach((el) => autoGrow(el));
    // 折叠里的 textarea 展开后要重新量高度
    view.querySelectorAll("details.adv").forEach((box) => {
      box.addEventListener("toggle", () => {
        if (!box.open) return;
        box.querySelectorAll("textarea").forEach((el) => autoGrow(el));
      });
    });

    // 之前提交的任务还在跑：进来就直接接着显示进度
    const savedRun = readActiveRun();
    if (savedRun && savedRun.templateId === id) {
      setBusy(true, "生成中…");
      pollRun(savedRun.runId);
    }
  } catch (error) {
    if (generation !== runtime.viewGeneration) return;
    if (isLimited()) {
      toast("试用已结束，现在只能查看和保存已生成的图片", true);
      await showGallery();
      return;
    }
    view.innerHTML = `<div class="empty">加载失败：${escapeHtml(error.message)}</div>`;
  }
}

export function bindFields(params) {
  params.forEach((param, index) => {
    const id = `param-${index}`;
    const el = document.getElementById(id);
    if (!el) return;

    const randomToggle = document.getElementById(`${id}-random`);
    if (randomToggle) {
      const locked = !canEditParam(param);
      randomToggle.checked = state.randomSeeds?.[param.key] !== false;
      const apply = () => {
        const isRandom = randomToggle.checked;
        state.randomSeeds[param.key] = isRandom;
        el.disabled = locked || isRandom;
        if (isRandom) {
          delete state.values[param.key];
        } else {
          state.values[param.key] = el.value;
        }
      };
      randomToggle.addEventListener("change", apply);
      el.addEventListener("input", () => {
        if (!randomToggle.checked) state.values[param.key] = el.value;
      });
      apply();
      return;
    }

    const range = document.getElementById(`${id}-range`);
    if (range) {
      range.addEventListener("input", () => {
        el.value = range.value;
        el.dispatchEvent(new Event("input", { bubbles: true }));
      });
      el.addEventListener("input", () => {
        range.value = el.value;
      });
    }

    if (param.type === "image") {
      el.addEventListener("change", async () => {
        const file = el.files?.[0];
        if (!file) return;
        try {
          await uploadReferenceFile(param, id, file);
        } catch (error) {
          const hint = document.getElementById(`${id}-hint`);
          if (hint) hint.textContent = `失败：${error.message}`;
        }
      });
      const galleryButton = document.querySelector(`[data-ref-gallery="${index}"]`);
      if (galleryButton) {
        galleryButton.addEventListener("click", () => openReferenceGallery(param, id));
      }
      return;
    }

    if (el.tagName === "TEXTAREA") {
      el.addEventListener("input", () => autoGrow(el));
      autoGrow(el);
    }

    const libButton = document.querySelector(`[data-lib="${index}"]`);
    if (libButton) {
      libButton.addEventListener("click", () => openPromptLibrary(param, el));
    }

    const commit = () => {
      if (param.type === "bool") {
        state.values[param.key] = el.checked;
        const text = el.parentElement?.querySelector("span");
        if (text) text.textContent = el.checked ? "开启" : "关闭";
      } else {
        state.values[param.key] = el.value;
      }
      if (param.type === "select") {
        const noteEl = document.getElementById(`${id}-note`);
        if (noteEl) {
          const note = (param.option_notes && typeof param.option_notes === "object" ? param.option_notes : {})[String(el.value)] || "";
          noteEl.textContent = note;
          noteEl.hidden = !note;
        }
      }
    };
    el.addEventListener("input", commit);
    el.addEventListener("change", commit);
    commit();
  });
}

/* ------------------------------------------------------------------ 生成 */

/* 记住正在跑的任务：关掉页面或退回列表后，回来还能接着看进度 */
export const ACTIVE_RUN_KEY = "wb_active_run";

export function rememberActiveRun(info) {
  try {
    localStorage.setItem(ACTIVE_RUN_KEY, JSON.stringify(info));
  } catch {
    /* 隐私模式下写不了，忽略 */
  }
}

export function forgetActiveRun() {
  try {
    localStorage.removeItem(ACTIVE_RUN_KEY);
  } catch {
    /* 同上 */
  }
}

export function readActiveRun() {
  try {
    return JSON.parse(localStorage.getItem(ACTIVE_RUN_KEY) || "null");
  } catch {
    return null;
  }
}

export function renderRun(run) {
  const box = document.getElementById("result");
  if (!box) return;

  const items = run.items || [];
  const done = items.filter((item) => item.status === "done").length;
  const labels = {
    queued: "排队中…",
    running: `生成中 ${done}/${items.length}`,
    done: `完成，共 ${done} 张`,
    partial: `部分完成 ${done}/${items.length}`,
    cancelled: "已取消",
    error: "生成失败",
  };
  const statusText = labels[run.status] || run.status;

  const images = items.flatMap((item) => item.images || []);
  const errors = items
    .filter((item) => item.error)
    .map((item) => `#${item.index + 1}: ${friendlyError(item.error)}`);
  const running = run.status === "queued" || run.status === "running";

  state.resultItems = images.map((image, index) => ({
    image,
    prompt: textParamValue(false),
    negative: textParamValue(true),
    template_name: state.template?.name,
    created_at: Date.now() / 1000,
    image_index: index + 1,
    template_id: state.template?.id,
    params: { ...state.values },
  }));

  box.innerHTML = `
    ${running ? '<div class="progress"></div>' : ""}
    <div class="status">${escapeHtml(statusText)}</div>
    ${running && state.activeRunId ? '<button class="cancel-btn" data-cancel="1">取消生成</button>' : ""}
    ${images.length ? `<div class="grid">${images.map((image, index) => `<button class="g-item" data-result="${index}"><img src="${imageUrl(image, 480)}" loading="lazy" alt="" /></button>`).join("")}</div>` : ""}
    ${errors.length ? `<div class="status error-text">${errors.map((line) => escapeHtml(line).replace(/\n/g, "<br />")).join("<br />")}</div>` : ""}`;
}

export function pollRun(runId) {
  clearPoll();
  const serial = runtime.pollSerial;
  const generation = runtime.viewGeneration;
  state.activeRunId = runId;
  let failures = 0;
  const schedule = (delay) => {
    if (serial !== runtime.pollSerial || generation !== runtime.viewGeneration) return;
    state.pollTimer = setTimeout(tick, delay);
  };
  const tick = async () => {
    if (runtime.passwordChangeRequired || serial !== runtime.pollSerial || generation !== runtime.viewGeneration) return;
    // 页面在后台时降低轮询频率，避免常驻耗电；回到前台立即刷新。
    if (document.hidden) {
      schedule(5000);
      return;
    }
    try {
      const data = await request(`/workbench/api/runs/${runId}`);
      if (serial !== runtime.pollSerial || generation !== runtime.viewGeneration) return;
      failures = 0;
      renderRun(data.run);
      if (["done", "error", "partial", "cancelled"].includes(data.run.status)) {
        state.activeRunId = null;
        forgetActiveRun();
        clearPoll();
        setBusy(false);
        return;
      }
    } catch (error) {
      if (serial !== runtime.pollSerial || generation !== runtime.viewGeneration) return;
      if (error && (error.code === "password_change_required" || error.status === 401)) {
        clearPoll();
        return;
      }
      // 只有任务确实不存在（404）才放弃跟踪；弱网/超时等临时错误继续重试，
      // 绝不能在任务仍在跑时清掉 activeRunId，否则用户会重复提交。
      if (error && error.status === 404) {
        state.activeRunId = null;
        const box = document.getElementById("result");
        if (box) box.innerHTML = `<div class="status error-text">${escapeHtml(friendlyError(error.message)).replace(/\n/g, "<br />")}</div>`;
        forgetActiveRun();
        clearPoll();
        setBusy(false);
        return;
      }
      failures += 1;
      const box = document.getElementById("result");
      if (box && failures >= 2) {
        const hint = box.querySelector(".run-progress-status") || box.querySelector(".status");
        if (hint) hint.textContent = "网络不稳定，正在重试…";
      }
      schedule(Math.min(8000, 1500 + failures * 1000));
      return;
    }
    schedule(1500);
  };
  tick();
}

export async function onGenerate() {
  if (!state.template) return;
  const limit = state.limit;
  if (limit && (limit.expired || limit.remaining === 0)) {
    toast(limit.expired ? "试用已过期，不能生成" : "试用张数已用完，不能生成", true);
    return;
  }
  if (limit && limit.remaining != null && state.batch > limit.remaining) {
    toast(`张数不够：还剩 ${limit.remaining} 张，你选了 ${state.batch} 张`, true);
    return;
  }
  const hasText = (state.template.manifest?.params || []).some((param) => param.type === "text");
  if (hasText && !textParamValue(false).trim()) {
    if (!window.confirm("提示词是空的，仍然生成？")) return;
  }
  setBusy(true, "提交中…");
  try {
    const randomSeeds = Object.entries(state.randomSeeds || {})
      .filter(([, enabled]) => enabled)
      .map(([key]) => key);
    const data = await request("/workbench/api/generate", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        template_id: state.template.id,
        params: state.values,
        batch: state.batch,
        random_seeds: randomSeeds,
      }),
    });
    renderRun({ status: "queued", items: [] });
    const resultBox = document.getElementById("result");
    if (resultBox) resultBox.scrollIntoView({ behavior: "smooth", block: "start" });
    setBusy(true, "生成中…");
    rememberActiveRun({
      runId: data.run_id,
      templateId: state.template.id,
      name: state.template.name,
      at: Date.now(),
    });
    loadLimit();
    pollRun(data.run_id);
  } catch (error) {
    const box = document.getElementById("result");
    if (box) box.innerHTML = `<div class="status error-text">${escapeHtml(error.message)}</div>`;
    setBusy(false);
    loadLimit();
  }
}

export async function cancelActiveRun() {
  if (!state.activeRunId) return;
  if (!window.confirm("取消这次生成？已经画出来的那张会保留。")) return;
  try {
    await request(`/workbench/api/runs/${state.activeRunId}/cancel`, { method: "POST" });
    toast("已发送取消");
  } catch (error) {
    toast(`取消失败：${error.message}`, true);
  }
}

/* 打开页面时，如果上次的任务还在跑，直接跳回那个模板继续显示进度 */
export async function resumeActiveRun() {
  const saved = readActiveRun();
  if (!saved || !saved.runId || !saved.templateId) return;
  const generation = runtime.viewGeneration;
  try {
    const data = await request(`/workbench/api/runs/${saved.runId}`);
    if (generation !== runtime.viewGeneration) return;
    if (!["queued", "running"].includes(data.run?.status)) {
      forgetActiveRun();
      return;
    }
    toast("已恢复上次的生成任务");
    if (generation !== runtime.viewGeneration) return;
    await openTemplate(saved.templateId);
  } catch {
    if (generation === runtime.viewGeneration) forgetActiveRun();
  }
}

/* ------------------------------------------------------------------ 提示词库 */
