// main.tsx —— fpk 网页端入口。
// 主题预置在 index.html 内联脚本完成（首帧不闪错主题）。
import React from "react";
import { createRoot } from "react-dom/client";
import { MotionConfig } from "motion/react";
import { WebApp } from "./App";
import "./components/icons/pqo.css";
import "./styles/index.css";
// [lc-2569] 大屏适配单独 import：CSS 规定 @import 必须在所有规则之前，
// 从 index.css 长链末尾引入有被静默丢弃的先例（lc-2154），这里显式引入兜底。
import "./styles/63-large-screen.css";
import "./styles/64-discover-web.css";
import "./styles/65-settings-web.css";

const root = createRoot(document.getElementById("root")!);
root.render(
  <React.StrictMode>
    <MotionConfig reducedMotion="user">
      <WebApp />
    </MotionConfig>
  </React.StrictMode>,
);
