// main.tsx —— fpk 网页端入口。
// 主题预置在 index.html 内联脚本完成（首帧不闪错主题）。
import React from "react";
import { createRoot } from "react-dom/client";
import { MotionConfig } from "motion/react";
import { WebApp } from "./App";
import "./components/icons/pqo.css";
import "./styles/index.css";

const root = createRoot(document.getElementById("root")!);
root.render(
  <React.StrictMode>
    <MotionConfig reducedMotion="user">
      <WebApp />
    </MotionConfig>
  </React.StrictMode>,
);
