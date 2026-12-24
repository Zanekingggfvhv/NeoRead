import {
  useLayoutEffect,
  useRef,
  useState,
  type ReactNode,
  type RefObject,
} from "react";
import type { SelectionAnchor } from "@neoread/core";
import { t } from "./i18n";

export function toolbarPosition(
  anchor: SelectionAnchor,
  pane: { left: number; top: number; right: number; bottom: number },
  size: { width: number; height: number },
) {
  const mobile = document.documentElement.classList.contains("mobile-reader");
  const gap = mobile ? 28 : 10;
  const inset = mobile ? 12 : 8;
  const view = window.visualViewport;
  const viewLeft = view ? view.offsetLeft : 0;
  const viewTop = view ? view.offsetTop : 0;
  const viewRight = view ? view.offsetLeft + view.width : window.innerWidth;
  const viewBottom = view ? view.offsetTop + view.height : window.innerHeight;
  const leftBound = Math.max(pane.left, viewLeft);
  const rightBound = Math.min(pane.right, viewRight);
  const topBound = Math.max(pane.top, viewTop);
  const bottomBound = Math.min(pane.bottom, viewBottom);
  const left = Math.max(
    leftBound + inset,
    Math.min(anchor.x - size.width / 2, rightBound - size.width - inset),
  );
  const below = anchor.bottom + gap;
  const top = Math.max(
    topBound + inset,
    Math.min(
      below + size.height <= bottomBound - inset
        ? below
        : anchor.top - gap - size.height,
      bottomBound - size.height - inset,
    ),
  );
  return { left: left - pane.left, top: top - pane.top };
}
export function SelectionToolbar({
  anchor,
  pane,
  children,
  label = t("选中文字操作"),
}: {
  anchor: SelectionAnchor;
  pane: RefObject<HTMLDivElement | null>;
  children: ReactNode;
  label?: string;
}) {
  const bar = useRef<HTMLDivElement>(null);
  const [position, setPosition] = useState<{ left: number; top: number }>();
  useLayoutEffect(() => {
    if (!bar.current || !pane.current) return;
    const update = () => {
      if (bar.current && pane.current)
        setPosition(
          toolbarPosition(
            anchor,
            pane.current.getBoundingClientRect(),
            bar.current.getBoundingClientRect(),
          ),
        );
    };
    update();
    const observer = new ResizeObserver(update);
    observer.observe(pane.current);
    observer.observe(bar.current);
    window.addEventListener("resize", update);
    return () => {
      observer.disconnect();
      window.removeEventListener("resize", update);
    };
  }, [anchor, pane]);
  return (
    <div
      ref={bar}
      className="selection-bar"
      role="toolbar"
      aria-label={label}
      style={{ ...position, visibility: position ? "visible" : "hidden" }}
      onMouseDown={(event) => event.preventDefault()}
    >
      {children}
    </div>
  );
}
