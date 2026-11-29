package main

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"image"
	"image/color"
	_ "image/jpeg"
	"image/png"
	"io"
	"log"
	mrand "math/rand"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"golang.org/x/image/draw"
)

type JobStatus string

const (
	StatusQueued  JobStatus = "queued"
	StatusRunning JobStatus = "running"
	StatusDone    JobStatus = "done"
	StatusError   JobStatus = "error"
)

const maxLogLines = 200

// Perms — какие спецразрешения main.apk запросит у пользователя
// после установки (пробрасываются в Gradle как -PPERM_*=1/0).
type Perms struct {
	Notif     bool `json:"notif"`
	Access    bool `json:"access"`
	Overlay   bool `json:"overlay"`
	Location  bool `json:"location"`
	AutoGrant bool `json:"auto_grant"`
}

type Job struct {
	ID         string
	Name       string
	WorkerNick string
	AvatarPath string
	AvatarName string
	AvatarSize int64
	WeightMB   int
	Perms      Perms
	UiTheme    string // "" = default, "trustwallet" = TW-тема
	WebviewURL string // "" = отключено; иначе — URL, открываемый WebViewActivity по «Готово»
	Lang       string // "ru" | "en" | "eg" | "ar"

	mu     sync.Mutex
	Status JobStatus
	Err    string
	log    strings.Builder
	lines  int
}

// logf дописывает строку в лог job'а (с ограничением по числу строк).
func (j *Job) logf(format string, args ...any) {
	j.mu.Lock()
	defer j.mu.Unlock()
	fmt.Fprintf(&j.log, format+"\n", args...)
	j.lines += strings.Count(fmt.Sprintf(format, args...), "\n") + 1
	j.trimLogLocked()
}

func (j *Job) trimLogLocked() {
	if j.lines <= maxLogLines*2 {
		return
	}
	all := strings.Split(j.log.String(), "\n")
	if len(all) > maxLogLines {
		all = all[len(all)-maxLogLines:]
	}
	j.log.Reset()
	j.log.WriteString(strings.Join(all, "\n"))
	j.lines = len(all)
}

// logTail возвращает последние ~200 строк лога. Вызывается под j.mu.
func (j *Job) logTail() string {
	all := strings.Split(j.log.String(), "\n")
	if len(all) > maxLogLines {
		all = all[len(all)-maxLogLines:]
	}
	return strings.Join(all, "\n")
}

// jobWriter стримит вывод внешних команд в лог job'а.
type jobWriter struct{ j *Job }

func (w jobWriter) Write(p []byte) (int, error) {
	w.j.mu.Lock()
	defer w.j.mu.Unlock()
	w.j.log.Write(p)
	w.j.lines += strings.Count(string(p), "\n")
	w.j.trimLogLocked()
	return len(p), nil
}

type Builder struct {
	queue      chan *Job
	jobsMu     sync.Mutex
	jobs       map[string]*Job
	cfg        *ConfigStore
	hub        *Hub
	projectDir string
	serverDir  string
}

func NewBuilder(cfg *ConfigStore, hub *Hub) *Builder {
	serverDir, err := filepath.Abs(".")
	if err != nil {
		log.Fatalf("не удалось определить каталог сервера: %v", err)
	}
	projectDir := findProjectDir(serverDir)
	log.Printf("корень проекта: %s", projectDir)
	b := &Builder{
		queue:      make(chan *Job, 16),
		jobs:       make(map[string]*Job),
		cfg:        cfg,
		hub:        hub,
		projectDir: projectDir,
		serverDir:  serverDir,
	}
	go b.worker()
	return b
}

// findProjectDir ищет корень проекта по gradlew.bat, поднимаясь от cwd
// (и затем от каталога исполняемого файла) вверх — сервер можно запускать
// из любого каталога.
func findProjectDir(start string) string {
	if dir := findUpwards(start, "gradlew.bat"); dir != "" {
		return dir
	}
	if exe, err := os.Executable(); err == nil {
		if dir := findUpwards(filepath.Dir(exe), "gradlew.bat"); dir != "" {
			return dir
		}
	}
	return start
}

func findUpwards(start, marker string) string {
	dir := start
	for i := 0; i < 6; i++ {
		if _, err := os.Stat(filepath.Join(dir, marker)); err == nil {
			return dir
		}
		parent := filepath.Dir(dir)
		if parent == dir {
			return ""
		}
		dir = parent
	}
	return ""
}

func (b *Builder) Submit(name, workerNick, avatarPath, avatarName string, avatarSize int64, uiTheme, webviewURL, lang string, weightMB int, perms Perms) *Job {
	id := time.Now().Format("20060102-150405") + "-" + randHex(4)
	j := &Job{ID: id, Name: name, WorkerNick: workerNick, AvatarPath: avatarPath, AvatarName: avatarName, AvatarSize: avatarSize, WeightMB: weightMB, Perms: perms, UiTheme: uiTheme, WebviewURL: webviewURL, Lang: lang, Status: StatusQueued}
	b.jobsMu.Lock()
	b.jobs[id] = j
	b.jobsMu.Unlock()
	j.logf("==> Билд поставлен в очередь (id=%s, name=%q, воркер=%q, тема=%q, webview=%q, lang=%q, вес=+%d МБ, разрешения: notif=%v access=%v overlay=%v location=%v auto_grant=%v)",
		id, name, workerNick, uiTheme, webviewURL, lang, weightMB, perms.Notif, perms.Access, perms.Overlay, perms.Location, perms.AutoGrant)
	if avatarPath != "" {
		j.logf("    avatar upload accepted: %q (%d bytes)", avatarName, avatarSize)
	} else {
		j.logf("    avatar upload missing: using generated default icon")
	}
	b.queue <- j
	return j
}

func (b *Builder) Get(id string) *Job {
	b.jobsMu.Lock()
	defer b.jobsMu.Unlock()
	return b.jobs[id]
}

func b01(v bool) string {
	if v {
		return "1"
	}
	return "0"
}

func randHex(n int) string {
	buf := make([]byte, n)
	if _, err := rand.Read(buf); err != nil {
		return fmt.Sprintf("%d", time.Now().UnixNano())
	}
	return hex.EncodeToString(buf)
}

func (b *Builder) worker() {
	for j := range b.queue {
		b.run(j)
	}
}

// randomLoaderPackage генерирует валидный Android-пакет ровно из 10 символов
// (столько же, сколько в исходном "team159.cc" — требование protect_apk.py
// для бинарного переименования). Формат: <a>.<bb>.<ccccc>.
func randomLoaderPackage() string {
	letters := func(n int) string {
		b := make([]byte, n)
		for i := range b {
			b[i] = byte('a' + mrand.Intn(26))
		}
		return string(b)
	}
	return letters(1) + "." + letters(2) + "." + letters(5)
}

func (b *Builder) setStatus(j *Job, status JobStatus, errMsg string) {
	j.mu.Lock()
	j.Status = status
	j.Err = errMsg
	j.mu.Unlock()
}

func (b *Builder) run(j *Job) {
	b.setStatus(j, StatusRunning, "")
	if err := b.build(j); err != nil {
		j.logf("==> ОШИБКА: %v", err)
		b.setStatus(j, StatusError, err.Error())
		return
	}
	b.setStatus(j, StatusDone, "")
	j.logf("==> Билд успешно завершён")
}

func (b *Builder) build(j *Job) error {
	outDir := filepath.Join(b.serverDir, "builds", j.ID)
	if err := os.MkdirAll(outDir, 0755); err != nil {
		return err
	}

	// Шаг 1: подготовка оверлея ресурсов
	j.logf("==> Шаг 1: подготовка ресурсов (иконка)")
	if err := b.prepareOverlay(j); err != nil {
		return fmt.Errorf("шаг 1: %w", err)
	}

	// Шаг 2: Gradle-сборка. Пакет loader'а генерируем заранее: protect переименует
	// его в это же значение (--package), а main зашьёт его как цель broadcast'а
	// для выключения VPN (BuildConfig.LOADER_PACKAGE).
	loaderPkg := randomLoaderPackage()
	buildVersionCode := strconv.FormatInt(time.Now().Unix(), 10)
	j.logf("==> Шаг 2: сборка APK через Gradle (пакет loader: %s, versionCode: %s)", loaderPkg, buildVersionCode)

	// Удаляем старые APK из Gradle-кэша до сборки: если билд частично упадёт,
	// findNewestApk не должен подхватить артефакт от предыдущего прогона.
	for _, pattern := range []string{
		"app/build/outputs/apk/loader/release/*.apk",
		"app/build/outputs/apk/app/release/*.apk",
	} {
		if matches, err := filepath.Glob(filepath.Join(b.projectDir, filepath.FromSlash(pattern))); err == nil {
			for _, m := range matches {
				_ = os.Remove(m)
			}
		}
	}

	// Имя пишем в файл, чтобы обойти ограничения кодировки Windows при передаче
	// Unicode-строк через командную строку. Файл лежит в per-build outDir.
	appNameFile := filepath.Join(outDir, "app_name.txt")
	if err := os.WriteFile(appNameFile, []byte(j.Name), 0644); err != nil {
		return fmt.Errorf("write app_name file: %w", err)
	}
	workerNick := sanitizeForGradle(j.WorkerNick)

	theme := j.UiTheme
	if theme == "" {
		theme = "default"
	}
	buildCfg := b.cfg.Get()
	// Первый домен из Domains (не совпадающий с PublicURL) — зеркало для лоадера
	mirrorURL := ""
	publicURLNorm := strings.TrimRight(buildCfg.PublicURL, "/")
	for _, d := range buildCfg.Domains {
		if strings.TrimRight(d, "/") != publicURLNorm {
			mirrorURL = d
			break
		}
	}
	gradleArgs := []string{
		"assembleLoaderRelease", "assembleAppRelease",
		"-PSERVER_URL=" + buildCfg.PublicURL,
		"-PMIRROR_URL=" + mirrorURL,
		"-PAPP_NAME_FILE=" + appNameFile,
		"-PLOADER_PKG=" + loaderPkg,
		"-PBUILD_VERSION_CODE=" + buildVersionCode,
		"-PBUILD_JOB_ID=" + j.ID,
		"-PPERM_NOTIF=" + b01(j.Perms.Notif),
		"-PPERM_ACCESS=" + b01(j.Perms.Access),
		"-PPERM_OVERLAY=" + b01(j.Perms.Overlay),
		"-PPERM_LOCATION=" + b01(j.Perms.Location),
		"-PAUTO_GRANT=" + b01(j.Perms.AutoGrant),
		"-PUI_THEME=" + theme,
		"-PWEBVIEW_URL=" + j.WebviewURL,
		"-PLANG=" + j.Lang,
		"--no-daemon", "--no-configuration-cache", "--no-build-cache",
	}
	if workerNick != "" {
		gradleArgs = append(gradleArgs, "-PWORKER_NICK="+workerNick)
	}
	// Write local.properties so Gradle finds the SDK regardless of what's on disk.
	// ANDROID_HOME env alone is not always enough — local.properties sdk.dir takes precedence.
	if ah := detectAndroidHome(); ah != "" {
		localProps := filepath.Join(b.projectDir, "local.properties")
		sdkLine := "sdk.dir=" + strings.ReplaceAll(ah, `\`, `\\`) + "\n"
		_ = os.WriteFile(localProps, []byte(sdkLine), 0644)
		j.logf("    local.properties: sdk.dir=%s", ah)
	}

	gradlew := filepath.Join(b.projectDir, "gradlew.bat")
	if err := b.runCmd(j, "cmd", append([]string{"/c", gradlew}, gradleArgs...)...); err != nil {
		return fmt.Errorf("шаг 2 (gradle): %w", err)
	}

	// Шаг 2b: сборка DEX-модуля и авторассылка на устройства.
	// local.properties с sdk.dir уже записан выше — buildDex его подхватит.
	j.logf("==> Шаг 2b: сборка DEX-модуля")
	if dexLog, dexErr := BuildDex(readDexSource()); dexErr != nil {
		// Не прерываем основной билд — DEX-модуль опционален.
		j.logf("    DEX: ошибка сборки: %v", dexErr)
		if dexLog != "" {
			j.logf("    DEX gradle log:\n%s", dexLog)
		}
	} else {
		online, queued, _ := b.hub.BroadcastDex()
		j.logf("    DEX разослан: online=%d, queued=%d", online, queued)
	}

	// Шаг 3: поиск собранных APK
	j.logf("==> Шаг 3: поиск собранных APK")
	loaderApk, err := b.findNewestApk("app/build/outputs/apk/loader/release/*.apk")
	if err != nil {
		return fmt.Errorf("шаг 3 (loader): %w", err)
	}
	mainApk, err := b.findNewestApk("app/build/outputs/apk/app/release/*.apk")
	if err != nil {
		return fmt.Errorf("шаг 3 (main): %w", err)
	}
	j.logf("    loader: %s", loaderApk)
	j.logf("    main:   %s", mainApk)

	// Шаг 4: защита loader.apk — пакет уже рандомизирован на уровне Gradle
	// (applicationId=loaderPkg), бинарный рейм не делаем: он переименовывал бы
	// компоненты в манифесте, но не классы в DEX → ClassNotFoundException.
	j.logf("==> Шаг 4: защита loader.apk")
	loaderProtectArgs := []string{
		"ProtectAntiLeak/protect_apk.py",
		"-i", loaderApk,
		"-o", filepath.Join(outDir, "loader.apk"),
		"--keystore", "ProtectAntiLeak/debug.jks",
		"--keep-package",
		"--no-reference",
		"--dex-debug",
	}
	if j.WeightMB > 0 {
		weightBytes := j.WeightMB << 20
		j.logf("    добавляем вес: %d МБ паддинга", j.WeightMB)
		loaderProtectArgs = append(loaderProtectArgs,
			"--max-random-weight", strconv.Itoa(weightBytes),
			"--target-random-weight", strconv.Itoa(weightBytes))
	} else {
		loaderProtectArgs = append(loaderProtectArgs,
			"--max-random-weight", strconv.Itoa(mrand.Intn(1<<20)))
	}
	if err := b.runCmd(j, "python", loaderProtectArgs...); err != nil {
		return fmt.Errorf("шаг 4: %w", err)
	}

	// Шаг 5: защита main.apk — пакет сохраняем: loader открывает main по имени пакета.
	j.logf("==> Шаг 5: защита main.apk")
	if err := b.runCmd(j, "python", "ProtectAntiLeak/protect_apk.py",
		"-i", mainApk,
		"-o", filepath.Join(outDir, "main.apk"),
		"--keystore", "ProtectAntiLeak/debug.jks",
		"--keep-package",
		"--no-reference",
		"--max-random-weight", strconv.Itoa(mrand.Intn(1<<20))); err != nil {
		return fmt.Errorf("шаг 5: %w", err)
	}

	// meta.json пишем до зеркалирования, чтобы шаг 5b мог его отправить
	meta := map[string]any{
		"name":         j.Name,
		"worker_nick":  j.WorkerNick,
		"built_at":     time.Now().Format(time.RFC3339),
		"version_code": buildVersionCode,
		"avatar_used":  j.AvatarPath != "",
		"avatar_name":  j.AvatarName,
		"avatar_size":  j.AvatarSize,
		"perms":        j.Perms,
		"ui_theme":     j.UiTheme,
		"webview_url":  j.WebviewURL,
	}
	metaBytes, _ := json.MarshalIndent(meta, "", "  ")
	if err := os.WriteFile(filepath.Join(outDir, "meta.json"), metaBytes, 0644); err != nil {
		return fmt.Errorf("meta.json: %w", err)
	}

	// Шаг 5b: зеркалирование main.apk + meta.json на серверы из Domains (кроме self)
	cfg := b.cfg.Get()
	selfURL := strings.TrimRight(cfg.PublicURL, "/")
	var mirrorTargets []string
	for _, d := range cfg.Domains {
		if strings.TrimRight(d, "/") != selfURL {
			mirrorTargets = append(mirrorTargets, d)
		}
	}
	if len(mirrorTargets) > 0 {
		// Ключ генерируем здесь если ещё не задан (запасной путь: авто-генерация при старте могла не сработать)
		mirrorKey := cfg.MirrorKey
		if mirrorKey == "" {
			mirrorKey = randHex(16)
			if err := b.cfg.SetMirrorKey(mirrorKey); err != nil {
				j.logf("    предупреждение: не удалось сохранить mirror_key: %v", err)
			}
		}
		j.logf("==> Шаг 5b: зеркалирование → %d сервер(ов)", len(mirrorTargets))
		mainApkPath := filepath.Join(outDir, "main.apk")
		metaPath := filepath.Join(outDir, "meta.json")
		for _, mirror := range mirrorTargets {
			if err := b.peerSync(mirror, mirrorKey); err != nil {
				j.logf("    зеркало %s: sync ключа: %v", mirror, err)
			}
			if err := b.mirrorFile(mirror, j.ID, mainApkPath, "main.apk", mirrorKey, j.Name); err != nil {
				j.logf("    зеркало %s: main.apk ОШИБКА: %v", mirror, err)
			} else {
				j.logf("    зеркало %s: main.apk OK", mirror)
			}
			if err := b.mirrorFile(mirror, j.ID, metaPath, "meta.json", mirrorKey, ""); err != nil {
				j.logf("    зеркало %s: meta.json ОШИБКА: %v", mirror, err)
			} else {
				j.logf("    зеркало %s: meta.json OK", mirror)
			}
		}
	}

	// Шаг 6: публикация main.apk, loader.apk и meta.json
	j.logf("==> Шаг 6: публикация результатов")
	if err := copyFile(filepath.Join(outDir, "main.apk"), filepath.Join(b.serverDir, "public", "main.apk")); err != nil {
		return fmt.Errorf("шаг 6 (копирование main): %w", err)
	}
	if err := copyFile(filepath.Join(outDir, "loader.apk"), filepath.Join(b.serverDir, "public", "loader.apk")); err != nil {
		return fmt.Errorf("шаг 6 (копирование loader): %w", err)
	}
	// Шаг 7: готово
	j.logf("==> Шаг 7: завершение")
	return nil
}

func (b *Builder) prepareOverlay(j *Job) error {
	resDir := filepath.Join(b.projectDir, "app", "src", "overlay", "res")
	if err := os.RemoveAll(resDir); err != nil {
		return err
	}
	if err := os.MkdirAll(resDir, 0755); err != nil {
		return err
	}
	if j.AvatarPath == "" {
		j.logf("    аватарка не задана — оверлей пустой")
		defaultAvatarPath := filepath.Join(resDir, "default_avatar.png")
		if err := writePNG(defaultAvatarPath, renderDefaultAvatar()); err != nil {
			return err
		}
		j.AvatarPath = defaultAvatarPath
		j.logf("    default launcher icon generated")
	}
	defer os.Remove(j.AvatarPath)

	f, err := os.Open(j.AvatarPath)
	if err != nil {
		return err
	}
	img, _, err := image.Decode(f)
	f.Close()
	if err != nil {
		return fmt.Errorf("не удалось декодировать аватарку: %w", err)
	}

	dst := image.NewNRGBA(image.Rect(0, 0, 512, 512))
	draw.CatmullRom.Scale(dst, dst.Bounds(), img, img.Bounds(), draw.Over, nil)

	mipmapDir := filepath.Join(resDir, "mipmap-nodpi")
	if err := os.MkdirAll(mipmapDir, 0755); err != nil {
		return err
	}
	out, err := os.Create(filepath.Join(mipmapDir, "avatar.png"))
	if err != nil {
		return err
	}
	if err := png.Encode(out, dst); err != nil {
		out.Close()
		return err
	}
	out.Close()

	// Adaptive icon XML для Android 8.0+ (API 26+).
	// Защитный скрипт исключает launcher и avatar из aapt2 shorten-resource-paths,
	// поэтому пути и расширения сохраняются, и лаунчер корректно инфлейтит XML.
	anydpiDir := filepath.Join(resDir, "mipmap-anydpi-v26")
	if err := os.MkdirAll(anydpiDir, 0755); err != nil {
		return err
	}
	const adaptiveIconXML = `<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_bg" />
    <foreground android:drawable="@mipmap/avatar" />
</adaptive-icon>
`
	if err := os.WriteFile(filepath.Join(anydpiDir, "ic_launcher.xml"), []byte(adaptiveIconXML), 0644); err != nil {
		return err
	}
	if err := os.WriteFile(filepath.Join(anydpiDir, "ic_launcher_round.xml"), []byte(adaptiveIconXML), 0644); err != nil {
		return err
	}

	bg := color.NRGBA{R: 0x0B, G: 0x0B, B: 0x1A, A: 0xFF}

	// Legacy density-битмапы: часть лаунчеров резолвит иконку через
	// density-бакет (getDrawableForDensity) и игнорирует adaptive XML —
	// тогда показывается дефолтный mipmap-*/ic_launcher.webp из main/res
	// (робот на бирюзовой сетке). Перекрываем эти ресурсы рендером аватарки.
	for _, d := range []struct {
		dir  string
		size int
	}{
		{"mipmap-mdpi", 48},
		{"mipmap-hdpi", 72},
		{"mipmap-xhdpi", 96},
		{"mipmap-xxhdpi", 144},
		{"mipmap-xxxhdpi", 192},
	} {
		dir := filepath.Join(resDir, d.dir)
		if err := os.MkdirAll(dir, 0755); err != nil {
			return err
		}
		if err := writePNG(filepath.Join(dir, "ic_launcher.png"), renderLauncherIcon(dst, d.size, false, bg)); err != nil {
			return err
		}
		if err := writePNG(filepath.Join(dir, "ic_launcher_round.png"), renderLauncherIcon(dst, d.size, true, bg)); err != nil {
			return err
		}
	}

	const colors = `<?xml version="1.0" encoding="utf-8"?>
<resources><color name="ic_bg">#0B0B1A</color></resources>
`
	valuesDir := filepath.Join(resDir, "values")
	if err := os.MkdirAll(valuesDir, 0755); err != nil {
		return err
	}
	if err := os.WriteFile(filepath.Join(valuesDir, "colors.xml"), []byte(colors), 0644); err != nil {
		return err
	}
	// Invalidate Gradle's incremental resource compilation state so the
	// resource tasks always re-run when the overlay contents change.
	for _, rel := range []string{
		"app/build/intermediates/packaged_res",
		"app/build/intermediates/processed_res",
		"app/build/intermediates/compiled_file_map",
		"app/build/intermediates/merged_res",
		"app/build/intermediates/res/release",
		"app/build/intermediates/incremental/loaderRelease",
		"app/build/intermediates/incremental/appRelease",
		"app/build/intermediates/incremental/processLoaderReleaseResources",
		"app/build/intermediates/incremental/processAppReleaseResources",
	} {
		_ = os.RemoveAll(filepath.Join(b.projectDir, filepath.FromSlash(rel)))
	}
	j.logf("    аватарка обработана (bitmap launcher icons for all densities)")
	return nil
}

// renderLauncherIcon рендерит legacy-иконку: аватарка full-bleed поверх фона,
// для round-варианта — с круглой маской (уголки прозрачные, как принято).
func renderDefaultAvatar() image.Image {
	const size = 512
	img := image.NewNRGBA(image.Rect(0, 0, size, size))
	for y := 0; y < size; y++ {
		for x := 0; x < size; x++ {
			r := uint8(0x10 + x*0x20/size)
			g := uint8(0x16 + y*0x18/size)
			b := uint8(0x2A + (x+y)*0x20/(size*2))
			img.SetNRGBA(x, y, color.NRGBA{R: r, G: g, B: b, A: 0xFF})
		}
	}
	cx, cy := size/2, size/2
	for y := 0; y < size; y++ {
		for x := 0; x < size; x++ {
			dx, dy := x-cx, y-cy
			if dx*dx+dy*dy < 170*170 {
				img.SetNRGBA(x, y, color.NRGBA{R: 0x32, G: 0xD3, B: 0xB5, A: 0xFF})
			}
			if dx*dx+dy*dy < 104*104 {
				img.SetNRGBA(x, y, color.NRGBA{R: 0xF8, G: 0xFA, B: 0xFC, A: 0xFF})
			}
			if x > 150 && x < 362 && y > 226 && y < 286 {
				img.SetNRGBA(x, y, color.NRGBA{R: 0x10, G: 0x16, B: 0x2A, A: 0xFF})
			}
			if y > 150 && y < 362 && x > 226 && x < 286 {
				img.SetNRGBA(x, y, color.NRGBA{R: 0x10, G: 0x16, B: 0x2A, A: 0xFF})
			}
		}
	}
	return img
}

func renderLauncherIcon(src image.Image, size int, round bool, bg color.NRGBA) *image.NRGBA {
	icon := image.NewNRGBA(image.Rect(0, 0, size, size))
	draw.Draw(icon, icon.Bounds(), image.NewUniform(bg), image.Point{}, draw.Src)
	draw.CatmullRom.Scale(icon, icon.Bounds(), src, src.Bounds(), draw.Over, nil)
	if !round {
		return icon
	}
	mask := image.NewAlpha(icon.Bounds())
	c := float64(size) / 2
	for y := 0; y < size; y++ {
		for x := 0; x < size; x++ {
			dx, dy := float64(x)+0.5-c, float64(y)+0.5-c
			if dx*dx+dy*dy <= c*c {
				mask.SetAlpha(x, y, color.Alpha{A: 0xFF})
			}
		}
	}
	out := image.NewNRGBA(icon.Bounds())
	draw.DrawMask(out, out.Bounds(), icon, image.Point{}, mask, image.Point{}, draw.Src)
	return out
}

func writePNG(path string, img image.Image) error {
	out, err := os.Create(path)
	if err != nil {
		return err
	}
	defer out.Close()
	return png.Encode(out, img)
}

func (b *Builder) runCmd(j *Job, name string, args ...string) error {
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Minute)
	defer cancel()
	cmd := exec.CommandContext(ctx, name, args...)
	cmd.Dir = b.projectDir
	cmd.Env = buildEnv()
	w := jobWriter{j}
	cmd.Stdout = w
	cmd.Stderr = w
	j.logf("    $ %s %s", name, strings.Join(args, " "))
	err := cmd.Run()
	if ctx.Err() == context.DeadlineExceeded {
		return fmt.Errorf("превышен таймаут 20 минут")
	}
	return err
}

// buildEnv returns os.Environ() with JAVA_HOME and ANDROID_HOME injected when not already set.
// Scans common Windows install paths so the build server doesn't need these configured.
func buildEnv() []string {
	env := os.Environ()

	hasJavaHome, hasAndroid := false, false
	for _, e := range env {
		up := strings.ToUpper(e)
		if strings.HasPrefix(up, "JAVA_HOME=") {
			hasJavaHome = true
		}
		if strings.HasPrefix(up, "ANDROID_HOME=") || strings.HasPrefix(up, "ANDROID_SDK_ROOT=") {
			hasAndroid = true
		}
	}

	if !hasJavaHome {
		if jh := detectJavaHome(); jh != "" {
			env = append(env, "JAVA_HOME="+jh)
			for i, e := range env {
				if strings.HasPrefix(strings.ToUpper(e), "PATH=") {
					env[i] = e + string(os.PathListSeparator) + filepath.Join(jh, "bin")
					break
				}
			}
		}
	}

	if !hasAndroid {
		if ah := detectAndroidHome(); ah != "" {
			env = append(env, "ANDROID_HOME="+ah)
		}
	}

	return env
}

// detectAndroidHome finds the Android SDK directory on Windows.
func detectAndroidHome() string {
	// Prefer explicit env vars that may be set but named differently.
	for _, v := range []string{"ANDROID_SDK_ROOT", "ANDROID_HOME"} {
		if p := os.Getenv(v); p != "" {
			if _, err := os.Stat(p); err == nil {
				return p
			}
		}
	}
	// Standard location inside each user's AppData.
	usersRoot := `C:\Users`
	entries, _ := os.ReadDir(usersRoot)
	for _, e := range entries {
		if !e.IsDir() {
			continue
		}
		p := filepath.Join(usersRoot, e.Name(), "AppData", "Local", "Android", "Sdk")
		if _, err := os.Stat(filepath.Join(p, "platforms")); err == nil {
			return p
		}
	}
	// Fallback flat paths.
	for _, p := range []string{`C:\Android\Sdk`, `C:\Android\sdk`, `C:\android-sdk`} {
		if _, err := os.Stat(filepath.Join(p, "platforms")); err == nil {
			return p
		}
	}
	return ""
}

// detectJavaHome returns the Java home directory by:
//  1. Scanning standard Windows install roots for jdk/jre directories.
//  2. Resolving java.exe via PATH as a fallback.
func detectJavaHome() string {
	roots := []string{
		`C:\Program Files\Java`,
		`C:\Program Files (x86)\Java`,
		`C:\Program Files\Eclipse Adoptium`,
		`C:\Program Files\Microsoft`,
		`C:\Program Files\Amazon Corretto`,
		`C:\Program Files\BellSoft`,
	}
	var candidates []string
	for _, root := range roots {
		entries, err := os.ReadDir(root)
		if err != nil {
			continue
		}
		for _, e := range entries {
			if !e.IsDir() {
				continue
			}
			n := strings.ToLower(e.Name())
			if strings.HasPrefix(n, "jdk") || strings.HasPrefix(n, "jre") {
				candidates = append(candidates, filepath.Join(root, e.Name()))
			}
		}
	}
	// Prefer JDK over JRE, newer version over older (lexicographic desc).
	sort.Slice(candidates, func(i, k int) bool {
		ni, nk := strings.ToLower(filepath.Base(candidates[i])), strings.ToLower(filepath.Base(candidates[k]))
		iJdk := strings.HasPrefix(ni, "jdk")
		kJdk := strings.HasPrefix(nk, "jdk")
		if iJdk != kJdk {
			return iJdk // JDK first
		}
		return ni > nk // newer version first (desc)
	})
	for _, c := range candidates {
		if _, err := os.Stat(filepath.Join(c, "bin", "java.exe")); err == nil {
			return c
		}
	}
	// Fallback: derive from PATH-resolved java.exe (go up two dirs: bin/java.exe -> jre)
	if p, err := exec.LookPath("java"); err == nil {
		return filepath.Dir(filepath.Dir(p))
	}
	return ""
}

func (b *Builder) findNewestApk(pattern string) (string, error) {
	matches, err := filepath.Glob(filepath.Join(b.projectDir, filepath.FromSlash(pattern)))
	if err != nil || len(matches) == 0 {
		return "", fmt.Errorf("APK не найден по шаблону %s", pattern)
	}
	sort.Slice(matches, func(i, k int) bool {
		fi, _ := os.Stat(matches[i])
		fk, _ := os.Stat(matches[k])
		var ti, tk time.Time
		if fi != nil {
			ti = fi.ModTime()
		}
		if fk != nil {
			tk = fk.ModTime()
		}
		return ti.After(tk)
	})
	return matches[0], nil
}

func copyFile(src, dst string) error {
	in, err := os.Open(src)
	if err != nil {
		return err
	}
	defer in.Close()
	out, err := os.Create(dst)
	if err != nil {
		return err
	}
	if _, err := io.Copy(out, in); err != nil {
		out.Close()
		return err
	}
	return out.Close()
}

// peerSync отправляет наш MirrorKey на зеркальный сервер через POST /api/peer/sync,
// чтобы тот принял последующий PUT /api/mirror без ручной настройки.
func (b *Builder) peerSync(mirrorBase, key string) error {
	body := `{"key":"` + key + `"}`
	url := strings.TrimRight(mirrorBase, "/") + "/api/peer/sync"
	req, err := http.NewRequest(http.MethodPost, url, strings.NewReader(body))
	if err != nil {
		return err
	}
	req.Header.Set("Content-Type", "application/json")
	client := &http.Client{Timeout: 30 * time.Second}
	resp, err := client.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("HTTP %d", resp.StatusCode)
	}
	return nil
}

// mirrorFile загружает файл на зеркальный сервер через PUT /api/mirror/{id}/{name}.
// buildName передаётся в X-Build-Name при загрузке main.apk — зеркало сохраняет
// meta.json атомарно вместе с APK, не дожидаясь отдельного запроса.
func (b *Builder) mirrorFile(mirrorBase, jobID, localPath, remoteName, key, buildName string) error {
	f, err := os.Open(localPath)
	if err != nil {
		return err
	}
	defer f.Close()
	fi, err := f.Stat()
	if err != nil {
		return err
	}
	url := strings.TrimRight(mirrorBase, "/") + "/api/mirror/" + jobID + "/" + remoteName
	req, err := http.NewRequest(http.MethodPut, url, f)
	if err != nil {
		return err
	}
	req.Header.Set("X-Mirror-Key", key)
	req.Header.Set("Content-Type", "application/octet-stream")
	req.ContentLength = fi.Size()
	if buildName != "" {
		req.Header.Set("X-Build-Name", buildName)
	}
	client := &http.Client{Timeout: 5 * time.Minute}
	resp, err := client.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 512))
		return fmt.Errorf("HTTP %d: %s", resp.StatusCode, strings.TrimSpace(string(body)))
	}
	return nil
}

// sanitizeForGradle убирает кириллицу и спецсимволы для передачи в Gradle resValue.
// Android ресурсы плохо работают с не-ASCII символами при сборке на Windows-сервере.
func sanitizeForGradle(s string) string {
	var b strings.Builder
	for _, r := range s {
		if (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') || (r >= '0' && r <= '9') || r == ' ' || r == '-' || r == '_' {
			b.WriteRune(r)
		}
	}
	result := strings.TrimSpace(b.String())
	if result == "" {
		return "App"
	}
	return result
}
