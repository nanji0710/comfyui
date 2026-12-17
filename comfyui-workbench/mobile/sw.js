/* 工作台离线外壳：只为「装成 App」和弱网下能打开界面，不缓存任何图片/接口数据。 */

const CACHE = "workbench-shell-v6";
const SHELL = [
  "/workbench/",
  "/workbench/static/style.css",
  "/workbench/static/app.js",
  "/workbench/manifest.webmanifest",
  "/workbench/icon/192",
  "/workbench/icon/512",
];

self.addEventListener("install", (event) => {
  event.waitUntil(
    caches
      .open(CACHE)
      .then((cache) => cache.addAll(SHELL))
      .then(() => self.skipWaiting())
      .catch(() => self.skipWaiting()),
  );
});

self.addEventListener("activate", (event) => {
  event.waitUntil(
    caches
      .keys()
      .then((keys) => Promise.all(keys.filter((key) => key !== CACHE).map((key) => caches.delete(key))))
      .then(() => self.clients.claim()),
  );
});

self.addEventListener("fetch", (event) => {
  const request = event.request;
  if (request.method !== "GET") return;

  const url = new URL(request.url);
  if (url.origin !== self.location.origin) return;
  // 接口、配对页、管理页永远走网络：数据不能是旧的
  if (
    url.pathname.startsWith("/workbench/api/") ||
    url.pathname.startsWith("/workbench/_pair") ||
    url.pathname.startsWith("/workbench/admin")
  ) {
    return;
  }

  if (request.mode === "navigate") {
    event.respondWith(
      fetch(request)
        .then((response) => {
          const type = response.headers.get("Content-Type") || "";
          // 只有真正的 /workbench/ HTML 应用外壳才允许覆盖离线缓存，防止任意子路径/错误页污染 shell
          if (url.pathname === "/workbench/" && response.ok && type.toLowerCase().includes("text/html")) {
            const copy = response.clone();
            caches.open(CACHE).then((cache) => cache.put("/workbench/", copy));
          }
          return response;
        })
        .catch(() =>
          caches.match("/workbench/").then(
            (hit) =>
              hit ||
              new Response("<h1>离线</h1><p>连不上电脑，检查 Tailscale 或局域网。</p>", {
                headers: { "Content-Type": "text/html; charset=utf-8" },
                status: 503,
              }),
          ),
        ),
    );
    return;
  }

  if (
    url.pathname.startsWith("/workbench/static/") ||
    url.pathname.startsWith("/workbench/icon/") ||
    url.pathname.endsWith("/workbench/manifest.webmanifest")
  ) {
    // stale-while-revalidate：先用缓存秒开，后台再拉新版本，下次进来就是新的
    event.respondWith(
      caches.match(request).then((hit) => {
        const network = fetch(request)
          .then((response) => {
            const copy = response.clone();
            caches.open(CACHE).then((cache) => cache.put(request, copy));
            return response;
          })
          .catch(() => hit);
        return hit || network;
      }),
    );
  }
});
