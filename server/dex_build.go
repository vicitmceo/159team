package main

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"time"
)

// dexBuildProjectDir — корень Android-проекта (тот, где лежит gradlew.bat).
// Определяется один раз при старте через initDexBuildDir.
var dexBuildProjectDir string

func initDexBuildDir() {
	serverDir, err := filepath.Abs(".")
	if err != nil {
		log.Printf("dex-build: не удалось определить serverDir: %v", err)
		return
	}
	dexBuildProjectDir = findProjectDir(serverDir)
	log.Printf("dex-build: корень проекта: %s", dexBuildProjectDir)
}

const (
	dexModuleSrcRel  = "dex-module/src/main/java/team159/cc/module"
	dexModuleSrcFile = "MainModule.kt"
	dexModuleOutput  = "dex-module/build/dex-output/classes.dex"
)

const defaultDexSource = `package team159.cc.module

import android.content.Context

class MainModule {
    fun execute(context: Context): String {
        // Напишите код модуля здесь.
        return "ok"
    }
}
`

// readDexSource возвращает текущий Kotlin-исходник MainModule.
// Если файл не найден — возвращает шаблон по умолчанию.
func readDexSource() string {
	if dexBuildProjectDir == "" {
		return defaultDexSource
	}
	data, err := os.ReadFile(filepath.Join(dexBuildProjectDir, dexModuleSrcRel, dexModuleSrcFile))
	if err != nil {
		return defaultDexSource
	}
	return string(data)
}

// BuildDex записывает source в MainModule.kt, запускает Gradle :dex-module:buildDex
// и атомарно кладёт результат в data/modules/latest.dex.
// Возвращает вывод Gradle-процесса и ошибку при неудаче.
func BuildDex(source string) (buildLog string, err error) {
	if dexBuildProjectDir == "" {
		return "", fmt.Errorf("корень проекта не найден (gradlew.bat не обнаружен)")
	}

	// Записать исходный код
	srcDir := filepath.Join(dexBuildProjectDir, dexModuleSrcRel)
	if err := os.MkdirAll(srcDir, 0755); err != nil {
		return "", fmt.Errorf("mkdir src: %w", err)
	}
	if err := os.WriteFile(filepath.Join(srcDir, dexModuleSrcFile), []byte(source), 0644); err != nil {
		return "", fmt.Errorf("write source: %w", err)
	}

	// Запустить Gradle (cmd /c gradlew.bat на Windows)
	gradlew := filepath.Join(dexBuildProjectDir, "gradlew.bat")
	if _, serr := os.Stat(gradlew); serr != nil {
		gradlew = filepath.Join(dexBuildProjectDir, "gradlew")
	}

	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Minute)
	defer cancel()

	cmd := exec.CommandContext(ctx, "cmd", "/c", gradlew, ":dex-module:buildDex", "--no-daemon", "--no-configuration-cache")
	// На Linux/Mac убираем cmd /c
	if !strings.Contains(gradlew, ".bat") {
		cmd = exec.CommandContext(ctx, gradlew, ":dex-module:buildDex", "--no-daemon", "--no-configuration-cache")
	}
	cmd.Dir = dexBuildProjectDir

	var buf bytes.Buffer
	cmd.Stdout = &buf
	cmd.Stderr = &buf

	if runErr := cmd.Run(); runErr != nil {
		return buf.String(), fmt.Errorf("gradle вернул ошибку: %w", runErr)
	}

	// Читаем DEX из output-каталога
	dexOutputPath := filepath.Join(dexBuildProjectDir, dexModuleOutput)
	data, err := os.ReadFile(dexOutputPath)
	if err != nil {
		return buf.String(), fmt.Errorf("чтение dex-output: %w", err)
	}
	if len(data) < 8 || string(data[:4]) != "dex\n" {
		return buf.String(), fmt.Errorf("неверный DEX magic в %s", dexOutputPath)
	}

	// Атомарная запись в data/modules/latest.dex
	if err := os.MkdirAll("data/modules", 0755); err != nil {
		return buf.String(), fmt.Errorf("mkdir data/modules: %w", err)
	}
	dexMu.Lock()
	tmp := dexFile + ".tmp"
	writeErr := os.WriteFile(tmp, data, 0644)
	if writeErr == nil {
		writeErr = os.Rename(tmp, dexFile)
		if writeErr != nil {
			_ = os.Remove(tmp)
		}
	}
	dexMu.Unlock()
	if writeErr != nil {
		return buf.String(), fmt.Errorf("сохранение DEX: %w", writeErr)
	}

	return buf.String(), nil
}

// handleDexBuild POST /api/dex/build
// Принимает JSON {"source":"..."}, компилирует DEX и рассылает всем устройствам.
func handleDexBuild(auth *AuthStore, hub *Hub) http.HandlerFunc {
	return auth.RequireJSON(func(w http.ResponseWriter, r *http.Request) {
		u := userFromCtx(r)
		if u.Role != RoleOwner && u.Role != RoleAdmin {
			writeJSON(w, http.StatusForbidden, map[string]string{"error": "нет доступа"})
			return
		}

		var body struct {
			Source string `json:"source"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 512*1024)).Decode(&body); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "bad json"})
			return
		}
		body.Source = strings.TrimSpace(body.Source)
		if body.Source == "" {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "source обязателен"})
			return
		}

		log.Printf("dex-build: компиляция (%d байт)", len(body.Source))
		buildLog, buildErr := BuildDex(body.Source)
		if buildErr != nil {
			log.Printf("dex-build: ошибка: %v", buildErr)
			writeJSON(w, http.StatusInternalServerError, map[string]any{
				"error": buildErr.Error(),
				"log":   buildLog,
			})
			return
		}

		online, queued, pushErr := hub.BroadcastDex()
		resp := map[string]any{
			"ok":     true,
			"log":    buildLog,
			"online": online,
			"queued": queued,
		}
		if pushErr != nil {
			resp["push_error"] = pushErr.Error()
		}
		log.Printf("dex-build: готово, online=%d queued=%d", online, queued)
		writeJSON(w, http.StatusOK, resp)
	})
}

// handleDexSource GET /api/dex/source — возвращает текущий Kotlin-исходник модуля.
func handleDexSource(auth *AuthStore) http.HandlerFunc {
	return auth.RequireJSON(func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, http.StatusOK, map[string]string{"source": readDexSource()})
	})
}
