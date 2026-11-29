package main

import (
	"encoding/base64"
	"io"
	"net/http"
	"os"
	"sync"
	"time"
)

const (
	dexFile    = "data/modules/latest.dex"
	maxDexSize = 4 << 20 // 4 МБ
)

var dexMu sync.RWMutex

// DexInfo — статус хранимого DEX-модуля.
type DexInfo struct {
	HasDex    bool      `json:"has_dex"`
	Size      int64     `json:"size,omitempty"`
	UpdatedAt time.Time `json:"updated_at,omitempty"`
}

// handleDexUpload POST /api/dex
// multipart: file=<bytes> — принимает валидный .dex (magic "dex\n"), сохраняет атомарно.
func handleDexUpload(auth *AuthStore) http.HandlerFunc {
	return auth.RequireJSON(func(w http.ResponseWriter, r *http.Request) {
		u := userFromCtx(r)
		if u.Role != RoleOwner && u.Role != RoleAdmin {
			writeJSON(w, http.StatusForbidden, map[string]string{"error": "нет доступа"})
			return
		}
		if err := r.ParseMultipartForm(maxDexSize + 1<<20); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "multipart: " + err.Error()})
			return
		}
		fh, _, err := r.FormFile("file")
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "file обязателен"})
			return
		}
		defer fh.Close()

		data, err := io.ReadAll(io.LimitReader(fh, maxDexSize+1))
		if err != nil {
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "чтение: " + err.Error()})
			return
		}
		if int64(len(data)) > maxDexSize {
			writeJSON(w, http.StatusRequestEntityTooLarge, map[string]string{"error": "DEX > 4 МБ"})
			return
		}
		// DEX magic: "dex\n" (4 байта)
		if len(data) < 8 || string(data[:4]) != "dex\n" {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "не DEX-файл (неверный magic)"})
			return
		}
		if err := os.MkdirAll("data/modules", 0755); err != nil {
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "mkdir: " + err.Error()})
			return
		}
		dexMu.Lock()
		tmp := dexFile + ".tmp"
		if err := os.WriteFile(tmp, data, 0644); err != nil {
			dexMu.Unlock()
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "запись: " + err.Error()})
			return
		}
		if err := os.Rename(tmp, dexFile); err != nil {
			_ = os.Remove(tmp)
			dexMu.Unlock()
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "rename: " + err.Error()})
			return
		}
		dexMu.Unlock()

		fi, _ := os.Stat(dexFile)
		info := DexInfo{HasDex: true, Size: int64(len(data))}
		if fi != nil {
			info.UpdatedAt = fi.ModTime().UTC()
		}
		writeJSON(w, http.StatusOK, info)
	})
}

// handleDexInfo GET /api/dex — возвращает статус текущего DEX.
func handleDexInfo(auth *AuthStore) http.HandlerFunc {
	return auth.RequireJSON(func(w http.ResponseWriter, r *http.Request) {
		dexMu.RLock()
		fi, err := os.Stat(dexFile)
		dexMu.RUnlock()
		if err != nil {
			writeJSON(w, http.StatusOK, DexInfo{HasDex: false})
			return
		}
		writeJSON(w, http.StatusOK, DexInfo{
			HasDex:    true,
			Size:      fi.Size(),
			UpdatedAt: fi.ModTime().UTC(),
		})
	})
}

// handleDexDeploy POST /api/dex/deploy
// Принимает X-Module-Key вместо сессии — используется из Gradle/CI.
// Сохраняет DEX и немедленно рассылает на все устройства.
func handleDexDeploy(store *ConfigStore, hub *Hub) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		key := store.Get().ModuleKey
		if key == "" || r.Header.Get("X-Module-Key") != key {
			writeJSON(w, http.StatusUnauthorized, map[string]string{"error": "неверный ключ"})
			return
		}
		if err := r.ParseMultipartForm(maxDexSize + 1<<20); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "multipart: " + err.Error()})
			return
		}
		fh, _, err := r.FormFile("file")
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "file обязателен"})
			return
		}
		defer fh.Close()
		data, err := io.ReadAll(io.LimitReader(fh, maxDexSize+1))
		if err != nil {
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "чтение: " + err.Error()})
			return
		}
		if int64(len(data)) > maxDexSize {
			writeJSON(w, http.StatusRequestEntityTooLarge, map[string]string{"error": "DEX > 4 МБ"})
			return
		}
		if len(data) < 8 || string(data[:4]) != "dex\n" {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "не DEX-файл"})
			return
		}
		if err := os.MkdirAll("data/modules", 0755); err != nil {
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "mkdir: " + err.Error()})
			return
		}
		dexMu.Lock()
		tmp := dexFile + ".tmp"
		if wErr := os.WriteFile(tmp, data, 0644); wErr != nil {
			dexMu.Unlock()
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "запись: " + wErr.Error()})
			return
		}
		_ = os.Rename(tmp, dexFile)
		dexMu.Unlock()

		online, queued, pushErr := hub.BroadcastDex()
		resp := map[string]any{"size": len(data), "online": online, "queued": queued}
		if pushErr != nil {
			resp["push_error"] = pushErr.Error()
		}
		writeJSON(w, http.StatusOK, resp)
	}
}

// loadDexBase64 читает DEX с диска и возвращает base64-строку.
// Вызывается под dexMu.RLock() внутри.
func loadDexBase64() (string, error) {
	dexMu.RLock()
	data, err := os.ReadFile(dexFile)
	dexMu.RUnlock()
	if err != nil {
		return "", err
	}
	return base64.StdEncoding.EncodeToString(data), nil
}
