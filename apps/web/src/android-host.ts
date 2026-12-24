/** Android WebView host helpers. Desktop Electron keeps using neoreadDesktop. */

export type AndroidHost = {
  platform: "android";
  openExternal?: (url: string) => void;
  setAppearance?: (appearance: "light" | "dark") => void;
  writeClipboardText?: (text: string) => void;
};

declare global {
  interface Window {
    neoreadAndroid?: AndroidHost;
    __neoreadHandleBack?: () => boolean;
  }
}

const mobileListeners = new Set<() => void>();

export function isAndroidHost() {
  if (typeof window === "undefined") return false;
  return (
    window.neoreadAndroid?.platform === "android" ||
    /NeoReadAndroid/i.test(navigator.userAgent)
  );
}

/** Phone-sized touch layout: Android WebView, or a narrow coarse pointer. */
export function isMobileReader() {
  if (typeof window === "undefined") return false;
  if (isAndroidHost()) return true;
  if (typeof window.matchMedia !== "function") return false;
  return (
    window.matchMedia("(max-width: 720px)").matches &&
    window.matchMedia("(hover: none)").matches
  );
}

export function subscribeMobileReader(listener: () => void) {
  mobileListeners.add(listener);
  return () => {
    mobileListeners.delete(listener);
  };
}

function notifyMobileReader() {
  for (const listener of mobileListeners) listener();
}

function applyMobileReaderClass() {
  const root = document.documentElement;
  const mobile = isMobileReader();
  root.classList.toggle("mobile-reader", mobile);
  if (mobile) root.dataset.mobileReader = "true";
  else delete root.dataset.mobileReader;
  notifyMobileReader();
}

export function installMobileLayout() {
  applyMobileReaderClass();
  const queries =
    typeof window.matchMedia === "function"
      ? [
          window.matchMedia("(max-width: 720px)"),
          window.matchMedia("(hover: none)"),
        ]
      : [];
  const onChange = () => applyMobileReaderClass();
  for (const query of queries) query.addEventListener?.("change", onChange);
  window.addEventListener("resize", onChange);
  return () => {
    for (const query of queries)
      query.removeEventListener?.("change", onChange);
    window.removeEventListener("resize", onChange);
    document.documentElement.classList.remove("mobile-reader");
    delete document.documentElement.dataset.mobileReader;
  };
}

export function installAndroidHost() {
  const removeMobile = installMobileLayout();
  if (!isAndroidHost()) return removeMobile;
  const root = document.documentElement;
  root.dataset.platform = "android";
  root.classList.add("android-host");
  applyMobileReaderClass();
  const applySafeArea = () => {
    root.style.setProperty(
      "--android-safe-top",
      "env(safe-area-inset-top, 0px)",
    );
    root.style.setProperty(
      "--android-safe-bottom",
      "env(safe-area-inset-bottom, 0px)",
    );
  };
  applySafeArea();
  window.__neoreadHandleBack = handleAndroidBack;
  const syncAppearance = () => {
    const dark = root.classList.contains("dark");
    window.neoreadAndroid?.setAppearance?.(dark ? "dark" : "light");
  };
  syncAppearance();
  const observer = new MutationObserver(syncAppearance);
  observer.observe(root, { attributes: true, attributeFilter: ["class"] });
  return () => {
    observer.disconnect();
    delete window.__neoreadHandleBack;
    removeMobile();
  };
}

function visible(element: Element | null) {
  if (!(element instanceof HTMLElement)) return false;
  if (element.hidden || element.getAttribute("aria-hidden") === "true")
    return false;
  const style = getComputedStyle(element);
  return style.display !== "none" && style.visibility !== "hidden";
}

function dismissWithEscape() {
  document.dispatchEvent(
    new KeyboardEvent("keydown", { key: "Escape", bubbles: true }),
  );
}

export function handleAndroidBack() {
  const overlay = [
    ...document.querySelectorAll(
      '[role="dialog"], [data-slot="dialog-content"], [data-slot="alert-dialog-content"], [data-slot="popover-content"], [data-slot="dropdown-menu-content"], [data-slot="select-content"]',
    ),
  ].find(visible);
  if (overlay) {
    dismissWithEscape();
    return true;
  }
  const selection = document.querySelector(".selection-bar, .annotation-toolbar");
  if (visible(selection)) {
    dismissWithEscape();
    document.dispatchEvent(new PointerEvent("pointerdown", { bubbles: true }));
    return true;
  }
  const drawerClose = document.querySelector<HTMLElement>(
    "[data-mobile-overlay-close]",
  );
  if (drawerClose && document.querySelector("[data-mobile-overlay]")) {
    drawerClose.click();
    return true;
  }
  const libraryTab = document.getElementById("reader-library-tab");
  if (libraryTab && document.querySelector(".workspace")) {
    libraryTab.click();
    return true;
  }
  const back = document.querySelector<HTMLElement>(
    '.workspace [aria-label="返回书库"], .workspace [aria-label="Back to library"]',
  );
  if (back) {
    back.click();
    return true;
  }
  return false;
}
