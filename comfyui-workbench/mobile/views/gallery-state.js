import { imageKey, request, runtime, toast } from "./core.js";

export const galleryState = {
  runs: [],
  filter: "all", // all | fav
  template: "",
  favorites: new Set(),
  selecting: false,
  selected: new Set(),
};

export async function toggleFavoriteImage(image) {
  const key = imageKey(image);
  const on = !galleryState.favorites.has(key);
  try {
    await request("/workbench/api/favorites", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ ...image, on }),
    });
    if (on) galleryState.favorites.add(key);
    else galleryState.favorites.delete(key);
    return on;
  } catch (error) {
    toast(`操作失败：${error.message}`, true);
    return null;
  }
}

export function ensureFavorites() {
  if (!runtime.favoritesPromise) {
    const promise = request("/workbench/api/favorites")
      .then((data) => {
        // 用 promise 身份而不是 viewGeneration 判断有效性：切换页面会递增
        // viewGeneration，不能因此丢弃仍在途的收藏请求；退出/切账号时
        // resetHandler 会把 favoritesPromise 重置为 null，旧请求自然失效。
        if (runtime.favoritesPromise === promise) {
          galleryState.favorites = new Set(data.favorites || []);
        }
      })
      .catch(() => {
        if (runtime.favoritesPromise === promise) runtime.favoritesPromise = null;
      });
    runtime.favoritesPromise = promise;
  }
  return runtime.favoritesPromise;
}

