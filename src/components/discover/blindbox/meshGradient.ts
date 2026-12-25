/* Mesh Gradient 背景层（WebGL2）
   ---------------------------------------------------------------------------
   移植自 https://shaders.paper.design/mesh-gradient
   参数取自用户给的分享链接：
     colors=afabe8,82debe,f7b1cd,d6b6ec  speed=0.96  scale=1
     distortion=0.1  swirl=0  grainMixer=0  grainOverlay=0
     offsetX=0  offsetY=0  rotation=0

   算法（源站片元着色器逐字搬过来）：
     1. 每个颜色点按 getPosition(i, t) 沿各自的李萨如轨迹游走
        a = i*.37 ; b = .6 + fract(i/3)*.9 ; c = .8 + fract((i+1)/4)
        x = sin(t*b + a) ; y = cos(t*c + a*1.5)  → 位置落在 [0,1]²
     2. 采样点按 distortion 做两层有机扰动（中心权重高、边缘归零）
     3. 按 swirl 绕中心做涡旋旋转（本例 swirl=0，代码保留）
     4. 对每个颜色点算 dist = |uv - pos|，取 pow(dist, 3.5) 的倒数做权重，
        颜色按权重加权平均 → 得到柔和的网格渐变
     5. grainMixer / grainOverlay 两个噪声项（本例都是 0，代码保留）

   与源站的差异（都是为了本页需要）：
     · 只做背景，不需要 fit/offset/rotation 那套图形定位，UV 直接用视口坐标
     · 渲染分辨率封顶 1.25 DPR（背景是柔和的渐变，不需要满 DPR）
     · 30fps 封顶 + 页面隐藏停表 —— 本页同时跑 3D 拆包舞台与流体，省合成预算
     · prefers-reduced-motion 下画一帧静态图
   --------------------------------------------------------------------------- */

const MAX_COLORS = 4;

/** 用户链接里的四个色（hex → 0..1 的 rgb） */
const PALETTE: [number, number, number][] = ["#afabe8", "#82debe", "#f7b1cd", "#d6b6ec"].map((hex) => {
  const n = parseInt(hex.slice(1), 16);
  return [((n >> 16) & 255) / 255, ((n >> 8) & 255) / 255, (n & 255) / 255] as [number, number, number];
});

const VERT = `#version 300 es
precision mediump float;
layout(location = 0) in vec4 a_position;
out vec2 v_uv;
void main() {
  gl_Position = a_position;
  v_uv = a_position.xy * 0.5 + 0.5;
}`;

const FRAG = `#version 300 es
precision mediump float;

uniform float u_time;
uniform vec4 u_colors[${MAX_COLORS}];
uniform float u_colorsCount;
uniform float u_distortion;
uniform float u_swirl;
uniform float u_grainMixer;
uniform float u_grainOverlay;
uniform float u_speed;

in vec2 v_uv;
out vec4 fragColor;

vec2 rotate(vec2 uv, float th) {
  return mat2(cos(th), sin(th), -sin(th), cos(th)) * uv;
}

float hash21(vec2 p) {
  p = fract(p * vec2(0.3183099, 0.3678794)) + 0.1;
  p += dot(p, p + 19.19);
  return fract(p.x * p.y);
}

float valueNoise(vec2 st) {
  vec2 i = floor(st);
  vec2 f = fract(st);
  float a = hash21(i);
  float b = hash21(i + vec2(1.0, 0.0));
  float c = hash21(i + vec2(0.0, 1.0));
  float d = hash21(i + vec2(1.0, 1.0));
  vec2 u = f * f * (3.0 - 2.0 * f);
  float x1 = mix(a, b, u.x);
  float x2 = mix(c, d, u.x);
  return mix(x1, x2, u.y);
}

float noise(vec2 n, vec2 seedOffset) {
  return valueNoise(n + seedOffset);
}

vec2 getPosition(int i, float t) {
  float a = float(i) * .37;
  float b = .6 + fract(float(i) / 3.) * .9;
  float c = .8 + fract(float(i + 1) / 4.);
  float x = sin(t * b + a);
  float y = cos(t * c + a * 1.5);
  return .5 + .5 * vec2(x, y);
}

void main() {
  vec2 uv = v_uv;
  vec2 grainUV = uv * 1000.;

  float mixerGrain = 0.;
  if (u_grainMixer > 0.) {
    mixerGrain = .4 * u_grainMixer * (noise(grainUV, vec2(0.)) - .5);
  }

  const float firstFrameOffset = 41.5;
  float t = .5 * (u_time * u_speed + firstFrameOffset);

  float radius = smoothstep(0., 1., length(uv - .5));
  float center = 1. - radius;
  for (float i = 1.; i <= 2.; i++) {
    uv.x += u_distortion * center / i * sin(t + i * .4 * smoothstep(.0, 1., uv.y)) * cos(.2 * t + i * 2.4 * smoothstep(.0, 1., uv.y));
    uv.y += u_distortion * center / i * cos(t + i * 2. * smoothstep(.0, 1., uv.x));
  }

  vec2 uvRotated = uv;
  uvRotated -= vec2(.5);
  float angle = 3. * u_swirl * radius;
  uvRotated = rotate(uvRotated, -angle);
  uvRotated += vec2(.5);

  vec3 color = vec3(0.);
  float opacity = 0.;
  float totalWeight = 0.;

  for (int i = 0; i < ${MAX_COLORS}; i++) {
    if (i >= int(u_colorsCount)) break;
    vec2 pos = getPosition(i, t) + mixerGrain;
    vec3 colorFraction = u_colors[i].rgb * u_colors[i].a;
    float opacityFraction = u_colors[i].a;
    float dist = length(uvRotated - pos);
    dist = pow(dist, 3.5);
    float weight = 1. / (dist + 1e-3);
    color += colorFraction * weight;
    opacity += opacityFraction * weight;
    totalWeight += weight;
  }

  color /= max(1e-4, totalWeight);
  opacity /= max(1e-4, totalWeight);

  if (u_grainOverlay > 0.) {
    float grainOverlay = valueNoise(rotate(grainUV, 1.) + vec2(3.));
    grainOverlay = mix(grainOverlay, valueNoise(rotate(grainUV, 2.) + vec2(-1.)), .5);
    grainOverlay = pow(grainOverlay, 1.3);
    float grainOverlayV = grainOverlay * 2. - 1.;
    vec3 grainOverlayColor = vec3(step(0., grainOverlayV));
    float grainOverlayStrength = (u_grainOverlay <= 1. ? u_grainOverlay : sqrt(u_grainOverlay)) * abs(grainOverlayV);
    grainOverlayStrength = pow(grainOverlayStrength, .8);
    color = mix(color, grainOverlayColor, min(1., .35 * grainOverlayStrength));
    opacity += .5 * grainOverlayStrength;
  }
  opacity = clamp(opacity, 0., 1.);

  fragColor = vec4(color, opacity);
}`;

export type MeshGradientLayer = {
  destroy: () => void;
  /** 运行中换色板（入口卡片按主题色动态取色用）。传 null 恢复默认四色。 */
  setPalette: (hexes: string[] | null) => void;
  /** 动态启停渲染循环（切页/隐藏时真正取消 rAF，零空转） */
  setActive: (active: boolean) => void;
  /** 测试用：读回中心像素，确认真的画出了东西 */
  sample: () => { r: number; g: number; b: number } | null;
};

/** hex → 0..1 的 rgb 三元组 */
function hexToRgb(hex: string): [number, number, number] | null {
  const m = /^#?([\da-f]{6})$/i.exec(hex.trim());
  if (!m) return null;
  const n = parseInt(m[1], 16);
  return [((n >> 16) & 255) / 255, ((n >> 8) & 255) / 255, (n & 255) / 255];
}

/* 参数（与用户链接一致） */
const SPEED = 0.96;
const DISTORTION = 0.1;
const SWIRL = 0;
const GRAIN_MIXER = 0;
const GRAIN_OVERLAY = 0;

/** 背景是柔和渐变，不需要满分辨率；限制物理像素上限并由硬件双线性放大，大幅降低 GPU 片元开销 */
const MAX_DPR = 1;
const MAX_PIXELS = 420 * 260;
/** 30fps 足够（颜色点移动很慢），与 240Hz 的拆包舞台错开 */
const FRAME_MS = 1000 / 30;

export function createMeshGradient(
  canvas: HTMLCanvasElement,
  paletteHexes?: string[],
): MeshGradientLayer {
  /* 调用方给的色板（入口卡片按主题色动态取色）。不足 4 色就循环补齐，
     非法 hex 直接丢弃；全部非法则退回默认四色。 */
  const custom = (paletteHexes ?? [])
    .map(hexToRgb)
    .filter((c): c is [number, number, number] => c !== null);
  const palette = custom.length > 0 ? custom : PALETTE;

  const gl = canvas.getContext("webgl2", {
    alpha: false,
    antialias: false,
    depth: false,
    stencil: false,
    powerPreference: "low-power",
  });
  if (!gl) {
    // 没有 WebGL2 时退回一个静态渐变底，页面不至于白屏
    const c2 = canvas.getContext("2d");
    if (c2) {
      const toCss = (c: [number, number, number]) =>
        `rgb(${Math.round(c[0] * 255)} ${Math.round(c[1] * 255)} ${Math.round(c[2] * 255)})`;
      const g = c2.createLinearGradient(0, 0, canvas.width, canvas.height);
      for (let i = 0; i < 4; i++) {
        g.addColorStop(i / 3, toCss(palette[i % palette.length]));
      }
      c2.fillStyle = g;
      c2.fillRect(0, 0, canvas.width, canvas.height);
    }
    return { destroy() {}, setPalette() {}, setActive() {}, sample: () => null };
  }

  /* ------------------------------------------------------------ 编译 shader -- */
  function compile(type: number, src: string): WebGLShader | null {
    const sh = gl!.createShader(type);
    if (!sh) return null;
    gl!.shaderSource(sh, src);
    gl!.compileShader(sh);
    if (!gl!.getShaderParameter(sh, gl!.COMPILE_STATUS)) {
      console.error("[mesh] shader compile failed:", gl!.getShaderInfoLog(sh));
      gl!.deleteShader(sh);
      return null;
    }
    return sh;
  }

  const vs = compile(gl.VERTEX_SHADER, VERT);
  const fs = compile(gl.FRAGMENT_SHADER, FRAG);
  if (!vs || !fs) {
    if (vs) gl.deleteShader(vs);
    if (fs) gl.deleteShader(fs);
    return { destroy() {}, setPalette() {}, setActive() {}, sample: () => null };
  }

  const prog = gl.createProgram();
  if (!prog) {
    gl.deleteShader(vs);
    gl.deleteShader(fs);
    return { destroy() {}, setPalette() {}, setActive() {}, sample: () => null };
  }
  gl.attachShader(prog, vs);
  gl.attachShader(prog, fs);
  gl.linkProgram(prog);
  if (!gl.getProgramParameter(prog, gl.LINK_STATUS)) {
    console.error("[mesh] program link failed:", gl.getProgramInfoLog(prog));
    gl.deleteProgram(prog);
    gl.deleteShader(vs);
    gl.deleteShader(fs);
    return { destroy() {}, setPalette() {}, setActive() {}, sample: () => null };
  }
  gl.useProgram(prog);

  /* --------------------------------------------------------------- 顶点缓冲 -- */
  // 覆盖全屏的两个三角形
  const verts = new Float32Array([
    -1, -1, 1, -1, -1, 1,
    -1, 1, 1, -1, 1, 1,
  ]);
  const vbo = gl.createBuffer();
  gl.bindBuffer(gl.ARRAY_BUFFER, vbo);
  gl.bufferData(gl.ARRAY_BUFFER, verts, gl.STATIC_DRAW);
  const aPos = gl.getAttribLocation(prog, "a_position");
  gl.enableVertexAttribArray(aPos);
  gl.vertexAttribPointer(aPos, 2, gl.FLOAT, false, 0, 0);

  /* --------------------------------------------------------------- uniforms -- */
  const uTime = gl.getUniformLocation(prog, "u_time");
  const uColors = gl.getUniformLocation(prog, "u_colors");
  const uColorsCount = gl.getUniformLocation(prog, "u_colorsCount");
  const uDistortion = gl.getUniformLocation(prog, "u_distortion");
  const uSwirl = gl.getUniformLocation(prog, "u_swirl");
  const uGrainMixer = gl.getUniformLocation(prog, "u_grainMixer");
  const uGrainOverlay = gl.getUniformLocation(prog, "u_grainOverlay");
  const uSpeed = gl.getUniformLocation(prog, "u_speed");

  // 颜色以 vec4(r,g,b,a) 上传；源站用 alpha 做权重，这里全部给 1
  const colorData = new Float32Array(MAX_COLORS * 4);
  const uploadPalette = (colors: [number, number, number][]) => {
    for (let i = 0; i < MAX_COLORS; i++) {
      const c = colors[i % colors.length];
      colorData[i * 4] = c[0];
      colorData[i * 4 + 1] = c[1];
      colorData[i * 4 + 2] = c[2];
      colorData[i * 4 + 3] = 1;
    }
    gl!.uniform4fv(uColors, colorData);
  };
  uploadPalette(palette);
  gl.uniform1f(uColorsCount, MAX_COLORS);
  gl.uniform1f(uDistortion, DISTORTION);
  gl.uniform1f(uSwirl, SWIRL);
  gl.uniform1f(uGrainMixer, GRAIN_MIXER);
  gl.uniform1f(uGrainOverlay, GRAIN_OVERLAY);
  gl.uniform1f(uSpeed, SPEED);

  /* ------------------------------------------------------------------ 渲染 -- */
  let w = 0;
  let h = 0;
  let rafId = 0;
  let lastMs = 0;
  let elapsedMs = 0;
  let destroyed = false;
  let externalActive = true;
  let inViewport = true;
  let docVisible = !document.hidden;
  let winFocused = typeof document.hasFocus === "function" ? document.hasFocus() : true;
  let contextLost = false;

  const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)").matches;

  function shouldAnimate() {
    return (
      !destroyed &&
      !contextLost &&
      !reducedMotion &&
      externalActive &&
      inViewport &&
      docVisible &&
      winFocused &&
      w > 0 &&
      h > 0
    );
  }

  function stopLoop() {
    if (rafId) {
      cancelAnimationFrame(rafId);
      rafId = 0;
    }
    lastMs = 0;
  }

  function syncLoop() {
    if (shouldAnimate()) {
      if (!rafId) {
        lastMs = 0;
        rafId = requestAnimationFrame(tick);
      }
    } else {
      stopLoop();
    }
  }

  function resize() {
    const rect = canvas.getBoundingClientRect();
    if (rect.width < 1 || rect.height < 1) {
      w = 0;
      h = 0;
      stopLoop();
      return;
    }
    const dpr = Math.min(MAX_DPR, window.devicePixelRatio || 1);
    let cw = Math.max(1, Math.round(rect.width * dpr));
    let ch = Math.max(1, Math.round(rect.height * dpr));
    const pixels = cw * ch;
    if (pixels > MAX_PIXELS) {
      const s = Math.sqrt(MAX_PIXELS / pixels);
      cw = Math.max(1, Math.round(cw * s));
      ch = Math.max(1, Math.round(ch * s));
    }
    if (cw === w && ch === h) return;
    w = cw;
    h = ch;
    canvas.width = w;
    canvas.height = h;
    gl!.viewport(0, 0, w, h);
  }

  function drawAt(seconds: number) {
    if (!gl || destroyed || w <= 0 || h <= 0) return;
    gl.uniform1f(uTime, seconds);
    gl.drawArrays(gl.TRIANGLES, 0, 6);
  }

  function tick(nowMs: number) {
    rafId = 0;
    if (!shouldAnimate()) return;
    if (nowMs - lastMs >= FRAME_MS - 1) {
      // 用累计时间而不是绝对时间：页面隐藏/恢复时动画不会瞬移
      if (lastMs) elapsedMs += Math.min(120, nowMs - lastMs);
      lastMs = nowMs;
      drawAt(elapsedMs / 1000);
    }
    rafId = requestAnimationFrame(tick);
  }

  resize();
  const ro = new ResizeObserver(() => {
    resize();
    if (w > 0 && h > 0) drawAt(elapsedMs / 1000);
    syncLoop();
  });
  ro.observe(canvas);

  const io =
    typeof IntersectionObserver !== "undefined"
      ? new IntersectionObserver(([entry]) => {
          inViewport = entry ? entry.isIntersecting : true;
          syncLoop();
        })
      : null;
  io?.observe(canvas);

  if (reducedMotion) {
    drawAt(12.7);
  } else {
    drawAt(0);
    syncLoop();
  }

  const onVisibility = () => {
    docVisible = !document.hidden;
    syncLoop();
  };
  const onFocus = () => {
    winFocused = true;
    syncLoop();
  };
  const onBlur = () => {
    winFocused = false;
    syncLoop();
  };
  const onContextLost = (e: Event) => {
    e.preventDefault();
    contextLost = true;
    stopLoop();
  };
  document.addEventListener("visibilitychange", onVisibility);
  window.addEventListener("focus", onFocus);
  window.addEventListener("blur", onBlur);
  canvas.addEventListener("webglcontextlost", onContextLost);

  return {
    destroy() {
      destroyed = true;
      stopLoop();
      ro.disconnect();
      io?.disconnect();
      document.removeEventListener("visibilitychange", onVisibility);
      window.removeEventListener("focus", onFocus);
      window.removeEventListener("blur", onBlur);
      canvas.removeEventListener("webglcontextlost", onContextLost);
      if (!contextLost) {
        gl.deleteProgram(prog);
        gl.deleteShader(vs);
        gl.deleteShader(fs);
        gl.deleteBuffer(vbo);
        gl.getExtension("WEBGL_lose_context")?.loseContext();
      }
      canvas.width = 0;
      canvas.height = 0;
    },
    setActive(active) {
      if (destroyed || externalActive === active) return;
      externalActive = active;
      if (active) {
        resize();
        if (w > 0 && h > 0) drawAt(elapsedMs / 1000);
      }
      syncLoop();
    },
    setPalette(hexes) {
      if (destroyed) return;
      const next = (hexes ?? []).map(hexToRgb).filter((c): c is [number, number, number] => c !== null);
      uploadPalette(next.length > 0 ? next : PALETTE);
      // 立即重画一帧，否则 reduced-motion 下要等下次 resize 才看到新色
      drawAt(elapsedMs / 1000 || 12.7);
    },
    sample() {
      if (destroyed || !w || !h) return null;
      const px = new Uint8Array(4);
      gl.readPixels(Math.floor(w / 2), Math.floor(h / 2), 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, px);
      return { r: px[0], g: px[1], b: px[2] };
    },
  };
}
