// ws.go —— 统一网关 WebSocket 处理器（/app/fntvplus/ws）。
//
// 依据飞牛官方《统一网关》文档「WebSocket」章节：
//   - 复用同一个网关前缀 (/app/fntvplus) 与 Unix Socket，挂载于稳定子路径 /app/fntvplus/ws；
//   - 连接建立时从 context 读取由 fnOS 统一网关注入的可信身份并绑定到连接生命周期（X-Trim-Userid）；
//   - 绝不信任 WebSocket 消息体中由客户端传入的用户 ID。
// 零第三方依赖实现标准 RFC 6455 握手与文本/控制帧处理（ping/pong + 状态响应）。
package gateway

import (
	"bufio"
	"crypto/sha1"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"errors"
	"io"
	"log"
	"net/http"
	"strings"
	"time"
)

const wsGUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

// WSHandler 返回绑定统一网关身份上下文的 WebSocket 处理器。
func WSHandler() http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if !strings.EqualFold(r.Header.Get("Upgrade"), "websocket") {
			http.Error(w, "websocket upgrade required", http.StatusUpgradeRequired)
			return
		}
		key := strings.TrimSpace(r.Header.Get("Sec-WebSocket-Key"))
		if key == "" {
			http.Error(w, "missing Sec-WebSocket-Key", http.StatusBadRequest)
			return
		}

		// 连接建立即锁定当前可信网关身份（之后整个连接只使用此 user，忽略客户端消息内的任何 userId）
		user := FromContext(r.Context())
		if user.ViaGateway && !user.Authenticated() {
			http.Error(w, "unauthorized gateway session", http.StatusUnauthorized)
			return
		}

		hj, ok := w.(http.Hijacker)
		if !ok {
			http.Error(w, "hijack unsupported", http.StatusInternalServerError)
			return
		}
		conn, rw, err := hj.Hijack()
		if err != nil {
			log.Printf("[gateway-ws] hijack failed: %v", err)
			return
		}
		defer conn.Close()

		sum := sha1.Sum([]byte(key + wsGUID))
		accept := base64.StdEncoding.EncodeToString(sum[:])
		resp := "HTTP/1.1 101 Switching Protocols\r\n" +
			"Upgrade: websocket\r\n" +
			"Connection: Upgrade\r\n" +
			"Sec-WebSocket-Accept: " + accept + "\r\n\r\n"
		if _, err := rw.WriteString(resp); err != nil {
			return
		}
		if err := rw.Flush(); err != nil {
			return
		}

		log.Printf("[gateway-ws] connected scope=%s uid=%q user=%q admin=%v",
			user.ScopeKey(), user.UID, user.Username, user.IsAdmin)

		// 首帧下发网关绑定的可信会话上下文
		welcome, _ := json.Marshal(map[string]any{
			"type":       "welcome",
			"uid":        user.UID,
			"username":   user.Username,
			"isAdmin":    user.IsAdmin,
			"viaGateway": user.ViaGateway,
			"ts":         time.Now().Unix(),
		})
		_ = writeWSFrame(conn, 0x1, welcome)

		for {
			_ = conn.SetReadDeadline(time.Now().Add(120 * time.Second))
			opcode, payload, err := readWSFrame(rw.Reader)
			if err != nil {
				return
			}
			switch opcode {
			case 0x8: // Close
				_ = writeWSFrame(conn, 0x8, nil)
				return
			case 0x9: // Ping
				_ = writeWSFrame(conn, 0xA, payload)
			case 0x1: // Text
				var msg struct {
					Type string `json:"type"`
				}
				_ = json.Unmarshal(payload, &msg)
				switch msg.Type {
				case "ping":
					out, _ := json.Marshal(map[string]any{
						"type":       "pong",
						"uid":        user.UID,
						"username":   user.Username,
						"isAdmin":    user.IsAdmin,
						"viaGateway": user.ViaGateway,
						"ts":         time.Now().Unix(),
					})
					if err := writeWSFrame(conn, 0x1, out); err != nil {
						return
					}
				case "whoami":
					out, _ := json.Marshal(map[string]any{
						"type":    "identity",
						"gateway": user,
					})
					if err := writeWSFrame(conn, 0x1, out); err != nil {
						return
					}
				}
			}
		}
	}
}

func readWSFrame(r *bufio.Reader) (byte, []byte, error) {
	hdr := make([]byte, 2)
	if _, err := io.ReadFull(r, hdr); err != nil {
		return 0, nil, err
	}
	opcode := hdr[0] & 0x0F
	masked := (hdr[1] & 0x80) != 0
	length := uint64(hdr[1] & 0x7F)
	switch length {
	case 126:
		var ext [2]byte
		if _, err := io.ReadFull(r, ext[:]); err != nil {
			return 0, nil, err
		}
		length = uint64(binary.BigEndian.Uint16(ext[:]))
	case 127:
		var ext [8]byte
		if _, err := io.ReadFull(r, ext[:]); err != nil {
			return 0, nil, err
		}
		length = binary.BigEndian.Uint64(ext[:])
	}
	if length > 64*1024 {
		return 0, nil, errors.New("frame too large")
	}
	var mask [4]byte
	if masked {
		if _, err := io.ReadFull(r, mask[:]); err != nil {
			return 0, nil, err
		}
	}
	payload := make([]byte, length)
	if _, err := io.ReadFull(r, payload); err != nil {
		return 0, nil, err
	}
	if masked {
		for i := range payload {
			payload[i] ^= mask[i%4]
		}
	}
	return opcode, payload, nil
}

func writeWSFrame(w io.Writer, opcode byte, payload []byte) error {
	var hdr [10]byte
	hdr[0] = 0x80 | (opcode & 0x0F)
	n := len(payload)
	hl := 2
	switch {
	case n < 126:
		hdr[1] = byte(n)
	case n <= 65535:
		hdr[1] = 126
		binary.BigEndian.PutUint16(hdr[2:4], uint16(n))
		hl = 4
	default:
		hdr[1] = 127
		binary.BigEndian.PutUint64(hdr[2:10], uint64(n))
		hl = 10
	}
	if _, err := w.Write(hdr[:hl]); err != nil {
		return err
	}
	if n > 0 {
		_, err := w.Write(payload)
		return err
	}
	return nil
}
