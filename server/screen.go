package main

import (
	"time"

	"github.com/gorilla/websocket"
)

// writeBinaryLocked пишет бинарный WS-фрейм; вызывается только под h.mu.
func writeBinaryLocked(conn *websocket.Conn, data []byte) bool {
	_ = conn.SetWriteDeadline(time.Now().Add(10 * time.Second))
	if err := conn.WriteMessage(websocket.BinaryMessage, data); err != nil {
		_ = conn.Close()
		return false
	}
	return true
}

// frameToWatchersLocked форвардит JPEG-кадр устройства uid всем подписанным
// UI-коннекшенам; под h.mu.
func (h *Hub) frameToWatchersLocked(uid string, data []byte) {
	for conn, cli := range h.ui {
		if !cli.watched[uid] {
			continue
		}
		if !writeBinaryLocked(conn, data) {
			delete(h.ui, conn)
		}
	}
}

// eventToWatchersLocked шлёт событие (screen_state, mic_state) только
// watchers uid; под h.mu.
func (h *Hub) eventToWatchersLocked(uid string, payload map[string]any) {
	for conn, cli := range h.ui {
		if !cli.watched[uid] {
			continue
		}
		if !writeLocked(conn, payload) {
			delete(h.ui, conn)
		}
	}
}

// screenEventToWatchersLocked шлёт событие screen_state только watchers uid;
// под h.mu.
func (h *Hub) screenEventToWatchersLocked(uid string, payload map[string]any) {
	h.eventToWatchersLocked(uid, payload)
}

// screenOfflineLocked вызывается при disconnect устройства: чистит подписки
// на его экран и рассылает watchers screen_state/mic_state offline; под h.mu.
func (h *Hub) screenOfflineLocked(uid string) {
	screenMsg := map[string]any{
		"type":   "event",
		"event":  "screen_state",
		"active": false,
		"error":  "offline",
		"id":     uid,
		"uid":    uid,
	}
	micMsg := map[string]any{
		"type":   "event",
		"event":  "mic_state",
		"active": false,
		"error":  "offline",
		"id":     uid,
		"uid":    uid,
	}
	for conn, cli := range h.ui {
		if !cli.watched[uid] {
			continue
		}
		delete(cli.watched, uid)
		ok := writeLocked(conn, screenMsg)
		ok = writeLocked(conn, micMsg) && ok
		if !ok {
			delete(h.ui, conn)
		}
	}
}
