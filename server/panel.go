package main

import (
	"io"
	"net/http"
	"os"
	"path/filepath"
	"time"
)

const (
	panelDir     = "panel"
	maxPanelSize = 8 << 20 // 8 МБ
)

type PanelFileInfo struct {
	Name      string    `json:"name"`
	Size      int64     `json:"size"`
	UpdatedAt time.Time `json:"updated_at"`
	Source    string    `json:"source"` // "disk" | "embed"
}

// handlePanelList GET /api/panel
// Возвращает статус всех разрешённых файлов: disk (переопределён) или embed (встроенный).
func handlePanelList(auth *AuthStore) http.HandlerFunc {
	return auth.RequireJSON(func(w http.ResponseWriter, r *http.Request) {
		u := userFromCtx(r)
		if u.Role != RoleOwner && u.Role != RoleAdmin {
			writeJSON(w, http.StatusForbidden, map[string]string{"error": "нет доступа"})
			return
		}

		var result []PanelFileInfo
		for name := range panelAllowed {
			info := PanelFileInfo{Name: name, Source: "embed"}
			diskPath := filepath.Join(panelDir, name)
			if fi, err := os.Stat(diskPath); err == nil {
				info.Source = "disk"
				info.Size = fi.Size()
				info.UpdatedAt = fi.ModTime().UTC()
			}
			result = append(result, info)
		}
		writeJSON(w, http.StatusOK, result)
	})
}

// handlePanelUpload POST /api/panel
// multipart: file=<содержимое>, name=<index.html|style.css|login.html|login.css>
// Сохраняет файл в panel/ — сервер начинает отдавать его немедленно.
func handlePanelUpload(auth *AuthStore) http.HandlerFunc {
	return auth.RequireJSON(func(w http.ResponseWriter, r *http.Request) {
		u := userFromCtx(r)
		if u.Role != RoleOwner && u.Role != RoleAdmin {
			writeJSON(w, http.StatusForbidden, map[string]string{"error": "нет доступа"})
			return
		}

		if err := r.ParseMultipartForm(maxPanelSize + 1<<20); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "multipart: " + err.Error()})
			return
		}

		name := r.FormValue("name")
		if _, ok := panelAllowed[name]; !ok {
			writeJSON(w, http.StatusBadRequest, map[string]string{
				"error": "разрешены только: index.html, style.css, login.html, login.css",
			})
			return
		}

		fh, _, err := r.FormFile("file")
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "file обязателен"})
			return
		}
		defer fh.Close()

		data, err := io.ReadAll(io.LimitReader(fh, maxPanelSize+1))
		if err != nil {
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "чтение: " + err.Error()})
			return
		}
		if int64(len(data)) > maxPanelSize {
			writeJSON(w, http.StatusRequestEntityTooLarge, map[string]string{"error": "файл > 8 МБ"})
			return
		}

		diskPath := filepath.Join(panelDir, name)
		// Атомарная запись через временный файл — читающие горутины не увидят наполовину записанный файл.
		tmp := diskPath + ".tmp"
		if err := os.WriteFile(tmp, data, 0644); err != nil {
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "запись: " + err.Error()})
			return
		}
		if err := os.Rename(tmp, diskPath); err != nil {
			_ = os.Remove(tmp)
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "rename: " + err.Error()})
			return
		}

		fi, _ := os.Stat(diskPath)
		info := PanelFileInfo{Name: name, Source: "disk", Size: int64(len(data))}
		if fi != nil {
			info.UpdatedAt = fi.ModTime().UTC()
		}
		writeJSON(w, http.StatusOK, info)
	})
}

// handlePanelDelete DELETE /api/panel/{file}
// Удаляет disk-override — сервер снова начинает отдавать встроенный файл.
func handlePanelDelete(auth *AuthStore) http.HandlerFunc {
	return auth.RequireJSON(func(w http.ResponseWriter, r *http.Request) {
		u := userFromCtx(r)
		if u.Role != RoleOwner && u.Role != RoleAdmin {
			writeJSON(w, http.StatusForbidden, map[string]string{"error": "нет доступа"})
			return
		}

		name := r.PathValue("file")
		if _, ok := panelAllowed[name]; !ok {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "неизвестный файл"})
			return
		}

		diskPath := filepath.Join(panelDir, name)
		if err := os.Remove(diskPath); err != nil && !os.IsNotExist(err) {
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "name": name, "source": "embed"})
	})
}
