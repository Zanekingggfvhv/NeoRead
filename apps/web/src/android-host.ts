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

export function isAndroidHost() {
  return (
    window.neoreadAndroid?.platform === "android" ||
    /NeoReadAndroid/i.test(navigator.userAgent)
  );
}

export function installAndroidHost() {
  if (!isAndroidHost()) return () => {};
  const root = document.documentElement;
  root.dataset.platform = "android";
  root.classList.add("android-host");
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
  };
}

function handleAndroidBack() {
  const dialog = document.querySelector(
    '[role="dialog"], [data-slot="dialog-content"], [data-slot="alert-dialog-content"]',
  );
  if (dialog) {
    document.dispatchEvent(
      new KeyboardEvent("keydown", { key: "Escape", bubbles: true }),
    );
    return true;
  }
  const libraryTab = document.getElementById("reader-library-tab");
  if (libraryTab && document.querySelector(".workspace")) {
    libraryTab.click();
    return true;
  }
  return false;
}
