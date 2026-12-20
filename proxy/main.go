package main

import (
	"os"
	"proxy/internal/logic"
	"proxy/pkg/logger"
)

func main() {
	logger.SetLevel(logger.INFO)
	logger.SetColor(false)

	addr := os.Getenv("ANIBOX_PROXY_ADDR")
	if addr == "" {
		addr = "127.0.0.1:22346"
	}
	err := logic.RunApiServer(addr)
	if err != nil {
		panic("启动服务器失败: " + err.Error())
	}
}
