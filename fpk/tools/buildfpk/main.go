// buildfpk —— AniBox fpk 打包引擎（无界面 CLI，供打包 GUI / 脚本调用）。
//
// 编译（在 fpk/ 目录）：go build -o build-fpk.exe ./tools/buildfpk
// GUI：双击 fpk/打包.bat（PowerShell WinForms 界面，调本引擎并实时显示输出）。
//
// 用法：
//	build-fpk.exe build   [--arch all|amd64|arm64] [--out <目录>]                       开发测试版（版号自动 = fpk 提交数/痕迹）
//	build-fpk.exe release [--name <显示名>] [--version x.y.z] [--arch all|amd64|arm64] [--out <目录>]   正式发布版（默认二合一 -all，未传 --version 则自动 +0.01）
//
// 架构：默认 all（双架构二合一包，manifest platform=all，产物后缀 -all，如 AniBox-1.5.22-all.fpk）：
//       包内同时放 anibox(amd64) + anibox-arm64 两个二进制，cmd/main 按 uname -m 选择
//       （x86_64→anibox，aarch64→anibox-arm64）。
//       单架构可选 --arch amd64（platform=x86，后缀 -x86）或 --arch arm64（platform=arm，后缀 -arm）；
//       单架构包内只有 app/server/<appname> 一个原生二进制，ARM 单包构建结束时会把该路径还原为 amd64。
// 流程：重建 payload(esbuild) → 交叉编译后端(linux/<arch>) → fnpack 打包
//       → 产物移动到 --out 目录（默认 <仓库根>/release）。
// 任何一步缺工具（node/go/fnpack）都会降级或给出明确提示；退出码 0=成功 1=失败。
package main

import (
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"
)

var root string

// productName 用户可见的产物名前缀（内部技术标识仍为 fntvplus，勿改）。
const productName = "AniBox"

// —— 架构支持（lc-1387；[lc-2172] 新增 all 双架构合一包）——
const (
	archAMD64 = "amd64"
	archARM64 = "arm64"
	archAll   = "all"
)

// normalizeArch 归一化 --arch 取值（兼容 aarch64/x86_64/arm 等写法）。
// 默认 all：双架构合一包（x86_64 + aarch64 两个二进制同包，启动脚本按 uname -m 选）。
func normalizeArch(a string) (string, error) {
	switch strings.ToLower(strings.TrimSpace(a)) {
	case "", "all", "both", "双架构", "合并":
		return archAll, nil
	case "amd64", "x86_64", "x86":
		return archAMD64, nil
	case "arm64", "aarch64", "arm":
		return archARM64, nil
	}
	return "", fmt.Errorf("未知架构 %q（仅支持 all / amd64 / arm64）", a)
}

// archSuffix 产物文件名后缀（对齐飞牛应用中心平台命名：all → -all，amd64 → -x86，arm64 → -arm）。
func archSuffix(arch string) string {
	switch arch {
	case archAMD64:
		return "-x86"
	case archARM64:
		return "-arm"
	case archAll:
		return "-all"
	}
	return ""
}

// platformForArch fnOS manifest 的 platform 取值：amd64→x86、arm64→arm、all→all（fnOS 三选一）。
func platformForArch(arch string) string {
	switch arch {
	case archARM64:
		return "arm"
	case archAll:
		return "all"
	}
	return "x86"
}

func main() {
	// 参数解析（手工，保持零依赖）：
	//   build                                开发测试版
	//   release [--name X] [--version x.y.z] 正式发布版（未传 --version 自动 +0.01）
	//   --arch all|amd64|arm64               目标架构（默认 all=双架构合一包，产物后缀 -all）
	//   --out <dir>                          产物输出目录（默认 <仓库根>/release）
	mode := "build"
	outDir := ""
	relName := ""
	relVer := ""
	archArg := ""
	args := os.Args[1:]
	for i := 0; i < len(args); i++ {
		a := args[i]
		switch {
		case a == "build":
			mode = "build"
		case a == "release":
			mode = "release"
		case a == "--out" && i+1 < len(args):
			i++
			outDir = args[i]
		case a == "--name" && i+1 < len(args):
			i++
			relName = args[i]
		case a == "--version" && i+1 < len(args):
			i++
			relVer = args[i]
		case a == "--arch" && i+1 < len(args):
			i++
			archArg = args[i]
		default:
			fmt.Printf("[X] 未知参数: %s\n", a)
			os.Exit(1)
		}
	}
	arch, err := normalizeArch(archArg)
	if err != nil {
		fmt.Printf("[X] %v\n", err)
		os.Exit(1)
	}
	if err := run(mode, relName, relVer, outDir, arch); err != nil {
		fmt.Printf("\n[X] %v\n", err)
		os.Exit(1)
	}
	os.Exit(0)
}

// defaultOutDir 产物默认输出目录 = 仓库根/release（engine 位于 <仓库根>/fpk/tools/）。
func defaultOutDir() string {
	return filepath.Join(filepath.Dir(root), "release")
}

func run(mode, relName, relVer, outDir, arch string) error {
	exe, err := os.Executable()
	if err != nil {
		return err
	}
	root = filepath.Dir(exe)
	if _, err := os.Stat(filepath.Join(root, "manifest")); err != nil {
		return fmt.Errorf("在 %s 找不到 manifest，请把 build-fpk.exe 放在 fpk/ 目录（AniBox 仓库内 Web 版子目录）", root)
	}
	if outDir == "" {
		outDir = defaultOutDir()
	}
	if err := os.MkdirAll(outDir, 0o755); err != nil {
		return fmt.Errorf("创建输出目录失败: %w", err)
	}

	fmt.Println("==============================================")
	fmt.Println(" AniBox fpk 打包（" + map[bool]string{true: "正式发布版", false: "开发测试版"}[mode == "release"] + "）")
	fmt.Println("==============================================")
	fmt.Printf("项目根: %s\n", root)
	fmt.Printf("输出目录: %s\n", outDir)
	// [lc-2172] arch=all 的展示口径：双架构合一（linux/amd64 + linux/arm64）
	archDisp := arch
	if arch == archAll {
		archDisp = "amd64+arm64"
	}
	fmt.Printf("目标平台: %s（linux/%s，manifest platform=%s）\n\n", archDisp, archDisp, platformForArch(arch))

	// [lc-1387] 打包前把 manifest 的 platform 写成目标架构，打包完成后还原：
	//   fnOS 商店 platform 三选一（x86 / arm / all），包内二进制必须与之一致。
	origPlatform := manifestGetString("platform", "x86")
	if err := manifestSetString("platform", platformForArch(arch)); err != nil {
		return err
	}
	defer func() {
		if origPlatform != "" && origPlatform != platformForArch(arch) {
			_ = manifestSetString("platform", origPlatform)
			fmt.Printf("（已还原 manifest platform=%s）\n", origPlatform)
		}
	}()

	var final string
	if mode == "release" {
		final, err = runRelease(relName, relVer, arch)
	} else {
		final, err = runDev(arch)
	}
	if err != nil {
		return err
	}

	// [lc-1387] 包内只有 app/server/<appname> 一个原生二进制：arm64 构建后把该路径还原为 amd64，
	// 避免工作区里留着一个 ARM 二进制（下次构建本来也会重编，但状态一致更不易误判）。
	// [lc-2172] arch=all 不还原：<appname>（amd64）+ <appname>-arm64 双二进制就是合一包的
	// 预期工作区状态，两个路径都保留。
	if arch != archAMD64 && arch != archAll {
		bin := filepath.Join(root, "app", "server", manifestAppName())
		if goBin, _ := exec.LookPath("go"); goBin != "" {
			if err := buildBackend(bin, archAMD64, time.Now().Format(time.RFC3339)); err != nil {
				fmt.Printf("[warn] 还原 amd64 后端失败（不影响已完成的 ARM 包）: %v\n", err)
			}
		}
	}

	// 产物移动到输出目录（跨盘 rename 失败时退回复制+删除）
	base := filepath.Base(final)
	dst := filepath.Join(outDir, base)
	if dst != final {
		if err := os.Rename(final, dst); err != nil {
			if err2 := copyFile(final, dst); err2 != nil {
				return fmt.Errorf("移动产物到输出目录失败: %v / %v", err, err2)
			}
			_ = os.Remove(final)
		}
	}
	// [lc-2173] 移入输出目录后再清一轮旧测试包：pack() 阶段的清理发生在产物落盘到
	// outDir **之前**，输出目录里的历史旧包（如上一轮 AniBox-31.fpk）扫不到。
	cleanOldDevPackages(dst, arch)
	st, err := os.Stat(dst)
	sizeMB := "0"
	if err == nil {
		sizeMB = fmt.Sprintf("%.1f", float64(st.Size())/1024/1024)
	}
	fmt.Println("\n==============================================")
	fmt.Println("[OK] 打包完成！")
	fmt.Printf("  产物: %s (%s MB)\n", dst, sizeMB)
	fmt.Printf("  版本: %s\n", manifestVersion())
	fmt.Println("  安装: 飞牛 fnOS 应用中心 → 手动安装 → 上传该 .fpk。")
	fmt.Println("==============================================")
	return nil
}

// runDev 开发测试版：版号自动（max(fpk 提交数, 痕迹+1)+1，严格递增）。
func runDev(arch string) (string, error) {
	devVer := devCommitVersion()
	writeVersion(devVer)
	fmt.Printf("开发版号: %s\n", devVer)
	return buildPackage("dev", arch)
}

// nextPatchVersion 将 x.y.z（或 x.y.z-r）的第三段自动 +1（如 1.5.21 -> 1.5.22，即 +0.01）。
func nextPatchVersion(cur string) (string, error) {
	m := regexp.MustCompile(`^(\d+)\.(\d+)\.(\d+)(?:-\d+)?$`).FindStringSubmatch(strings.TrimSpace(cur))
	if len(m) < 4 {
		return "", fmt.Errorf("无法从当前 manifest 版本 %q 自动递增版本号，请通过 --version x.y.z 手动指定", cur)
	}
	patch, err := strconv.Atoi(m[3])
	if err != nil {
		return "", fmt.Errorf("解析当前版本号 %q 失败: %w", cur, err)
	}
	return fmt.Sprintf("%s.%s.%d", m[1], m[2], patch+1), nil
}

// runRelease 正式发布版：显示名默认取 manifest display_name（兜底 AniBox），
// 版号未指定时自动在当前 manifest 版本基础上 +0.01（patch 段 +1，如 1.5.21 -> 1.5.22）；
// 产物命名 AniBox-<版号>-all.fpk / -x86.fpk / -arm.fpk（不带 v/V 前缀）。
func runRelease(relName, relVer, arch string) (string, error) {
	relName = strings.TrimSpace(relName)
	if relName == "" {
		relName = manifestGetString("display_name", productName)
	}
	relVer = strings.TrimSpace(relVer)
	if relVer == "" {
		cur := manifestVersion()
		next, err := nextPatchVersion(cur)
		if err != nil {
			return "", err
		}
		relVer = next
		fmt.Printf("未指定版本号，自动递增: %s -> %s（+0.01）\n", cur, relVer)
	}
	if !regexp.MustCompile(`^\d+\.\d+\.\d+(-\d+)?$`).MatchString(relVer) {
		return "", fmt.Errorf("版号须符合 fnpack 1.3.4 规范 x.y.z 或 x.y.z-r（当前输入: %q）", relVer)
	}
	if err := manifestSetString("display_name", relName); err != nil {
		return "", err
	}
	// 兼容旧版 manifest（仅当存在 release_version 时才更新；上架标准 manifest 不包含该非标准键）
	if manifestGetString("release_version", "") != "" {
		relBase := relVer
		if i := regexp.MustCompile(`^\d+\.\d+\.\d+`).FindString(relVer); i != "" {
			relBase = i
		}
		_ = manifestSetString("release_version", relBase)
	}
	if err := manifestSetString("version", relVer); err != nil {
		return "", err
	}
	fmt.Printf("正式版: %s @ %s（%s）\n", relName, relVer, arch)
	final, err := buildPackage("rel", arch)
	if err != nil {
		return "", err
	}
	// 统一平台后缀命名：all -> -all，amd64 -> -x86，arm64 -> -arm
	named := filepath.Join(root, productName+"-"+relVer+archSuffix(arch)+".fpk")
	if err := os.Rename(final, named); err != nil {
		return final, nil // 重命名失败不致命，返回原名
	}
	return named, nil
}

// buildPackage 完整打包链路：payload → 后端(<arch>) → fnpack → 本地命名（dev/rel）。
// [lc-2172] arch=all：amd64 与 arm64 两个二进制都编译进 app/server/（fntvplus + fntvplus-arm64），
// manifest platform=all，启动脚本 cmd/main 按内核架构（uname -m）选择。
func buildPackage(kind, arch string) (string, error) {
	buildTime := time.Now().Format(time.RFC3339)
	fmt.Printf("构建时间: %s\n", buildTime)
	syncPayload()
	syncWebapp(buildTime)
	stageDanmuApi()
	stageIptvApi()
	stageHongguoApi()
	if err := stageLicenses(); err != nil {
		return "", err
	}
	binName := manifestAppName()
	// fnpack 会把 app/ 整个打进去：单架构打包前必须清理残留的 <appname>-arm64，
	// 防止单架构 x86/arm 包误夹带另一个架构的 20MB 二进制（违反 fnOS R19）。
	if arch != archAll {
		stale := filepath.Join(root, "app", "server", binName+"-arm64")
		if _, err := os.Stat(stale); err == nil {
			if rmErr := os.Remove(stale); rmErr != nil {
				return "", fmt.Errorf("清理残留双架构二进制 %s 失败: %w", stale, rmErr)
			}
			fmt.Printf("[clean] 单架构打包已移除残留 %s\n", stale)
		}
	}
	if arch == archAll {
		if err := buildBackend(filepath.Join(root, "app", "server", binName), archAMD64, buildTime); err != nil {
			return "", err
		}
		if err := buildBackend(filepath.Join(root, "app", "server", binName+"-arm64"), archARM64, buildTime); err != nil {
			return "", err
		}
	} else {
		bin := filepath.Join(root, "app", "server", binName)
		if err := buildBackend(bin, arch, buildTime); err != nil {
			return "", err
		}
	}
	fpk, err := pack(arch)
	if err != nil {
		return "", err
	}
	// [lc-2173] 产物命名在 pack() 内完成：AniBox-<完整版本号>[-arm64].fpk，这里直接返回。
	return fpk, nil
}

// stageDanmuApi 准备内置 huangxd-/danmu_api（AGPL-3.0）纯 JS 运行目录到 app/danmu_api/。
func stageDanmuApi() {
	node, _ := exec.LookPath("node")
	if node == "" {
		fmt.Println("[skip] 未找到 node，跳过 danmu_api 暂存（沿用已有 app/danmu_api）")
		return
	}
	script := filepath.Join(root, "scripts", "stage-danmu-api.mjs")
	if _, err := os.Stat(script); err != nil {
		fmt.Println("[skip] scripts/stage-danmu-api.mjs 不存在，跳过 danmu_api 暂存")
		return
	}
	fmt.Println("[danmu] 同步内置 danmu_api -> app/danmu_api/ ...")
	cmd := exec.Command(node, script)
	cmd.Dir = root
	cmd.Stdout, cmd.Stderr = os.Stdout, os.Stderr
	if err := cmd.Run(); err != nil {
		fmt.Printf("[warn] danmu_api 暂存失败（%v），沿用已有 app/danmu_api/\n", err)
	}
}

// stageIptvApi 准备内置 akiralereal/iptv（GPL-3.0）纯 JS/WASM 运行目录到 app/iptv_api/。
func stageIptvApi() {
	node, _ := exec.LookPath("node")
	if node == "" {
		fmt.Println("[skip] 未找到 node，跳过 iptv_api 暂存（沿用已有 app/iptv_api）")
		return
	}
	script := filepath.Join(root, "scripts", "stage-iptv-api.mjs")
	if _, err := os.Stat(script); err != nil {
		fmt.Println("[skip] scripts/stage-iptv-api.mjs 不存在，跳过 iptv_api 暂存")
		return
	}
	fmt.Println("[iptv] 同步内置 akiralereal/iptv -> app/iptv_api/ ...")
	cmd := exec.Command(node, script)
	cmd.Dir = root
	cmd.Stdout, cmd.Stderr = os.Stdout, os.Stderr
	if err := cmd.Run(); err != nil {
		fmt.Printf("[warn] iptv_api 暂存失败（%v），沿用已有 app/iptv_api/\n", err)
	}
}

// stageHongguoApi 准备内置 sunnysky123/hongguo-web（MIT）纯 JS 零依赖运行目录到 app/hongguo_api/。
func stageHongguoApi() {
	node, _ := exec.LookPath("node")
	if node == "" {
		fmt.Println("[skip] 未找到 node，跳过 hongguo_api 暂存（沿用已有 app/hongguo_api）")
		return
	}
	script := filepath.Join(root, "scripts", "stage-hongguo-api.mjs")
	if _, err := os.Stat(script); err != nil {
		fmt.Println("[skip] scripts/stage-hongguo-api.mjs 不存在，跳过 hongguo_api 暂存")
		return
	}
	fmt.Println("[duanju] 同步内置 sunnysky123/hongguo-web -> app/hongguo_api/ ...")
	cmd := exec.Command(node, script)
	cmd.Dir = root
	cmd.Stdout, cmd.Stderr = os.Stdout, os.Stderr
	if err := cmd.Run(); err != nil {
		fmt.Printf("[warn] hongguo_api 暂存失败（%v），沿用已有 app/hongguo_api/\n", err)
	}
}

// [lc-2196] stageLicenses 把 AGPL-3.0 许可副本一起打进 fpk。
//
// 为什么必须做：AGPL-3.0 §4/§6 要求分发目标码时随附许可证副本；此前 fpk 包内
// 只有 app/server/fntvplus + app/ui/，用户装完在 NAS 上找不到任何许可文件，
// 仓库里的 fpk/LICENSE 根本到不了使用者手里。fnpack 会把 app/ 目录内容直接
// 解包到 $TRIM_APPDEST，所以写进 app/LICENSE 即可随包分发、卸载时一并删除。
func stageLicenses() error {
	src := filepath.Join(root, "LICENSE")
	if _, err := os.Stat(src); err != nil {
		return fmt.Errorf("缺少 %s：AGPL-3.0 要求分发时随附许可证副本，请先补齐", src)
	}
	dst := filepath.Join(root, "app", "LICENSE")
	if err := copyFile(src, dst); err != nil {
		return fmt.Errorf("复制 LICENSE 进 app/ 失败: %w", err)
	}
	fmt.Println("[lic] 已随包附带 LICENSE（AGPL-3.0 全文）-> app/LICENSE")
	return nil
}

// syncPayload 若 node 可用则重建 dist/fntv-plus.user.js 并同步到 Go embed 目录；
// node 不可用则沿用仓库里已提交的 embed payload。
func syncPayload() {
	node, _ := exec.LookPath("node")
	if node == "" {
		fmt.Println("[skip] 未找到 node，使用已内置的 payload（如改了网页端源码请装 node 后重跑）")
		return
	}
	script := filepath.Join(root, "scripts", "build-userjs.mjs")
	if _, err := os.Stat(script); err != nil {
		fmt.Println("[skip] scripts/build-userjs.mjs 不存在，跳过 payload 重建")
		return
	}
	fmt.Println("[1/3] 重建网页端 payload (esbuild)...")
	cmd := exec.Command(node, script)
	cmd.Dir = root
	cmd.Stdout, cmd.Stderr = os.Stdout, os.Stderr
	if err := cmd.Run(); err != nil {
		fmt.Printf("[warn] payload 重建失败（%v），继续使用现有 payload\n", err)
		return
	}
	dist := filepath.Join(root, "dist", "fntv-plus.user.js")
	embed := filepath.Join(root, "src", "go", "internal", "inject", "payload", "fntv-plus.user.js")
	if err := copyFile(dist, embed); err != nil {
		fmt.Printf("[warn] payload 同步到 embed 目录失败: %v\n", err)
		return
	}
	fmt.Println("       dist/fntv-plus.user.js -> src/go/internal/inject/payload/ 同步完成")
}

// syncWebapp [fpk-webapp] 重建自建 SPA 并同步到 Go embed 目录（internal/webapp/dist）。
// node 不可用则沿用仓库里已提交的 dist（与 payload 同策略，保证离线可编译）。
// §7 打包校验清单加一条：产物中不存在 dist/encode（x264/x265 wasm 是 GPL 传染源，严禁进包）。
func syncWebapp(buildTime string) {
	node, _ := exec.LookPath("node")
	if node == "" {
		fmt.Println("[skip] 未找到 node，使用已内置的 SPA dist（如改了 webapp 源码请装 node 后重跑）")
		return
	}
	webappDir := filepath.Join(root, "webapp")
	if _, err := os.Stat(filepath.Join(webappDir, "package.json")); err != nil {
		fmt.Println("[skip] webapp/package.json 不存在，跳过 SPA 构建")
		return
	}
	fmt.Println("[1b/3] 重建自建 SPA (vite build)...")
	build := exec.Command("npm", "run", "build")
	build.Dir = webappDir
	if strings.TrimSpace(buildTime) != "" {
		build.Env = append(os.Environ(), "FPK_BUILD_TIME="+strings.TrimSpace(buildTime))
	}
	build.Stdout, build.Stderr = os.Stdout, os.Stderr
	if err := build.Run(); err != nil {
		fmt.Printf("[warn] SPA 构建失败（%v），继续使用现有 dist\n", err)
		return
	}
	dist := filepath.Join(webappDir, "dist")
	embed := filepath.Join(root, "src", "go", "internal", "webapp", "dist")
	if err := os.RemoveAll(embed); err != nil {
		fmt.Printf("[warn] 清理 SPA embed 目录失败: %v\n", err)
		return
	}
	if err := copyDir(dist, embed); err != nil {
		fmt.Printf("[warn] SPA dist 同步到 embed 目录失败: %v\n", err)
		return
	}
	// [§7] GPL 校验：产物中不存在 dist/encode
	enc := filepath.Join(embed, "encode")
	if st, err := os.Stat(enc); err == nil && st.IsDir() {
		fmt.Println("[error] SPA 产物含 dist/encode（GPL 传染源，严禁进包）——中止打包")
		os.Exit(1)
	}
	// WebCodecs/wasm 探测：jassub 的 worker wasm 应在产物里（字幕渲染依赖）
	if _, err := os.Stat(filepath.Join(embed, "assets")); err != nil {
		fmt.Println("[warn] SPA 产物缺 assets/（字幕 worker 可能未就位）")
	}
	fmt.Println("       webapp/dist -> src/go/internal/webapp/dist/ 同步完成（无 encode 侧 ✓）")
}

// copyDir 递归复制目录（syncWebapp 用）。
func copyDir(src, dst string) error {
	return filepath.WalkDir(src, func(p string, d os.DirEntry, err error) error {
		if err != nil {
			return err
		}
		rel, err := filepath.Rel(src, p)
		if err != nil {
			return err
		}
		target := filepath.Join(dst, rel)
		if d.IsDir() {
			return os.MkdirAll(target, 0o755)
		}
		return copyFile(p, target)
	})
}

// buildBackend 交叉编译 linux/<arch> 后端到 app/server/<appname>。
// 注意：包内只有这一个原生二进制（fnpack 只打 app/ 目录），所以 arm64 构建同样是覆盖同一路径；
// 缺 go 时只在 amd64 下复用既有二进制（绝不复用 amd64 产物冒充 arm，那会打出装不起来的包）。
func buildBackend(bin, arch, buildTime string) error {
	fmt.Printf("[2/3] 交叉编译后端 (linux/%s)...\n", arch)
	goBin, _ := exec.LookPath("go")
	if goBin == "" {
		if arch == archAMD64 {
			if _, err := os.Stat(bin); err == nil {
				fmt.Printf("[skip] 未找到 go，复用已有 app/server/%s（amd64）\n", filepath.Base(bin))
				return nil
			}
		}
		return fmt.Errorf("未找到 go 工具链，无法交叉编译 linux/%s 后端；请安装 Go 1.23+ 后重跑", arch)
	}
	if err := os.MkdirAll(filepath.Dir(bin), 0o755); err != nil {
		return err
	}
	// 先编译到 src/go 目录内（个别环境下 -o 指向目录外会静默失败），再移动到 app/server/
	tmpName := filepath.Base(bin) + "_linux_" + arch
	tmp := filepath.Join(root, "src", "go", tmpName)
	// [lc-167] 编译期注入版号与构建时间兜底；[镜像] 注入内置镜像准入密钥（缺失不失败，运行期回退直连）。
	args := []string{"build"}
	ldflags := []string{}
	if v := manifestVersion(); v != "" && v != "?" {
		ldflags = append(ldflags, "-X", "main.buildVersion="+v)
	}
	if bt := strings.TrimSpace(buildTime); bt != "" && !strings.ContainsAny(bt, " \t\r\n\"'") {
		ldflags = append(ldflags, "-X", "main.buildTime="+bt)
	}
	ldflags = append(ldflags, mirrorSecretLdflags()...)
	ldflags = append(ldflags, authxSecretLdflags()...)
	if len(ldflags) > 0 {
		args = append(args, "-ldflags", strings.Join(ldflags, " "))
	}
	args = append(args, "-o", tmpName, "./cmd/fntvplus")
	cmd := exec.Command(goBin, args...)
	cmd.Dir = filepath.Join(root, "src", "go")
	cmd.Env = append(os.Environ(), "GOOS=linux", "GOARCH="+arch, "CGO_ENABLED=0")
	cmd.Stdout, cmd.Stderr = os.Stdout, os.Stderr
	if err := cmd.Run(); err != nil {
		return fmt.Errorf("后端编译失败 (linux/%s): %w", arch, err)
	}
	if _, err := os.Stat(tmp); err != nil {
		return fmt.Errorf("编译命令成功但产物缺失: %s", tmp)
	}
	if err := os.Rename(tmp, bin); err != nil {
		if err2 := copyFile(tmp, bin); err2 != nil {
			return fmt.Errorf("移动编译产物失败: %v / %v", err, err2)
		}
		_ = os.Remove(tmp)
	}
	if _, err := os.Stat(bin); err != nil {
		return fmt.Errorf("编译产物最终缺失: %s", bin)
	}
	rel, _ := filepath.Rel(root, bin)
	fmt.Printf("       %s 编译完成 (linux/%s)\n", rel, arch)
	return nil
}

// mirrorSecretLdflags 返回镜像准入密钥的 -X 注入项。
// 来源优先级：进程环境变量 → <仓库根>/secrets/<mirror>/.secret.local。
// 缺失时只打印提示、不注入（运行期回退直连）；**绝不打印密钥值**。
func mirrorSecretLdflags() []string {
	type spec struct {
		env     string
		dir     string
		file    string
		varName string
	}
	specs := []spec{
		{"FNTV_TMDB_SECRET", "tmdb-mirror", ".secret.local", "fntvplus/internal/mirror.TMDBSecret"},
		{"FNTV_BGM_SECRET", "bgm-mirror", ".secret.local", "fntvplus/internal/mirror.BGMSecret"},
		// [lc-2548] OpenSubtitles 字幕源内置 key（secrets/opensubtitles.local 单行裸 key）。
		// 缺失不致命：仅 opensubtitles 源不可用，其余字幕源照常。
		{"ANIBOX_OPENSUB_KEY", "", "opensubtitles.local", "fntvplus/internal/bridge.OpenSubBuiltinKey"},
	}
	var out []string
	for _, s := range specs {
		val := strings.TrimSpace(os.Getenv(s.env))
		src := "环境变量 " + s.env
		if val == "" {
			path := filepath.Join(filepath.Dir(root), "secrets", s.dir, s.file)
			val = readSecretFile(path, s.env)
			src = path
		}
		if val == "" {
			fmt.Printf("[warn] 未找到 %s（来源：%s）→ 不注入，运行期回退直连\n", s.env, src)
			continue
		}
		if strings.ContainsAny(val, " \t\r\n\"'") {
			fmt.Printf("[warn] %s 含空白/引号，跳过注入（避免 ldflags 解析问题）\n", s.env)
			continue
		}
		out = append(out, "-X", s.varName+"="+val)
		fmt.Printf("[info] 已注入镜像密钥 %s（来源：%s）\n", s.env, src)
	}
	return out
}

// authxSecretLdflags 返回 fnOS Authx 签名材料的 -X 注入项。
// 来源优先级：进程环境变量 FNTV_AUTHX_KEY/SECRET → <仓库根>/secrets/fn-authx.local
// 的 ANIBOX_FN_AUTHX_KEY/KEY 与 ANIBOX_FN_AUTHX_SECRET/SECRET。
// 缺失时只打印提示、不注入（运行期不带 Authx 头）；**绝不打印密钥值**。
func authxSecretLdflags() []string {
	specs := []struct {
		env     string
		keys    []string
		varName string
	}{
		{"FNTV_AUTHX_KEY", []string{"ANIBOX_FN_AUTHX_KEY", "KEY"}, "fntvplus/internal/bridge.authxKey"},
		{"FNTV_AUTHX_SECRET", []string{"ANIBOX_FN_AUTHX_SECRET", "SECRET"}, "fntvplus/internal/bridge.authxSecret"},
	}
	path := filepath.Join(filepath.Dir(root), "secrets", "fn-authx.local")
	kv := readKeyValueFile(path)
	var out []string
	for _, s := range specs {
		val := strings.TrimSpace(os.Getenv(s.env))
		src := "环境变量 " + s.env
		if val == "" {
			for _, k := range s.keys {
				if v := strings.TrimSpace(kv[k]); v != "" {
					val = v
					src = path + " (" + k + ")"
					break
				}
			}
		}
		if val == "" {
			fmt.Printf("[warn] 未找到 %s（来源：%s）→ 不注入，运行期不带 Authx 头\n", s.env, path)
			continue
		}
		if strings.ContainsAny(val, " \t\r\n\"'") {
			fmt.Printf("[warn] %s 含空白/引号，跳过注入（避免 ldflags 解析问题）\n", s.env)
			continue
		}
		out = append(out, "-X", s.varName+"="+val)
		fmt.Printf("[info] 已注入 Authx 材料 %s（来源：%s）\n", s.env, src)
	}
	return out
}

// readKeyValueFile 解析 `KEY=value` 行（忽略空行与 `#` 注释；值两侧引号去掉）。
// 键名统一转大写便于大小写不敏感匹配。文件缺失返回空 map。
func readKeyValueFile(path string) map[string]string {
	out := map[string]string{}
	data, err := os.ReadFile(path)
	if err != nil {
		return out
	}
	for _, raw := range strings.Split(string(data), "\n") {
		line := strings.TrimSpace(raw)
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		k, v, ok := strings.Cut(line, "=")
		if !ok {
			continue
		}
		out[strings.ToUpper(strings.TrimSpace(k))] = strings.Trim(strings.TrimSpace(v), "\"'")
	}
	return out
}

// readSecretFile 读取本地密钥文件，兼容两种格式：
//   - `KEY=value`（tmdb-mirror/.secret.local）
//   - 纯值（bgm-mirror/.secret.local，base64 末尾自带 `=`）
func readSecretFile(path, key string) string {
	data, err := os.ReadFile(path)
	if err != nil {
		return ""
	}
	line := strings.TrimSpace(string(data))
	if i := strings.IndexByte(line, '\n'); i >= 0 {
		line = strings.TrimSpace(line[:i])
	}
	if strings.HasPrefix(line, key+"=") {
		line = strings.TrimSpace(strings.TrimPrefix(line, key+"="))
	}
	return strings.Trim(line, "\"'")
}

// pack 调 fnpack build 打出 .fpk 并本地命名（含架构后缀）。
// 先将打包必需的目录/文件复制到纯净临时 staging 目录，再执行 `fnpack build -d <stage>`，
// 避免 fnpack 盲目递归复制 fpk/ 下的 node_modules、src、webapp（或 Windows Junction）导致耗时/报错。
func pack(arch string) (string, error) {
	fnpack, err := findFnpack()
	if err != nil {
		return "", err
	}
	fmt.Printf("[3/3] fnpack 打包 (%s)...\n", fnpack)

	stage, err := os.MkdirTemp("", "anibox-fpk-stage-*")
	if err != nil {
		return "", fmt.Errorf("创建打包临时目录失败: %w", err)
	}
	defer os.RemoveAll(stage)

	appName := manifestAppName()
	allowedServerBins := map[string]bool{
		appName: true,
	}
	if arch == archAll {
		allowedServerBins[appName+"-arm64"] = true
	}

	for _, dir := range []string{"app", "cmd", "config", "wizard"} {
		src := filepath.Join(root, dir)
		if st, statErr := os.Stat(src); statErr == nil && st.IsDir() {
			if dir == "app" {
				if err := copyAppDir(src, filepath.Join(stage, dir), allowedServerBins); err != nil {
					return "", fmt.Errorf("准备打包目录 %s 失败: %w", dir, err)
				}
			} else if err := copyDir(src, filepath.Join(stage, dir)); err != nil {
				return "", fmt.Errorf("准备打包目录 %s 失败: %w", dir, err)
			}
		}
	}
	for _, file := range []string{"manifest", "LICENSE", "ICON.PNG", "ICON_256.PNG"} {
		src := filepath.Join(root, file)
		if _, statErr := os.Stat(src); statErr == nil {
			if err := copyFile(src, filepath.Join(stage, file)); err != nil {
				return "", fmt.Errorf("准备打包文件 %s 失败: %w", file, err)
			}
		}
	}

	fpkName := appName + ".fpk"
	old := filepath.Join(root, fpkName)
	_ = os.Remove(old)

	cmd := exec.Command(fnpack, "build", "-d", stage)
	cmd.Dir = stage
	cmd.Stdout, cmd.Stderr = os.Stdout, os.Stderr
	if err := cmd.Run(); err != nil {
		return "", fmt.Errorf("fnpack build 失败: %w", err)
	}
	stagedOut := filepath.Join(stage, fpkName)
	if st, err := os.Stat(stagedOut); err != nil || st.Size() < 1024 {
		return "", fmt.Errorf("fnpack 未产出有效的 %s（请检查上方报错）", fpkName)
	}
	out := filepath.Join(root, fpkName)
	if err := os.Rename(stagedOut, out); err != nil {
		if err2 := copyFile(stagedOut, out); err2 != nil {
			return "", fmt.Errorf("移动打包产物失败: %v / %v", err, err2)
		}
		_ = os.Remove(stagedOut)
	}
	if ver := manifestVersion(); strings.Contains(ver, "-") {
		// [lc-2173] 测试包 = AniBox-<完整版本号>[-arm64].fpk（用户指定：名称用版本号，
		// 不再截取序号；version = x.y.z-N → AniBox-x.y.z-N.fpk）。发布包在 runRelease
		// 按 AniBox-x.y.z.fpk 命名，两支都是「AniBox-版本号」口径。
		named := filepath.Join(root, productName+"-"+ver+archSuffix(arch)+".fpk")
		if err := os.Rename(out, named); err == nil {
			cleanOldDevPackages(named, arch)
			return named, nil
		}
	}
	return out, nil
}

// cleanOldDevPackages 清理 root 与输出目录里的旧测试包（新命名 AniBox-<序号>[-arm64].fpk、
// 历史 Fntv-Plus-<序号>[-arm64].fpk 及 Fntv-Plus-v<序号>.fpk）；发布包 AniBox-x.y.z.fpk 带点，
// 正则天然不匹配、不会误删。
// 只清同架构的包（-arm64 与 amd64 互不干扰）；[lc-2172] arch=all 两族一起清（合一包同时
// 取代两架构旧测试包）。outDir 可为空（不扫）。
func cleanOldDevPackages(keep, arch string) {
	// 兼容各代开发包命名（仅匹配纯序号或带 -N 后缀的测试包，绝不匹配正式包 AniBox-x.y.z[-x86|-arm|-all].fpk）。
	amd64Pats := []string{
		`^(?:AniBox|Fntv-Plus)-(?:v)?\d+(?:-x86)?\.fpk$`,
		`^(?:AniBox|Fntv-Plus)-\d+\.\d+\.\d+-\d+(?:-x86)?\.fpk$`,
	}
	arm64Pats := []string{
		`^(?:AniBox|Fntv-Plus)-(?:v)?\d+(?:-arm64|-arm)\.fpk$`,
		`^(?:AniBox|Fntv-Plus)-\d+\.\d+\.\d+-\d+(?:-arm64|-arm)\.fpk$`,
	}
	allPats := []string{
		`^(?:AniBox|Fntv-Plus)-(?:v)?\d+-all\.fpk$`,
		`^(?:AniBox|Fntv-Plus)-\d+\.\d+\.\d+-\d+-all\.fpk$`,
	}
	var pats []string
	switch arch {
	case archAll:
		pats = append(append(append(pats, allPats...), amd64Pats...), arm64Pats...)
	case archARM64:
		pats = arm64Pats
	default:
		pats = amd64Pats
	}
	res := make([]*regexp.Regexp, 0, len(pats))
	for _, p := range pats {
		res = append(res, regexp.MustCompile(p))
	}
	removed, checked := 0, 0
	for _, dir := range []string{root, filepath.Dir(keep)} {
		entries, err := os.ReadDir(dir)
		if err != nil {
			continue
		}
		for _, e := range entries {
			name := e.Name()
			if e.IsDir() || !strings.HasSuffix(name, ".fpk") ||
				(!strings.HasPrefix(name, productName+"-") && !strings.HasPrefix(name, "Fntv-Plus-")) {
				continue
			}
			matched := false
			for _, re := range res {
				if re.MatchString(name) {
					matched = true
					break
				}
			}
			if !matched {
				continue
			}
			p := filepath.Join(dir, name)
			if p == keep {
				continue
			}
			checked++
			if err := os.Remove(p); err == nil {
				fmt.Printf("       已清理旧包: %s\n", name)
				removed++
			}
		}
	}
	if removed == 0 && checked == 0 {
		fmt.Println("       无旧开发包需要清理")
	}
}

// findFnpack 依次查找 tools/fnpack.exe、用户 Downloads 下的 fnpack*。
func findFnpack() (string, error) {
	local := filepath.Join(root, "tools", "fnpack.exe")
	if _, err := os.Stat(local); err == nil {
		return local, nil
	}
	home, _ := os.UserHomeDir()
	hits, _ := filepath.Glob(filepath.Join(home, "Downloads", "fnpack*"))
	sort.Strings(hits)
	for _, h := range hits {
		if st, err := os.Stat(h); err == nil && !st.IsDir() {
			return h, nil
		}
	}
	return "", fmt.Errorf("找不到 fnpack：请把 fnpack-<ver>-windows-amd64 复制为 %s（或放到 Downloads 下）",
		filepath.Join("fpk", "tools", "fnpack.exe"))
}

// devCommitVersion 开发测试版号 = <发布版基号>-<序号>，严格递增（数字预发布后缀形态）。
// 序号取三者最大：git 提交数（只数 fpk/ 目录）、历史痕迹最大包号+1、manifest 当前序号。
func devCommitVersion() string {
	base := manifestGetString("release_version", "")
	if base == "" {
		ver := manifestVersion()
		if m := regexp.MustCompile(`^\d+\.\d+\.\d+`).FindString(ver); m != "" {
			base = m
		} else {
			base = "1.0.0"
		}
	}
	cur := 0
	if ver := manifestVersion(); strings.HasPrefix(ver, base+"-") {
		if n, err := strconv.Atoi(strings.TrimPrefix(ver, base+"-")); err == nil {
			cur = n
		}
	}
	seq := cur
	if n, ok := maxHistorySeq(); ok && n > seq {
		seq = n
	}
	seq++
	gitCount := exec.Command("git", "rev-list", "--count", "HEAD", "--", ".")
	gitCount.Dir = root
	if out, err := gitCount.Output(); err == nil {
		if n, err := strconv.Atoi(strings.TrimSpace(string(out))); err == nil && n > seq {
			return base + "-" + strconv.Itoa(n)
		}
	}
	return base + "-" + strconv.Itoa(seq)
}

// maxHistorySeq 扫根目录与输出目录里的 AniBox-<数字>[-arm64].fpk（兼容历史 Fntv-Plus-*），
// 返回最大 N（包挪进 release/ 后痕迹依然可追；序号与架构无关，两个架构共用一套序列）。
func maxHistorySeq() (int, bool) {
	// 兼容三代命名：Fntv-Plus-v123.fpk、Fntv-Plus-123.fpk、AniBox-123.fpk /
	// AniBox-123-arm64.fpk，以及 [lc-2173] 版本号形态 AniBox-1.4.0-123.fpk（可选 -arm64）。
	// 取尾部「-<数字>」为序号；发布包 AniBox-x.y.z.fpk 无序号尾巴，不匹配。
	re := regexp.MustCompile(`^(?:AniBox|Fntv-Plus)-(?:v)?(?:\d+\.\d+\.\d+-)?(\d+)(?:-arm64|-arm|-x86|-all)?\.fpk$`)
	max, ok := 0, false
	for _, dir := range []string{root, defaultOutDir()} {
		entries, err := os.ReadDir(dir)
		if err != nil {
			continue
		}
		for _, e := range entries {
			if e.IsDir() {
				continue
			}
			if m := re.FindStringSubmatch(e.Name()); m != nil {
				if n, err := strconv.Atoi(m[1]); err == nil && n > max {
					max, ok = n, true
				}
			}
		}
	}
	return max, ok
}

// writeVersion 把 version 写回 manifest（开发版流程用；发布版号存 release_version 独立键）。
func writeVersion(ver string) {
	path := filepath.Join(root, "manifest")
	data, err := os.ReadFile(path)
	if err != nil {
		return
	}
	updated := regexp.MustCompile(`(?m)^(\s*version\s*=\s*)\S+`).ReplaceAllString(string(data), "${1}"+ver)
	updated = strings.ReplaceAll(strings.ReplaceAll(updated, "\r\n", "\n"), "\r", "\n")
	_ = os.WriteFile(path, []byte(updated), 0o644)
}

func manifestVersion() string {
	data, err := os.ReadFile(filepath.Join(root, "manifest"))
	if err != nil {
		return "?"
	}
	m := regexp.MustCompile(`(?m)^\s*version\s*=\s*(\S+)`).FindStringSubmatch(string(data))
	if len(m) < 2 {
		return "?"
	}
	return strings.TrimSpace(m[1])
}

func manifestAppName() string {
	return manifestGetString("appname", "anibox")
}

// copyAppDir 复制 app/ 到打包临时目录，其中 server/ 仅保留本次目标二进制，
// 避免历史遗留二进制（如更名前的 fntvplus 或非当前架构的 *-arm64）被夹带进 .fpk。
func copyAppDir(src, dst string, allowedServerBins map[string]bool) error {
	return filepath.WalkDir(src, func(p string, d os.DirEntry, err error) error {
		if err != nil {
			return err
		}
		rel, err := filepath.Rel(src, p)
		if err != nil {
			return err
		}
		norm := filepath.ToSlash(rel)
		if !d.IsDir() && strings.HasPrefix(norm, "server/") {
			base := filepath.Base(p)
			if !allowedServerBins[base] {
				fmt.Printf("[skip] staging 忽略非当前包目标二进制: app/%s\n", norm)
				return nil
			}
		}
		target := filepath.Join(dst, rel)
		if d.IsDir() {
			return os.MkdirAll(target, 0o755)
		}
		return copyFile(p, target)
	})
}

func manifestGetString(key, def string) string {
	data, err := os.ReadFile(filepath.Join(root, "manifest"))
	if err != nil {
		return def
	}
	m := regexp.MustCompile(`(?m)^\s*` + key + `\s*=\s*(\S+)`).FindStringSubmatch(string(data))
	if len(m) < 2 {
		return def
	}
	return strings.TrimSpace(m[1])
}

// manifestSetString 写 manifest 的 key=value（display_name / release_version / version）。
func manifestSetString(key, value string) error {
	path := filepath.Join(root, "manifest")
	data, err := os.ReadFile(path)
	if err != nil {
		return err
	}
	re := regexp.MustCompile(`(?m)^(` + key + `\s*=\s*)\S*`)
	if !re.Match(data) {
		return fmt.Errorf("manifest 缺少键: %s", key)
	}
	updated := strings.ReplaceAll(strings.ReplaceAll(re.ReplaceAllString(string(data), "${1}"+value), "\r\n", "\n"), "\r", "\n")
	return os.WriteFile(path, []byte(updated), 0o644)
}

func copyFile(src, dst string) error {
	in, err := os.Open(src)
	if err != nil {
		return err
	}
	defer in.Close()
	if err := os.MkdirAll(filepath.Dir(dst), 0o755); err != nil {
		return err
	}
	out, err := os.Create(dst)
	if err != nil {
		return err
	}
	defer out.Close()
	_, err = io.Copy(out, in)
	return err
}
