import React from "react";
import ReactDOM from "react-dom/client";
import { getCurrentWindow } from "@tauri-apps/api/window";
import { followLanguage, loadLanguage } from "./lib/i18n";
import { detectOs } from "./lib/platform";
import "./index.css";

// Mark window role before first paint so CSS can keep overlay clear
// and paint solid chrome only for shell/onboarding.
let label = "shell";
try {
  const fromQuery = new URLSearchParams(window.location.search).get("window");
  label = fromQuery || getCurrentWindow().label;
} catch {
  label = "shell";
}
document.documentElement.setAttribute("data-window", label);
document.documentElement.setAttribute("data-os", detectOs());

const root = document.getElementById("root")!;
const language = loadLanguage();
followLanguage();

// Overlay must stay a tiny bundle — importing App/Shell here would boot
// every settings page inside the hidden listening WebView.
if (label === "overlay") {
  void Promise.all([import("./windows/Overlay"), language]).then(([{ default: Overlay }]) => {
    ReactDOM.createRoot(root).render(<Overlay />);
  });
} else if (label === "autocorrect-chip") {
  void Promise.all([import("./windows/AutocorrectChip"), language]).then(([{ default: Chip }]) => {
    ReactDOM.createRoot(root).render(<Chip />);
  });
} else if (label === "enhancer") {
  void Promise.all([import("./windows/Enhancer"), language]).then(([{ default: Enhancer }]) => {
    ReactDOM.createRoot(root).render(<Enhancer />);
  });
} else {
  void Promise.all([import("./App"), language]).then(([{ default: App }]) => {
    ReactDOM.createRoot(root).render(
      <React.StrictMode>
        <App />
      </React.StrictMode>,
    );
  });
}
