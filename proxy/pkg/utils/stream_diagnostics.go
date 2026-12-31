package utils

import (
	"bytes"
	"context"
	"encoding/hex"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"
)

// LooksLikeMediaHead 校验前 16 字节是否命中主流音视频容器魔数（对齐 Zerk-Play QuarkCdnProxy._looksLikeMedia）：
// EBML(MKV/WebM)、ISO-BMFF(MP4/MOV ftyp)、RIFF(AVI/WAV)、MPEG-TS(0x47)、FLV、OggS、ID3。
// 用于在夸克/百度并发滑窗代理探活阶段拦截 CDN 伪装 206 返回的 HTML/JSON/错误文本，避免黑屏。
func LooksLikeMediaHead(head []byte) bool {
	at := func(offset int, sig ...byte) bool {
		if len(head) < offset+len(sig) {
			return false
		}
		return bytes.Equal(head[offset:offset+len(sig)], sig)
	}
	return at(0, 0x1a, 0x45, 0xdf, 0xa3) || // EBML / Matroska / WebM
		at(4, 0x66, 0x74, 0x79, 0x70) || // ....ftyp (MP4 / MOV / M4V)
		at(0, 0x52, 0x49, 0x46, 0x46) || // RIFF (AVI / WAV)
		at(0, 0x47) || // MPEG-TS sync byte
		at(0, 0x46, 0x4c, 0x56) || // FLV
		at(0, 0x4f, 0x67, 0x67, 0x53) || // OggS
		at(0, 0x49, 0x44, 0x33) || // ID3
		at(0, 0x00, 0x00, 0x01, 0xba) || // MPEG-PS
		at(0, 0x00, 0x00, 0x01, 0xb3) // MPEG video sequence
}

// SniffHlsPrefix 忽略 UTF-8 BOM 与前导空白，判断响应前 64 字节是否为 #EXTM3U 播放列表。
func SniffHlsPrefix(head []byte) bool {
	trimmed := bytes.TrimPrefix(head, []byte{0xEF, 0xBB, 0xBF})
	trimmed = bytes.TrimLeft(trimmed, " \t\r\n")
	return bytes.HasPrefix(trimmed, []byte("#EXTM3U"))
}

// FormatHeadDiagnostic 生成可读的流失败诊断摘要（对齐 Zerk-Play FnOsPlayback._inspectHead）。
func FormatHeadDiagnostic(transport, reason string, statusCode int, contentType string, head []byte) string {
	tag := strings.TrimSpace(transport)
	if tag == "" {
		tag = "stream"
	}
	sample := head
	if len(sample) > 32 {
		sample = sample[:32]
	}
	hexStr := hex.EncodeToString(sample)
	asciiLen := len(sample)
	if asciiLen > 16 {
		asciiLen = 16
	}
	asciiBuf := make([]byte, asciiLen)
	for i := 0; i < asciiLen; i++ {
		b := sample[i]
		if b >= 32 && b < 127 {
			asciiBuf[i] = b
		} else {
			asciiBuf[i] = '.'
		}
	}
	ct := strings.TrimSpace(contentType)
	if ct == "" {
		ct = "-"
	}
	base := fmt.Sprintf("[%s]", tag)
	if strings.TrimSpace(reason) != "" {
		base += " " + strings.TrimSpace(reason)
	}
	if statusCode > 0 {
		return fmt.Sprintf("%s | http=%d ctype=%s head=%s (%s)", base, statusCode, ct, hexStr, string(asciiBuf))
	}
	return base
}

// InspectUpstreamHead 轻量请求目标前 32 字节（6s 超时），用于全部回退均失败时输出明确诊断详情。
func InspectUpstreamHead(
	parentCtx context.Context,
	client *http.Client,
	targetURL string,
	headers map[string]string,
	transport string,
	reason string,
) string {
	ctx, cancel := context.WithTimeout(parentCtx, 6*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, targetURL, nil)
	if err != nil {
		return FormatHeadDiagnostic(transport, reason+" / build req: "+err.Error(), 0, "", nil)
	}
	for k, v := range headers {
		if strings.TrimSpace(k) != "" && strings.TrimSpace(v) != "" {
			req.Header.Set(k, v)
		}
	}
	req.Header.Set("Range", "bytes=0-31")
	req.Header.Set("Accept-Encoding", "identity")
	resp, err := client.Do(req)
	if err != nil {
		return FormatHeadDiagnostic(transport, reason+" / probe: "+err.Error(), 0, "", nil)
	}
	defer resp.Body.Close()
	buf, _ := io.ReadAll(io.LimitReader(resp.Body, 32))
	return FormatHeadDiagnostic(transport, reason, resp.StatusCode, resp.Header.Get("Content-Type"), buf)
}
