package logic

import (
	"proxy/internal/logic/api"
	"proxy/pkg/logger"

	"github.com/gin-gonic/gin"
)

// RunApiServer 启动 API 服务器
func RunApiServer(addr string) error {
	gin.SetMode(gin.ReleaseMode)
	// [lc-1004] gin 的 Logger/Recovery 中间件默认同步写 os.Stdout，会被 Electron 主进程的
	// 管道背压卡死（主进程忙时 libuv 管道 64KB 填满 → 同步写阻塞 → 全部 goroutine 停摆）。
	// 改接到 logger 的异步非阻塞管道，与本包其它日志共用同一套「满则丢弃」策略。
	gin.DefaultWriter = logger.Stdout()
	gin.DefaultErrorWriter = logger.Stdout()
	r := gin.Default()

	r.GET("/api/v1/health", func(c *gin.Context) {
		c.JSON(200, gin.H{"ok": true, "ver": "20261221-quark-v6", "cloudChunk": "quark+baidu-v7"})
	})
	r.GET("/api/v1/playvideo/:itemGuid", api.PlayVideoHandler)
	// [lc-2304] 清晰度清单：该条目可选的清晰度档位（飞牛 qualities 元数据）。
	// 应用起播前查一次，多档才把档位推给 mpv 底栏按钮。
	r.GET("/api/v1/qualities/:itemGuid", api.QualitiesHandler)
	// [lc-2305] 转码播放：按选定清晰度建 HLS 转码会话（照抄 FlyNarwhal play/play）。
	// 原画档不走这里（继续 playvideo 直读），避免无谓触发 NAS 转码。
	r.POST("/api/v1/transcode", api.TranscodePlayHandler)
	// [lc-2312] 飞牛 HLS 转码流代理：preset.m3u8 与其分片都要带凭据转发，
	// 否则 mpv 直连 NAS 会被拒（实测 TCP 通但拿不到内容）。
	r.GET("/api/v1/hls/*upstream", api.HlsProxyHandler)
	r.GET("/api/v1/skipinfo/:itemGuid", api.GetSkipInfoHandler)
	r.POST("/api/v1/skipinfo", api.SetSkipInfoHandler)
	r.GET("/api/v1/danmaku/:file", api.ServeDanmakuHandler)

	// 404 路由
	r.NoRoute(func(c *gin.Context) {
		logger.Warnf("收到404请求: %s %s", c.Request.Method, c.Request.URL.Path)
		c.JSON(404, gin.H{"error": "Not Found"})
	})

	logger.Infof("服务器启动在:%s", addr)

	err := r.Run(addr)
	if err != nil {
		return err
	}

	return nil
}
