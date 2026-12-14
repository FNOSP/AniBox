(function(){let e=document.createElement(`link`).relList;if(e&&e.supports&&e.supports(`modulepreload`))return;for(let e of document.querySelectorAll(`link[rel="modulepreload"]`))n(e);new MutationObserver(e=>{for(let t of e)if(t.type===`childList`)for(let e of t.addedNodes)e.tagName===`LINK`&&e.rel===`modulepreload`&&n(e)}).observe(document,{childList:!0,subtree:!0});function t(e){let t={};return e.integrity&&(t.integrity=e.integrity),e.referrerPolicy&&(t.referrerPolicy=e.referrerPolicy),t.credentials=e.crossOrigin===`use-credentials`?`include`:e.crossOrigin===`anonymous`?`omit`:`same-origin`,t}function n(e){if(e.ep)return;e.ep=!0;let n=t(e);fetch(e.href,n)}})();var e=[{name:`COBALT`,code:`CBL-01`,color:`#1e38dc`,highlight:`#7ba2ff`,shadow:`#081042`},{name:`CRIMSON`,code:`CRM-02`,color:`#cc292b`,highlight:`#ff8566`,shadow:`#3d070c`},{name:`VIOLET`,code:`VLT-03`,color:`#5928db`,highlight:`#b594ff`,shadow:`#180742`},{name:`EMERALD`,code:`EMR-04`,color:`#0b7d5e`,highlight:`#63ebb9`,shadow:`#04291f`},{name:`OBSIDIAN`,code:`OBS-05`,color:`#1d2336`,highlight:`#8a9bc4`,shadow:`#070912`},{name:`ROSE`,code:`RSE-06`,color:`#c42b74`,highlight:`#ff91c7`,shadow:`#3d0823`}],t={n:{rank:1,aura:`rgba(206, 214, 226, 0.34)`,shockColor:`#e8edf5`,peekName:`片库常规`,frameBg:`linear-gradient(155deg, #e6eaf0 0%, #c8d0da 48%, #9aa6b4 100%)`,edgeColor:`#8b96a4`,textColor:`#ffffff`,windowBg:`linear-gradient(175deg, #2a3038 0%, #171b21 100%)`},r:{rank:2,aura:`#cfd8e4`,shockColor:`#dbe4f0`,peekName:`银闪`,frameBg:`linear-gradient(155deg, #dfe6ef 0%, #aab6c6 46%, #7d8a9c 100%)`,edgeColor:`#6f7d90`,textColor:`#ffffff`,windowBg:`linear-gradient(175deg, #262c36 0%, #14181f 100%)`},sr:{rank:3,aura:`#6f7bff`,shockColor:`#8f9bff`,peekName:`蓝紫微光`,frameBg:`linear-gradient(155deg, #4a4fd8 0%, #2b2a86 48%, #14123f 100%)`,edgeColor:`#1b1660`,textColor:`#ffffff`,windowBg:`linear-gradient(175deg, #1a1d5c 0%, #0a0a28 100%)`},ssr:{rank:4,aura:`#ffc02e`,shockColor:`#ffd454`,peekName:`金色烫印`,frameBg:`linear-gradient(155deg, #ffe9a8 0%, #e0a83a 30%, #fff3cc 52%, #c98a22 76%, #f2ce78 100%)`,edgeColor:`#8c5e14`,textColor:`#fff6d8`,windowBg:`linear-gradient(165deg, #3f2410 0%, #1c0e06 100%)`},ur:{rank:5,aura:`#ff5cd6`,shockColor:`#ff7ae6`,peekName:`全息虹彩`,frameBg:`linear-gradient(135deg, #2a2440 0%, #4b3a78 26%, #1d1a30 50%, #36517a 74%, #191627 100%)`,edgeColor:`#d4af5a`,textColor:`#fff5d6`,windowBg:`linear-gradient(165deg, #12101f 0%, #2a1d48 52%, #0a0812 100%)`},hidden:{rank:6,aura:`#ffb347`,shockColor:`#ffd27a`,peekName:`秘藏编号款`,frameBg:`linear-gradient(148deg, #17151c 0%, #2b2733 22%, #0c0b10 46%, #332c26 68%, #12100f 100%)`,edgeColor:`#d9a95c`,textColor:`#ffe9c4`,windowBg:`linear-gradient(168deg, #0e0d12 0%, #241f1c 54%, #08070a 100%)`}},n={logo:`ANIBOX`,tearHint:`◀ TEAR SEAL ⟶`,footerLeft:`MEDIA VAULT`,footerRight:`5 BLIND CARDS`,microSpec:`UNWATCHED BLIND BOX · RANDOM PICK`,backHeadline:`随机抽取片库电影与剧集
发掘尘封未看的宝藏作品`,backSpec:`ANIBOX FOIL PACK · LIBRARY EDITION`},r=4,i=[`#afabe8`,`#82debe`,`#f7b1cd`,`#d6b6ec`].map(e=>{let t=parseInt(e.slice(1),16);return[(t>>16&255)/255,(t>>8&255)/255,(t&255)/255]}),a=`#version 300 es
precision mediump float;
layout(location = 0) in vec4 a_position;
out vec2 v_uv;
void main() {
  gl_Position = a_position;
  v_uv = a_position.xy * 0.5 + 0.5;
}`,o=`#version 300 es
precision mediump float;

uniform float u_time;
uniform vec4 u_colors[${r}];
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

  for (int i = 0; i < ${r}; i++) {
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
}`;function s(e){let t=/^#?([\da-f]{6})$/i.exec(e.trim());if(!t)return null;let n=parseInt(t[1],16);return[(n>>16&255)/255,(n>>8&255)/255,(n&255)/255]}var c=.96,l=.1,u=0,d=0,f=0,p=1,m=109200;function h(e,t){let n=(t??[]).map(s).filter(e=>e!==null),h=n.length>0?n:i,g=e.getContext(`webgl2`,{alpha:!1,antialias:!1,depth:!1,stencil:!1,powerPreference:`low-power`});if(!g){let t=e.getContext(`2d`);if(t){let n=e=>`rgb(${Math.round(e[0]*255)} ${Math.round(e[1]*255)} ${Math.round(e[2]*255)})`,r=t.createLinearGradient(0,0,e.width,e.height);for(let e=0;e<4;e++)r.addColorStop(e/3,n(h[e%h.length]));t.fillStyle=r,t.fillRect(0,0,e.width,e.height)}return{destroy(){},setPalette(){},setActive(){},sample:()=>null}}function _(e,t){let n=g.createShader(e);return n?(g.shaderSource(n,t),g.compileShader(n),g.getShaderParameter(n,g.COMPILE_STATUS)?n:(console.error(`[mesh] shader compile failed:`,g.getShaderInfoLog(n)),g.deleteShader(n),null)):null}let v=_(g.VERTEX_SHADER,a),y=_(g.FRAGMENT_SHADER,o);if(!v||!y)return{destroy(){},setPalette(){},setActive(){},sample:()=>null};let b=g.createProgram();if(!b)return{destroy(){},setPalette(){},setActive(){},sample:()=>null};if(g.attachShader(b,v),g.attachShader(b,y),g.linkProgram(b),!g.getProgramParameter(b,g.LINK_STATUS))return console.error(`[mesh] program link failed:`,g.getProgramInfoLog(b)),{destroy(){},setPalette(){},setActive(){},sample:()=>null};g.useProgram(b);let x=new Float32Array([-1,-1,1,-1,-1,1,-1,1,1,-1,1,1]),S=g.createBuffer();g.bindBuffer(g.ARRAY_BUFFER,S),g.bufferData(g.ARRAY_BUFFER,x,g.STATIC_DRAW);let C=g.getAttribLocation(b,`a_position`);g.enableVertexAttribArray(C),g.vertexAttribPointer(C,2,g.FLOAT,!1,0,0);let w=g.getUniformLocation(b,`u_time`),T=g.getUniformLocation(b,`u_colors`),E=g.getUniformLocation(b,`u_colorsCount`),D=g.getUniformLocation(b,`u_distortion`),O=g.getUniformLocation(b,`u_swirl`),k=g.getUniformLocation(b,`u_grainMixer`),A=g.getUniformLocation(b,`u_grainOverlay`),j=g.getUniformLocation(b,`u_speed`),M=new Float32Array(16),N=e=>{for(let t=0;t<r;t++){let n=e[t%e.length];M[t*4]=n[0],M[t*4+1]=n[1],M[t*4+2]=n[2],M[t*4+3]=1}g.uniform4fv(T,M)};N(h),g.uniform1f(E,r),g.uniform1f(D,l),g.uniform1f(O,u),g.uniform1f(k,d),g.uniform1f(A,f),g.uniform1f(j,c);let P=0,F=0,I=0,L=0,R=0,z=!1,B=!0,V=!0,H=!document.hidden,U=typeof document.hasFocus!=`function`||document.hasFocus(),W=window.matchMedia(`(prefers-reduced-motion: reduce)`).matches;function G(){return!z&&!W&&B&&V&&H&&U&&P>0&&F>0}function K(){I&&=(cancelAnimationFrame(I),0),L=0}function q(){G()?I||=(L=0,requestAnimationFrame(X)):K()}function J(){let t=e.getBoundingClientRect();if(t.width<1||t.height<1){P=0,F=0,K();return}let n=Math.min(p,window.devicePixelRatio||1),r=Math.max(1,Math.round(t.width*n)),i=Math.max(1,Math.round(t.height*n)),a=r*i;if(a>m){let e=Math.sqrt(m/a);r=Math.max(1,Math.round(r*e)),i=Math.max(1,Math.round(i*e))}(r!==P||i!==F)&&(P=r,F=i,e.width=P,e.height=F,g.viewport(0,0,P,F))}function Y(e){!g||z||P<=0||F<=0||(g.uniform1f(w,e),g.drawArrays(g.TRIANGLES,0,6))}function X(e){I=0,G()&&(e-L>=32.333333333333336&&(L&&(R+=Math.min(120,e-L)),L=e,Y(R/1e3)),I=requestAnimationFrame(X))}J();let Z=new ResizeObserver(()=>{J(),P>0&&F>0&&Y(R/1e3),q()});Z.observe(e);let Q=typeof IntersectionObserver<`u`?new IntersectionObserver(([e])=>{V=!e||e.isIntersecting,q()}):null;Q?.observe(e),W?Y(12.7):(Y(0),q());let $=()=>{H=!document.hidden,q()},ee=()=>{U=!0,q()},te=()=>{U=!1,q()};return document.addEventListener(`visibilitychange`,$),window.addEventListener(`focus`,ee),window.addEventListener(`blur`,te),{destroy(){z=!0,K(),Z.disconnect(),Q?.disconnect(),document.removeEventListener(`visibilitychange`,$),window.removeEventListener(`focus`,ee),window.removeEventListener(`blur`,te),g.deleteProgram(b),g.deleteShader(v),g.deleteShader(y),g.deleteBuffer(S),g.getExtension(`WEBGL_lose_context`)?.loseContext()},setActive(e){z||B===e||(B=e,e&&(J(),P>0&&F>0&&Y(R/1e3)),q())},setPalette(e){if(z)return;let t=(e??[]).map(s).filter(e=>e!==null);N(t.length>0?t:i),Y(R/1e3||12.7)},sample(){if(z||!P||!F)return null;let e=new Uint8Array(4);return g.readPixels(Math.floor(P/2),Math.floor(F/2),1,1,g.RGBA,g.UNSIGNED_BYTE,e),{r:e[0],g:e[1],b:e[2]}}}}function g(e){let t=e.style.transform||``,n=/rotateY\(([-\d.]+)deg\)/.exec(t),r=/rotateX\(([-\d.]+)deg\)/.exec(t);return{ry:n?parseFloat(n[1]):0,rx:r?parseFloat(r[1]):0}}function _(e,t,n){let r=Array.from(e.querySelectorAll(`.bbox-orb-eye`)),i=Array.from(e.querySelectorAll(`.bbox-orb-pupil`));if(r.length===0)return{destroy(){},setActive(){}};let a=!1,o=0,s=0,c=!0,l=!0,u=!document.hidden,d=typeof document.hasFocus!=`function`||document.hasFocus(),f=!!n.continuousPose;function p(){return!a&&!n.reducedMotion&&c&&l&&u&&d}function m(e=1){if(p())for(let t of r)t.animate([{scale:`1 1`},{scale:`1 .08`},{scale:`1 1`}],{duration:170,iterations:e,easing:`cubic-bezier(.77,0,.175,1)`})}function h(){s&&=(window.clearTimeout(s),0)}function _(){h(),p()&&(s=window.setTimeout(()=>{s=0,p()&&(t.classList.contains(`held`)||m(Math.random()<.25?2:1),_())},2200+Math.random()*3300))}let v=window.innerWidth/2,y=window.innerHeight/2,b=!1,x={x:0,y:0},S=0,C=``,w=``,T=null,E=0;function D(e){return(!T||e-E>180)&&(T=t.getBoundingClientRect(),E=e),T}function O(){T=null,E=0}function k(){o&&=(cancelAnimationFrame(o),0),S=0}function A(){p()&&(o||=(S=0,requestAnimationFrame(R)))}function j(){p()?(s||_(),(f||b||Math.hypot(x.x,x.y)>.05)&&A()):(k(),h())}function M(e){v=e.clientX,y=e.clientY,b=!0,A()}function N(){b=!1,A()}function P(){u=!document.hidden,O(),j()}function F(){d=!0,O(),j()}function I(){d=!1,j()}window.addEventListener(`pointermove`,M,{passive:!0}),window.addEventListener(`pointerleave`,N,{passive:!0}),window.addEventListener(`resize`,O,{passive:!0}),window.addEventListener(`scroll`,O,{passive:!0,capture:!0}),document.addEventListener(`visibilitychange`,P),window.addEventListener(`focus`,F),window.addEventListener(`blur`,I);let L=typeof IntersectionObserver<`u`?new IntersectionObserver(([e])=>{l=!e||e.isIntersecting,O(),j()}):null;L?.observe(t);function R(n){if(o=0,!p())return;let r=Math.min(.05,(n-(S||n))/1e3);S=n;let a=0,s=0;if(b){let e=D(n);if(e.width>0&&e.height>0){let t=e.left+e.width/2,n=e.top+e.height*.48,r=v-t,i=y-n,o=Math.hypot(r,i)||1,c=Math.min(1,o/260)*e.width*.014;a=r/o*c,s=i/o*c}}let c=1-Math.exp(-r*12);x.x+=(a-x.x)*c,x.y+=(s-x.y)*c;let l=Math.hypot(a-x.x,s-x.y)<.05;l&&(x.x=a,x.y=s);let u=`translate(${x.x.toFixed(2)}px,${x.y.toFixed(2)}px)`;if(u!==C){C=u;for(let e of i)e.style.transform=u}let{ry:d,rx:m}=g(t),h=Math.max(-22,Math.min(22,d*1.2+m*.8)).toFixed(1);h!==w&&(w=h,e.style.setProperty(`--bbox-sh`,h)),(f||!l)&&(o=requestAnimationFrame(R))}return j(),{destroy(){a=!0,k(),h(),L?.disconnect(),window.removeEventListener(`pointermove`,M),window.removeEventListener(`pointerleave`,N),window.removeEventListener(`resize`,O),window.removeEventListener(`scroll`,O,!0),document.removeEventListener(`visibilitychange`,P),window.removeEventListener(`focus`,F),window.removeEventListener(`blur`,I)},setActive(e){a||c===e||(c=e,O(),j())}}}export{t as a,e as i,h as n,n as r,_ as t};