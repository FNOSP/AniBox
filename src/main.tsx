import React from "react";
import ReactDOM from "react-dom/client";
import { MotionConfig } from "motion/react";
import { Root } from "./App";
import { markAppBootMounted } from "./lib/crashReport";
import { applyThemeToDocument, readStoredTheme } from "./lib/theme";
import "./components/icons/pqo.css";

// [liquid-theme] 首屏主题在 React 挂载前落到 <html data-theme>，避免刷新时闪现错误主题。
// 这里**同步**读 localStorage：晚一帧就会看到浅色一闪。
applyThemeToDocument(readStoredTheme());

ReactDOM.createRoot(document.getElementById("root") as HTMLElement).render(
  <React.StrictMode>
    <MotionConfig reducedMotion="user">
      <Root />
    </MotionConfig>
  </React.StrictMode>,
);

markAppBootMounted();
