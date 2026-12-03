import { handleImageError, IMAGE_PLACEHOLDER, MAX_IMAGE_RETRIES, stripRetryParam } from "./imageFallback";

const runNow = (fn: () => void) => fn();

describe("handleImageError", () => {
  it("retries a failed server image with a cache-busting parameter, then shows the placeholder", () => {
    const img = document.createElement("img");
    img.src = "https://domaines.gov.mr/api/assets/logo.png";

    for (let i = 1; i <= MAX_IMAGE_RETRIES; i++) {
      handleImageError(img, runNow);
      expect(img.src).toContain("/api/assets/logo.png?_retry=");
      expect(img.dataset.imgRetry).toBe(String(i));
    }

    handleImageError(img, runNow);
    expect(img.src).toBe(IMAGE_PLACEHOLDER);
    expect(img.classList.contains("img-unavailable")).toBe(true);

    // The placeholder itself never loops.
    handleImageError(img, runNow);
    expect(img.src).toBe(IMAGE_PLACEHOLDER);
  });

  it("gives a new image on the same element its own retries", () => {
    const img = document.createElement("img");
    img.src = "https://domaines.gov.mr/api/assets/a.png";
    for (let i = 0; i <= MAX_IMAGE_RETRIES; i++) handleImageError(img, runNow);
    expect(img.src).toBe(IMAGE_PLACEHOLDER);

    img.src = "https://domaines.gov.mr/api/assets/b.png";
    handleImageError(img, runNow);
    expect(img.src).toContain("/api/assets/b.png?_retry=");
  });

  it("does not retry if the image was replaced before the retry ran", () => {
    const img = document.createElement("img");
    img.src = "https://domaines.gov.mr/api/assets/a.png";
    let pending: (() => void) | null = null;
    handleImageError(img, (fn) => (pending = fn));
    img.src = "https://domaines.gov.mr/api/assets/other.png";
    pending!();
    expect(img.src).toBe("https://domaines.gov.mr/api/assets/other.png");
  });

  it("does not retry data: images, it shows the placeholder", () => {
    const img = document.createElement("img");
    img.src = "data:image/png;base64,broken";
    handleImageError(img, runNow);
    expect(img.src).toBe(IMAGE_PLACEHOLDER);
  });

  it("strips only the retry parameter", () => {
    expect(stripRetryParam("https://x.mr/a.png?v=1&_retry=2-123")).toBe("https://x.mr/a.png?v=1");
  });
});
