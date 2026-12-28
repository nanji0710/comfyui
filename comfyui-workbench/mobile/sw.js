/* 工作台离线外壳：只为「装成 App」和弱网下能打开界面，不缓存任何图片/接口数据。 */

const CACHE = "workbench-shell-v14";
const DATA_CACHE_PREFIX = "workbench-data-v14-";
const ASSET_VERSION = "v=14";
const CACHE_SCOPE_RE = /^[A-Za-z0-9_-]{1,64}$/;
const SHELL = [
  "/workbench/",
  `/workbench/static/tokens.css?${ASSET_VERSION}`,
  `/workbench/static/style.css?${ASSET_VERSION}`,
  `/workbench/static/app.js?${ASSET_VERSION}`,
  `/workbench/static/views/core.js?${ASSET_VERSION}`,
  `/workbench/static/views/dom.js?${ASSET_VERSION}`,
  `/workbench/static/views/form.js?${ASSET_VERSION}`,
  `/workbench/static/views/gallery-state.js?${ASSET_VERSION}`,
  `/workbench/static/views/gallery.js?${ASSET_VERSION}`,
  `/workbench/static/views/list.js?${ASSET_VERSION}`,
  `/workbench/static/views/prompt-library.js?${ASSET_VERSION}`,
  `/workbench/static/views/queue.js?${ASSET_VERSION}`,
  `/workbench/static/views/settings.js?${ASSET_VERSION}`,
  `/workbench/static/views/ui-nav.js?${ASSET_VERSION}`,
  `/workbench/static/views/viewer.js?${ASSET_VERSION}`,
  "/workbench/manifest.webmanifest",
  "/workbench/icon/192",
  "/workbench/icon/512",
];

self.addEventListener("install", (event) => {
  event.waitUntil(
    caches
      .open(CACHE)
      .then((cache) => cache.addAll(SHELL))
      .then(() => self.skipWaiting()),
  );
});

self.addEventListener("activate", (event) => {
  event.waitUntil(
    caches
      .keys()
      .then((keys) =>
        Promise.all(
          keys
            .filter(
              (key) =>
                (key.startsWith("workbench-shell-") && key !== CACHE) ||
                key.startsWith("workbench-data-"),
            )
            .map((key) => caches.delete(key)),
        ),
      )
      .then(() => self.clients.claim()),
  );
});

self.addEventListener("fetch", (event) => {
  const request = event.request;
  if (request.method !== "GET") return;

  const url = new URL(request.url);
  if (url.origin !== self.location.origin) return;
  // 管理页永远走网络：数据和脚本都不能是旧的
  if (url.pathname.startsWith("/workbench/admin") || url.pathname.startsWith("/workbench/static/admin/")) {
    return;
  }
  if (url.pathname.startsWith("/workbench/api/")) {
    // 只读核心数据走「网络优先 + 离线回退缓存」：断网时仍能看到上次的模板、
    // 提示词和图库；写操作与登录态接口绝不缓存。
    const cacheable =
      url.pathname === "/workbench/api/templates" ||
      url.pathname.startsWith("/workbench/api/templates/") ||
      url.pathname === "/workbench/api/prompts" ||
      url.pathname === "/workbench/api/gallery";
    if (!cacheable) return;
    // 数据缓存按登录账号 ID 隔离；管理页/没有作用域的请求一律不缓存。
    const scope = request.headers.get("X-Workbench-Cache-Scope") || "";
    if (!CACHE_SCOPE_RE.test(scope)) return;
    const dataCache = DATA_CACHE_PREFIX + scope;
    event.respondWith(
      (async () => {
        try {
          const response = await fetch(request);
          const type = (response.headers.get("Content-Type") || "").toLowerCase();
          if (response.ok && type.includes("application/json")) {
            const copy = response.clone();
            event.waitUntil(
              caches.open(dataCache).then((cache) => cache.put(request, copy)).catch(() => {}),
            );
          }
          return response;
        } catch {
          const cache = await caches.open(dataCache);
          const hit = await cache.match(request);
          if (hit) return hit;
          return new Response(JSON.stringify({ ok: false, error: "离线，暂无缓存数据" }), {
            status: 503,
            headers: { "Content-Type": "application/json; charset=utf-8" },
          });
        }
      })(),
    );
    return;
  }

  if (request.mode === "navigate") {
    event.respondWith(
      (async () => {
        try {
          const response = await fetch(request);
          const finalUrl = response.url ? new URL(response.url) : url;
          const type = response.headers.get("Content-Type") || "";
          // 只有真正的 /workbench/ HTML 应用外壳才允许覆盖离线缓存，防止任意子路径/错误页污染 shell
          if (response.ok && finalUrl.pathname === "/workbench/" && type.toLowerCase().includes("text/html")) {
            const copy = response.clone();
            event.waitUntil(caches.open(CACHE).then((cache) => cache.put("/workbench/", copy)).catch(() => {}));
          }
          return response;
        } catch {
          const cache = await caches.open(CACHE);
          const hit = await cache.match("/workbench/");
          return (
            hit ||
            new Response("<h1>离线</h1><p>连不上电脑，检查 Tailscale 或局域网。</p>", {
              headers: { "Content-Type": "text/html; charset=utf-8" },
              status: 503,
            })
          );
        }
      })(),
    );
    return;
  }

  if (
    url.pathname.startsWith("/workbench/static/") ||
    url.pathname.startsWith("/workbench/icon/") ||
    url.pathname.endsWith("/workbench/manifest.webmanifest")
  ) {
    // 静态资源 network-first：升级后第一次打开就必须拿到与新 HTML 匹配的 JS/CSS，
    // 只有离线/网络失败时才回退缓存。
    event.respondWith(
      (async () => {
        try {
          const response = await fetch(request);
          if (response.ok) {
            const copy = response.clone();
            event.waitUntil(
              caches.open(CACHE).then((cache) => cache.put(request, copy)).catch(() => {}),
            );
          }
          return response;
        } catch {
          const cache = await caches.open(CACHE);
          const hit =
            (await cache.match(request)) ||
            (await cache.match(request, { ignoreSearch: true }));
          return (
            hit ||
            new Response("离线且没有缓存", {
              status: 503,
              headers: { "Content-Type": "text/plain; charset=utf-8" },
            })
          );
        }
      })(),
    );
  }
});
