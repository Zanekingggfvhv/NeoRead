import { useSyncExternalStore } from "react";
import { isMobileReader, subscribeMobileReader } from "./android-host";

export function useMobileReader() {
  return useSyncExternalStore(
    subscribeMobileReader,
    isMobileReader,
    () => false,
  );
}
