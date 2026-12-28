/**
 * 桌面端首页轮播 WebGL 水波纹幕布转场背景（1:1 移植自 banner_ripple_transition.frag）：
 * - 静止停留时展示常规背景层（0% GPU/CPU 开销，完整保留现有 Ken Burns 呼吸与暗角羽化）；
 * - 切页期间（默认 900ms）自动唤起 WebGL <canvas> 硬件渲染双频正弦水波纹幕布 + 反向折射畸变 + 冷白高光；
 * - 若 WebGL 不可用、开启减弱动效或图片纹理加载异常，自动静默回退为平滑淡入，绝不黑屏或报错。
 */

import { useEffect, useRef, useState } from "react";

const VERTEX_SHADER_SRC = `
attribute vec2 aPosition;
attribute vec2 aTexCoord;
varying vec2 vUv;

void main() {
  vUv = aTexCoord;
  gl_Position = vec4(aPosition, 0.0, 1.0);
}
`;

const FRAGMENT_SHADER_SRC = `
precision highp float;

uniform vec2 uSize;
uniform vec2 uFromSize;
uniform vec2 uToSize;
uniform vec4 uFromTransform;
uniform float uProgress;
uniform float uDirection;
uniform sampler2D uFromImage;
uniform sampler2D uToImage;

varying vec2 vUv;

vec2 coverUv(vec2 uv, vec2 canvasSize, vec2 imageSize) {
  float canvasAspect = canvasSize.x / max(canvasSize.y, 1.0);
  float imageAspect = imageSize.x / max(imageSize.y, 1.0);
  vec2 scale = vec2(1.0);
  if (imageAspect > canvasAspect) {
    scale.x = canvasAspect / imageAspect;
  } else {
    scale.y = imageAspect / canvasAspect;
  }
  // 与 CSS background-position: center 22% 严格数学等价，消除切换结束时的纵向跳变
  return vec2(
    (uv.x * scale.x) + (0.5 * (1.0 - scale.x)),
    (uv.y * scale.y) + (0.22 * (1.0 - scale.y))
  );
}

// 将 CSS Ken Burns 实时变换 (scaleX, scaleY, shiftX, shiftY) 精确逆映射到旧图 UV，
// 消除切页启动瞬间旧图从 Ken Burns 偏移位置猛然跳回原点的纵向/缩放抖动。
vec2 applyCssTransformInv(vec2 uv, vec4 tf) {
  return ((uv - 0.5 - tf.zw) / max(tf.xy, vec2(0.001))) + 0.5;
}

void main() {
  vec2 uv = vUv;
  float progress = clamp(uProgress, 0.0, 1.0);
  float eased = (progress * progress) * (3.0 - (2.0 * progress));
  float fromRight = uDirection > 0.0 ? 1.0 : 0.0;
  float axis = fromRight > 0.5 ? (1.0 - uv.x) : uv.x;

  float verticalWave = sin(((uv.y * 3.2) + (eased * 1.4)) * 6.28318) * 0.03;
  verticalWave += sin(((uv.y * 7.4) - (eased * 2.1)) * 6.28318) * 0.012;

  float front = (eased * 1.18) - 0.09;
  float boundary = axis + verticalWave;
  float waveWidth = 0.135;

  float reveal = 1.0 - smoothstep(front - waveWidth, front + waveWidth, boundary);
  float edge = 1.0 - smoothstep(0.0, waveWidth * 1.85, abs(boundary - front));
  float rippleLife = smoothstep(0.0, 0.08, progress) * (1.0 - smoothstep(0.94, 1.0, progress));

  float edgeWave = sin(((boundary - front) * 70.0) + (uv.y * 18.0)) * edge;
  float signedDirection = fromRight > 0.5 ? -1.0 : 1.0;
  vec2 distortion = vec2(
    signedDirection * ((edgeWave * 0.018) + (edge * 0.006)),
    (cos(((boundary - front) * 52.0) + (uv.y * 13.0)) * edge) * 0.01
  ) * rippleLife;

  vec2 fromOrigUv = applyCssTransformInv(uv + (distortion * 1.45), uFromTransform);
  vec2 fromUv = clamp(coverUv(fromOrigUv, uSize, uFromSize), 0.0, 1.0);
  vec2 toUv = clamp(coverUv(uv - (distortion * 0.88), uSize, uToSize), 0.0, 1.0);

  vec4 fromColor = texture2D(uFromImage, fromUv);
  vec4 toColor = texture2D(uToImage, toUv);

  float blend = clamp(max(reveal, smoothstep(0.94, 1.0, progress)), 0.0, 1.0);
  vec3 rgb = mix(fromColor.rgb, toColor.rgb, blend);

  float highlight = edge * rippleLife;
  rgb += vec3(0.18, 0.22, 0.24) * highlight;
  rgb = mix(rgb, rgb * 0.88, highlight * 0.38);
  gl_FragColor = vec4(clamp(rgb, 0.0, 1.0), 1.0);
}
`;

// 轻量图片解码缓存（上限 24 张），确保相邻轮播切页 0ms 命中纹理
const MAX_CACHED_IMAGES = 24;
const imageCache = new Map<string, HTMLImageElement>();
const inflightLoads = new Map<string, Promise<HTMLImageElement | null>>();

function loadRippleImage(url: string): Promise<HTMLImageElement | null> {
  if (!url) return Promise.resolve(null);
  const hit = imageCache.get(url);
  if (hit && hit.complete && hit.naturalWidth > 0) {
    return Promise.resolve(hit);
  }
  const pending = inflightLoads.get(url);
  if (pending) return pending;

  const task = new Promise<HTMLImageElement | null>((resolve) => {
    if (typeof Image === "undefined") {
      resolve(null);
      return;
    }
    const img = new Image();
    img.crossOrigin = "anonymous";
    img.decoding = "async";
    const finish = (ok: boolean) => {
      inflightLoads.delete(url);
      if (ok && img.naturalWidth > 0) {
        if (imageCache.size >= MAX_CACHED_IMAGES) {
          const oldest = imageCache.keys().next().value;
          if (oldest) imageCache.delete(oldest);
        }
        imageCache.set(url, img);
        resolve(img);
      } else {
        resolve(null);
      }
    };
    img.onload = () => finish(true);
    img.onerror = () => finish(false);
    img.src = url;
    if (img.complete && img.naturalWidth > 0) finish(true);
  });

  inflightLoads.set(url, task);
  return task;
}

/** 后台静默预热即将切换的剧照，保证水波纹切页首帧 0ms 命中 */
export function prefetchRippleImage(url: string): void {
  if (!url || imageCache.has(url) || inflightLoads.has(url)) return;
  void loadRippleImage(url);
}

interface GlResources {
  gl: WebGLRenderingContext;
  program: WebGLProgram;
  buffer: WebGLBuffer;
  texFrom: WebGLTexture;
  texTo: WebGLTexture;
  aPosition: number;
  aTexCoord: number;
  uSize: WebGLUniformLocation | null;
  uFromSize: WebGLUniformLocation | null;
  uToSize: WebGLUniformLocation | null;
  uFromTransform: WebGLUniformLocation | null;
  uProgress: WebGLUniformLocation | null;
  uDirection: WebGLUniformLocation | null;
  uFromImage: WebGLUniformLocation | null;
  uToImage: WebGLUniformLocation | null;
}

function compileShader(gl: WebGLRenderingContext, type: number, src: string): WebGLShader | null {
  const shader = gl.createShader(type);
  if (!shader) return null;
  gl.shaderSource(shader, src);
  gl.compileShader(shader);
  if (!gl.getShaderParameter(shader, gl.COMPILE_STATUS)) {
    gl.deleteShader(shader);
    return null;
  }
  return shader;
}

function createGlResources(canvas: HTMLCanvasElement): GlResources | null {
  // 声明 low-power 避免 7 秒自动轮播在双显卡笔记本频繁拉起独显，降低功耗与切换微卡顿
  const gl = canvas.getContext("webgl", {
    alpha: false,
    antialias: false,
    depth: false,
    stencil: false,
    preserveDrawingBuffer: false,
    powerPreference: "low-power",
  });
  if (!gl) return null;

  const vs = compileShader(gl, gl.VERTEX_SHADER, VERTEX_SHADER_SRC);
  const fs = compileShader(gl, gl.FRAGMENT_SHADER, FRAGMENT_SHADER_SRC);
  if (!vs || !fs) {
    if (vs) gl.deleteShader(vs);
    if (fs) gl.deleteShader(fs);
    return null;
  }

  const program = gl.createProgram();
  if (!program) return null;
  gl.attachShader(program, vs);
  gl.attachShader(program, fs);
  gl.linkProgram(program);
  gl.deleteShader(vs);
  gl.deleteShader(fs);

  if (!gl.getProgramParameter(program, gl.LINK_STATUS)) {
    gl.deleteProgram(program);
    return null;
  }

  const buffer = gl.createBuffer();
  const texFrom = gl.createTexture();
  const texTo = gl.createTexture();
  if (!buffer || !texFrom || !texTo) {
    if (buffer) gl.deleteBuffer(buffer);
    if (texFrom) gl.deleteTexture(texFrom);
    if (texTo) gl.deleteTexture(texTo);
    gl.deleteProgram(program);
    return null;
  }

  // 全屏四边形（位置 x,y + 纹理坐标 u,v，其中 v=0 为顶部，与原版着色器一致）
  const quad = new Float32Array([
    -1, -1, 0, 1,
     1, -1, 1, 1,
    -1,  1, 0, 0,
     1,  1, 1, 0,
  ]);
  gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
  gl.bufferData(gl.ARRAY_BUFFER, quad, gl.STATIC_DRAW);

  const initTex = (tex: WebGLTexture) => {
    gl.bindTexture(gl.TEXTURE_2D, tex);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
  };
  initTex(texFrom);
  initTex(texTo);

  return {
    gl,
    program,
    buffer,
    texFrom,
    texTo,
    aPosition: gl.getAttribLocation(program, "aPosition"),
    aTexCoord: gl.getAttribLocation(program, "aTexCoord"),
    uSize: gl.getUniformLocation(program, "uSize"),
    uFromSize: gl.getUniformLocation(program, "uFromSize"),
    uToSize: gl.getUniformLocation(program, "uToSize"),
    uFromTransform: gl.getUniformLocation(program, "uFromTransform"),
    uProgress: gl.getUniformLocation(program, "uProgress"),
    uDirection: gl.getUniformLocation(program, "uDirection"),
    uFromImage: gl.getUniformLocation(program, "uFromImage"),
    uToImage: gl.getUniformLocation(program, "uToImage"),
  };
}

function disposeGlResources(res: GlResources | null) {
  if (!res) return;
  const { gl } = res;
  gl.deleteTexture(res.texFrom);
  gl.deleteTexture(res.texTo);
  gl.deleteBuffer(res.buffer);
  gl.deleteProgram(res.program);
}

function sampleMediaTransform(el: HTMLDivElement | null): [number, number, number, number] {
  if (!el || typeof window === "undefined") return [1, 1, 0, 0];
  const w = el.offsetWidth;
  const h = el.offsetHeight;
  if (w <= 0 || h <= 0) return [1, 1, 0, 0];
  const tf = window.getComputedStyle(el).transform;
  if (!tf || tf === "none") return [1, 1, 0, 0];
  try {
    const m = new DOMMatrixReadOnly(tf);
    const sx = Number.isFinite(m.a) && m.a > 0.1 ? m.a : 1;
    const sy = Number.isFinite(m.d) && m.d > 0.1 ? m.d : 1;
    const shiftX = Number.isFinite(m.e) ? m.e / w : 0;
    const shiftY = Number.isFinite(m.f) ? m.f / h : 0;
    return [sx, sy, shiftX, shiftY];
  } catch {
    return [1, 1, 0, 0];
  }
}

export function HeroRippleBackdrop({
  activeSrc,
  direction,
  hasSwapped,
  transitionKey,
  reduced = false,
  simpleFade = false,
  durationMs = 900,
}: {
  activeSrc: string;
  direction: 1 | -1;
  hasSwapped: boolean;
  transitionKey: number;
  reduced?: boolean;
  /** 缩小羽化停泊态启用纯 CSS 双槽柔滑淡入，避免 WebGL <canvas> 嵌在 mask-composite 离屏合成层内引发 Windows DirectComposition 频闪 */
  simpleFade?: boolean;
  durationMs?: number;
}) {
  const containerRef = useRef<HTMLDivElement | null>(null);
  const mediaRef = useRef<HTMLDivElement | null>(null);
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const glRef = useRef<GlResources | null>(null);
  const rafRef = useRef<number | null>(null);
  const fadeTimerRef = useRef<number | null>(null);
  const prevSrcRef = useRef<string>("");
  const ripplingRef = useRef(false);
  const simpleFadeRef = useRef(simpleFade);
  simpleFadeRef.current = simpleFade;

  const [displaySrc, setDisplaySrc] = useState<string>(activeSrc);
  const [fadeBackSrc, setFadeBackSrc] = useState<string>("");
  const [fadeGen, setFadeGen] = useState(0);
  const [rippling, setRippling] = useState(false);
  // 每次水波纹结束递增，确保底层 Ken Burns 从 scale(1) 0% 帧起步，撤掉 canvas 时零跳变
  const [mediaKey, setMediaKey] = useState(0);

  // 监听 WebGL 上下文丢失（显卡休眠/驱动重置后及时置空，下次切页自动重建）
  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const onContextLost = (e: Event) => {
      e.preventDefault();
      if (rafRef.current != null) {
        window.cancelAnimationFrame(rafRef.current);
        rafRef.current = null;
      }
      glRef.current = null;
      ripplingRef.current = false;
      setRippling(false);
    };
    canvas.addEventListener("webglcontextlost", onContextLost);
    return () => {
      canvas.removeEventListener("webglcontextlost", onContextLost);
    };
  }, []);

  // 组件卸载时彻底释放 WebGL 资源、淡入清理定时器与动画帧
  useEffect(() => {
    return () => {
      if (rafRef.current != null) {
        window.cancelAnimationFrame(rafRef.current);
        rafRef.current = null;
      }
      if (fadeTimerRef.current != null) {
        window.clearTimeout(fadeTimerRef.current);
        fadeTimerRef.current = null;
      }
      disposeGlResources(glRef.current);
      glRef.current = null;
    };
  }, []);

  useEffect(() => {
    let cancelled = false;

    const stopRaf = () => {
      if (rafRef.current != null) {
        window.cancelAnimationFrame(rafRef.current);
        rafRef.current = null;
      }
    };

    const prevSrc = prevSrcRef.current;

    // 首次加载、同图刷新或开启减弱动效：不跑转场，直接更新静态背景
    if (!activeSrc || !hasSwapped || reduced || !prevSrc || prevSrc === activeSrc) {
      stopRaf();
      ripplingRef.current = false;
      setRippling(false);
      if (activeSrc) {
        prevSrcRef.current = activeSrc;
        setDisplaySrc(activeSrc);
        prefetchRippleImage(activeSrc);
      } else {
        setDisplaySrc("");
        setFadeBackSrc("");
      }
      return;
    }

    // 缩小羽化停泊态：改走纯 CSS 双槽 600ms 交叉淡入（旧图托底不闪黑，新图解码就绪后原地淡入，
    // 彻底避开 WebGL 交换链与 CSS 双轴 mask 离屏层的 DirectComposition 冲突频闪）
    if (simpleFadeRef.current) {
      stopRaf();
      ripplingRef.current = false;
      setRippling(false);
      void loadRippleImage(activeSrc).then(() => {
        if (cancelled) return;
        const old = prevSrcRef.current;
        prevSrcRef.current = activeSrc;
        setFadeBackSrc(old && old !== activeSrc ? old : "");
        setDisplaySrc(activeSrc);
        setFadeGen((g) => g + 1);
        if (fadeTimerRef.current != null) window.clearTimeout(fadeTimerRef.current);
        fadeTimerRef.current = window.setTimeout(() => {
          setFadeBackSrc("");
          fadeTimerRef.current = null;
        }, 640);
      });
      return () => {
        cancelled = true;
      };
    }

    // 全屏沉浸态真正切页：并发确保旧图与新图解码完成后，启动原版 WebGL 水波纹幕布动画
    setFadeBackSrc("");
    void (async () => {
      const [fromImg, toImg] = await Promise.all([
        loadRippleImage(prevSrc),
        loadRippleImage(activeSrc),
      ]);
      if (cancelled) return;

      const canvas = canvasRef.current;
      const host = containerRef.current;
      if (!fromImg || !toImg || !canvas || !host) {
        prevSrcRef.current = activeSrc;
        setDisplaySrc(activeSrc);
        ripplingRef.current = false;
        setRippling(false);
        return;
      }

      if (!glRef.current) {
        glRef.current = createGlResources(canvas);
      }
      const res = glRef.current;
      if (!res) {
        prevSrcRef.current = activeSrc;
        setDisplaySrc(activeSrc);
        ripplingRef.current = false;
        setRippling(false);
        return;
      }

      const { gl } = res;
      // 限制画布像素规模（软水波纹幕布无需 4K 超采样，压低 DPR 与单边上限显著减轻片元着色压力）
      const dpr = Math.min(window.devicePixelRatio || 1, 1.5);
      const hostW = host.offsetWidth || host.getBoundingClientRect().width || 1;
      const hostH = host.offsetHeight || host.getBoundingClientRect().height || 1;
      const rawW = Math.max(1, Math.round(hostW * dpr));
      const rawH = Math.max(1, Math.round(hostH * dpr));
      const maxPixels = 1600 * 900;
      const scale = rawW * rawH > maxPixels ? Math.sqrt(maxPixels / (rawW * rawH)) : 1;
      const cw = Math.max(1, Math.round(rawW * scale));
      const ch = Math.max(1, Math.round(rawH * scale));
      if (canvas.width !== cw || canvas.height !== ch) {
        canvas.width = cw;
        canvas.height = ch;
      }

      // 采样当前可见旧背景图实时 Ken Burns 缩放与平移，确保 canvas 盖上第 1 帧 0.0px 零跳动
      const fromTf: [number, number, number, number] = ripplingRef.current
        ? [1, 1, 0, 0]
        : sampleMediaTransform(mediaRef.current);

      try {
        gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, 0);
        gl.activeTexture(gl.TEXTURE0);
        gl.bindTexture(gl.TEXTURE_2D, res.texFrom);
        gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, fromImg);

        gl.activeTexture(gl.TEXTURE1);
        gl.bindTexture(gl.TEXTURE_2D, res.texTo);
        gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, toImg);
      } catch {
        // 跨域或其他纹理异常时静默降级为直接切换，保证界面不报错
        prevSrcRef.current = activeSrc;
        setDisplaySrc(activeSrc);
        ripplingRef.current = false;
        setRippling(false);
        return;
      }

      const fromW = fromImg.naturalWidth || 1;
      const fromH = fromImg.naturalHeight || 1;
      const toW = toImg.naturalWidth || 1;
      const toH = toImg.naturalHeight || 1;
      const dirVal = direction > 0 ? 1.0 : -1.0;

      const drawProgress = (p: number) => {
        gl.viewport(0, 0, canvas.width, canvas.height);
        gl.useProgram(res.program);

        gl.activeTexture(gl.TEXTURE0);
        gl.bindTexture(gl.TEXTURE_2D, res.texFrom);
        gl.uniform1i(res.uFromImage, 0);

        gl.activeTexture(gl.TEXTURE1);
        gl.bindTexture(gl.TEXTURE_2D, res.texTo);
        gl.uniform1i(res.uToImage, 1);

        gl.uniform2f(res.uSize, canvas.width, canvas.height);
        gl.uniform2f(res.uFromSize, fromW, fromH);
        gl.uniform2f(res.uToSize, toW, toH);
        gl.uniform4f(res.uFromTransform, fromTf[0], fromTf[1], fromTf[2], fromTf[3]);
        gl.uniform1f(res.uProgress, p);
        gl.uniform1f(res.uDirection, dirVal);

        gl.bindBuffer(gl.ARRAY_BUFFER, res.buffer);
        gl.enableVertexAttribArray(res.aPosition);
        gl.vertexAttribPointer(res.aPosition, 2, gl.FLOAT, false, 16, 0);
        gl.enableVertexAttribArray(res.aTexCoord);
        gl.vertexAttribPointer(res.aTexCoord, 2, gl.FLOAT, false, 16, 8);

        gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
      };

      stopRaf();
      drawProgress(0);
      ripplingRef.current = true;
      setRippling(true);
      // 底层静态图提前换为目标图，动画结束撤掉画布时 0 闪烁
      setDisplaySrc(activeSrc);
      prevSrcRef.current = activeSrc;

      const startTime = performance.now();
      const tick = (now: number) => {
        if (cancelled) return;
        const elapsed = now - startTime;
        const p = Math.min(1, Math.max(0, elapsed / durationMs));
        drawProgress(p);
        if (p < 1) {
          rafRef.current = window.requestAnimationFrame(tick);
        } else {
          rafRef.current = null;
          ripplingRef.current = false;
          setMediaKey((k) => k + 1);
          setRippling(false);
        }
      };
      rafRef.current = window.requestAnimationFrame(tick);
    })();

    return () => {
      cancelled = true;
      stopRaf();
      ripplingRef.current = false;
    };
  }, [activeSrc, direction, hasSwapped, transitionKey, reduced, durationMs]);

  return (
    <div
      ref={containerRef}
      className={`sphot-bg sphot-bg-ripple${displaySrc ? "" : " is-empty"}`}
      data-front="1"
      data-anim={displaySrc ? "init" : "empty"}
      aria-hidden="true"
    >
      {fadeBackSrc && (
        <div
          className="sphot-bg-media sphot-bg-media-back"
          style={{ backgroundImage: `url('${fadeBackSrc}')` }}
        />
      )}
      <div
        ref={mediaRef}
        key={`${mediaKey}-${fadeGen}`}
        className={`sphot-bg-media${fadeBackSrc ? " is-crossfade-in" : ""}`}
        style={
          displaySrc
            ? {
                backgroundImage: `url('${displaySrc}')`,
                ...(rippling ? { animation: "none" } : null),
              }
            : undefined
        }
      />
      <canvas
        ref={canvasRef}
        style={{
          position: "absolute",
          inset: 0,
          width: "100%",
          height: "100%",
          display: "block",
          pointerEvents: "none",
          filter: "saturate(1.06) contrast(1.02)",
          opacity: rippling ? 1 : 0,
        }}
      />
    </div>
  );
}
