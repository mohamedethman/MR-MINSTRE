/*
 * Site-wide safety net for images (logo, news, slider, minister photo, images inside news HTML…).
 *
 * When an image fails to load — for example because a proxy cut the file off mid-transfer
 * (ERR_CONTENT_LENGTH_MISMATCH) or the server had a hiccup — it is requested again a few times
 * with a cache-busting parameter. If it still fails, a neutral placeholder replaces the browser's
 * broken-image icon, so the page never looks broken.
 */

export const MAX_IMAGE_RETRIES = 2;
const RETRY_DELAYS_MS = [400, 1500];
const RETRY_PARAM = "_retry";

export const IMAGE_PLACEHOLDER =
  "data:image/svg+xml;charset=utf-8," +
  encodeURIComponent(
    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64">' +
      '<rect width="64" height="64" fill="#e5e7eb"/>' +
      '<path d="M18 44l9-12 7 9 5-6 7 9z" fill="#9ca3af"/>' +
      '<circle cx="40" cy="24" r="4" fill="#9ca3af"/>' +
      "</svg>"
  );

/** Same URL with a fresh cache-busting parameter, so the browser makes a new request. */
export const withRetryParam = (src: string, attempt: number): string => {
  try {
    const url = new URL(src, window.location.href);
    url.searchParams.set(RETRY_PARAM, `${attempt}-${Date.now()}`);
    return url.toString();
  } catch {
    return src;
  }
};

const isRetryable = (src: string) => /^https?:/i.test(src);

/** URL without the retry parameter, to recognise retries of the same image. */
export const stripRetryParam = (src: string): string => {
  try {
    const url = new URL(src, window.location.href);
    url.searchParams.delete(RETRY_PARAM);
    return url.toString();
  } catch {
    return src;
  }
};

/** Handles one failed <img>: retries it, then shows the placeholder. Exported for tests. */
export const handleImageError = (
  img: HTMLImageElement,
  schedule: (fn: () => void, ms: number) => unknown = (fn, ms) => window.setTimeout(fn, ms)
): void => {
  const src = img.currentSrc || img.src;
  if (!src || src === IMAGE_PLACEHOLDER) return;

  // Count retries per original URL, so a new image set on the same element gets its own retries.
  const original = stripRetryParam(src);
  if (img.dataset.imgRetrySrc !== original) {
    img.dataset.imgRetrySrc = original;
    img.dataset.imgRetry = "0";
  }
  const attempt = Number(img.dataset.imgRetry || "0");
  if (isRetryable(src) && attempt < MAX_IMAGE_RETRIES) {
    img.dataset.imgRetry = String(attempt + 1);
    schedule(() => {
      // Only retry if React has not swapped the image for another one meanwhile.
      if ((img.currentSrc || img.src) === src) img.src = withRetryParam(src, attempt + 1);
    }, RETRY_DELAYS_MS[attempt] ?? 1500);
    return;
  }

  img.removeAttribute("srcset");
  img.src = IMAGE_PLACEHOLDER;
  img.classList.add("img-unavailable");
};

let installed = false;

/** Installs the handler once for the whole page (image errors do not bubble, so use capture). */
export const installImageFallback = (): void => {
  if (installed || typeof window === "undefined") return;
  installed = true;
  window.addEventListener(
    "error",
    (event) => {
      if (event.target instanceof HTMLImageElement) handleImageError(event.target);
    },
    true
  );
};
