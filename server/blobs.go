package main

import (
	"crypto/rand"
	"encoding/hex"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strings"
)

const (
	maxBlobBytes = 25 << 20 // 25 МБ
	maxBlobs     = 20
)

var blobContentTypes = map[string]string{
	".mp3":  "audio/mpeg",
	".m4a":  "audio/mp4",
	".aac":  "audio/aac",
	".ogg":  "audio/ogg",
	".oga":  "audio/ogg",
	".opus": "audio/ogg",
	".wav":  "audio/wav",
	".flac": "audio/flac",
	".png":  "image/png",
	".jpg":  "image/jpeg",
	".jpeg": "image/jpeg",
	".webp": "image/webp",
	".gif":  "image/gif",
	".bmp":  "image/bmp",
}

func sanitizeBlobExt(name string) string {
	ext := strings.ToLower(filepath.Ext(name))
	if len(ext) < 2 || len(ext) > 6 {
		return ".bin"
	}
	for _, r := range ext[1:] {
		if r < 'a' || r > 'z' {
			return ".bin"
		}
	}
	return ext
}

func pruneBlobs() {
	entries, err := filepath.Glob("uploads/blob-*")
	if err != nil || len(entries) <= maxBlobs {
		return
	}
	sort.Slice(entries, func(i, j int) bool {
		fi, _ := os.Stat(entries[i])
		fj, _ := os.Stat(entries[j])
		if fi == nil || fj == nil {
			return entries[i] < entries[j]
		}
		return fi.ModTime().Before(fj.ModTime())
	})
	for _, old := range entries[:len(entries)-maxBlobs] {
		_ = os.Remove(old)
	}
}

// POST /api/upload — multipart, поле "file". Ответ: {"id","url"} (absolute для устройства).
func handleBlobUpload(store *ConfigStore) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if err := r.ParseMultipartForm(maxBlobBytes); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "некорректная форма"})
			return
		}
		file, header, err := r.FormFile("file")
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "файл обязателен"})
			return
		}
		defer file.Close()
		if header.Size > maxBlobBytes {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "файл больше 25 МБ"})
			return
		}

		raw := make([]byte, 12)
		if _, err := rand.Read(raw); err != nil {
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "rng"})
			return
		}
		id := hex.EncodeToString(raw)
		name := "blob-" + id + sanitizeBlobExt(header.Filename)
		path := filepath.Join("uploads", name)

		out, err := os.Create(path)
		if err != nil {
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "не удалось сохранить файл"})
			return
		}
		if _, err := io.Copy(out, io.LimitReader(file, maxBlobBytes)); err != nil {
			out.Close()
			os.Remove(path)
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "не удалось сохранить файл"})
			return
		}
		out.Close()
		pruneBlobs()

		base := strings.TrimRight(store.Get().PublicURL, "/")
		writeJSON(w, http.StatusOK, map[string]string{
			"id":  name,
			"url": base + "/api/blob/" + name,
		})
	}
}

// GET /api/blob/{id} — публичная отдача (скачивает устройство без сессии).
func handleBlob(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	// Формат строго blob-<24 hex>.<ext>: без слэшей и точек-traversal.
	if !strings.HasPrefix(id, "blob-") || len(id) > 44 || strings.ContainsAny(id, `/\`) {
		http.NotFound(w, r)
		return
	}
	core := strings.TrimPrefix(id, "blob-")
	dot := strings.IndexByte(core, '.')
	hexPart := core
	if dot >= 0 {
		hexPart = core[:dot]
		if strings.Contains(core[dot+1:], ".") {
			http.NotFound(w, r)
			return
		}
	}
	if len(hexPart) != 24 {
		http.NotFound(w, r)
		return
	}
	for _, c := range hexPart {
		if !((c >= 'a' && c <= 'f') || (c >= '0' && c <= '9')) {
			http.NotFound(w, r)
			return
		}
	}
	path := filepath.Join("uploads", id)
	if _, err := os.Stat(path); err != nil {
		http.NotFound(w, r)
		return
	}
	ct := blobContentTypes[strings.ToLower(filepath.Ext(id))]
	if ct == "" {
		ct = "application/octet-stream"
	}
	w.Header().Set("Content-Type", ct)
	w.Header().Set("Cache-Control", "no-store")
	http.ServeFile(w, r, path)
}
