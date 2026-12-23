// @vitest-environment jsdom
import { afterEach, expect, it } from "vitest";
import { handleAndroidBack, isMobileReader } from "./android-host";

afterEach(() => {
  document.body.innerHTML = "";
  document.documentElement.className = "";
  delete window.neoreadAndroid;
  delete window.__neoreadHandleBack;
});

it("treats the Android host as a mobile reader", () => {
  window.neoreadAndroid = { platform: "android" };
  expect(isMobileReader()).toBe(true);
});

it("closes an open dialog before leaving the reader", () => {
  document.body.innerHTML = `
    <div class="workspace">
      <button aria-label="返回书库">back</button>
    </div>
    <div role="dialog">settings</div>
  `;
  let escaped = false;
  document.addEventListener(
    "keydown",
    (event) => {
      if (event.key === "Escape") escaped = true;
    },
    { once: true },
  );
  expect(handleAndroidBack()).toBe(true);
  expect(escaped).toBe(true);
});

it("closes a mobile drawer before returning to the library", () => {
  document.body.innerHTML = `
    <div class="workspace" data-mobile-overlay>
      <button data-mobile-overlay-close id="close-drawer">close</button>
      <button aria-label="返回书库" id="back">back</button>
    </div>
  `;
  let closed = false;
  document.getElementById("close-drawer")!.addEventListener("click", () => {
    closed = true;
  });
  expect(handleAndroidBack()).toBe(true);
  expect(closed).toBe(true);
});
