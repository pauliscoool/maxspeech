import { invoke } from "@tauri-apps/api/core";

/** The page is painted: Rust logs how long opening the window took ("Menu timing"). */
export function windowReady() {
  requestAnimationFrame(() => requestAnimationFrame(() => void invoke("window_ready").catch(() => {})));
}
