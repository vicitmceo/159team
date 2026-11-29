package api

import (
	"archive/zip"
	"bufio"
	"bytes"
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"image"
	"image/png"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"runtime"
	"strconv"
	"strings"
	"time"
)

// resolveAndroidHome returns the Android SDK root directory.
// Priority: ANDROID_HOME env → system env via `reg query` (Windows) →
// well-known default paths.
func resolveAndroidHome() string {
	// 1. Current process env (set before server started)
	if v := os.Getenv("ANDROID_HOME"); v != "" {
		if _, err := os.Stat(v); err == nil {
			return v
		}
	}
	if v := os.Getenv("ANDROID_SDK_ROOT"); v != "" {
		if _, err := os.Stat(v); err == nil {
			return v
		}
	}

	// 2. On Windows: read the machine-level env from registry (survives
	//    being set after the server process was started).
	if runtime.GOOS == "windows" {
		out, err := exec.Command("reg", "query",
			`HKLM\SYSTEM\CurrentControlSet\Control\Session Manager\Environment`,
			"/v", "ANDROID_HOME").Output()
		if err == nil {
			for _, line := range strings.Split(string(out), "\n") {
				if strings.Contains(line, "ANDROID_HOME") {
					parts := strings.SplitN(line, "REG_SZ", 2)
					if len(parts) == 2 {
						v := strings.TrimSpace(parts[1])
						if _, err := os.Stat(v); err == nil {
							return v
						}
					}
					parts = strings.SplitN(line, "REG_EXPAND_SZ", 2)
					if len(parts) == 2 {
						v := strings.TrimSpace(parts[1])
						if _, err := os.Stat(v); err == nil {
							return v
						}
					}
				}
			}
		}
		// 3. Well-known Windows paths
		for _, candidate := range []string{
			`C:\Android`,
			filepath.Join(os.Getenv("LOCALAPPDATA"), "Android", "Sdk"),
			filepath.Join(os.Getenv("USERPROFILE"), "AppData", "Local", "Android", "Sdk"),
		} {
			if candidate == "" {
				continue
			}
			if _, err := os.Stat(filepath.Join(candidate, "platform-tools")); err == nil {
				return candidate
			}
		}
	} else {
		// 4. Well-known Unix paths
		home, _ := os.UserHomeDir()
		for _, candidate := range []string{
			filepath.Join(home, "Android", "Sdk"),
			filepath.Join(home, "Library", "Android", "sdk"),
			"/opt/android-sdk",
		} {
			if _, err := os.Stat(filepath.Join(candidate, "platform-tools")); err == nil {
				return candidate
			}
		}
	}
	return ""
}

// ensureLocalProperties writes local.properties (without BOM) so Gradle always
// finds the SDK regardless of environment inheritance.
func ensureLocalProperties(projectDir, androidHome string) error {
	if androidHome == "" {
		return nil
	}
	// Use forward slashes — Java Properties format accepts both on Windows.
	sdkPath := filepath.ToSlash(androidHome)
	content := "sdk.dir=" + sdkPath + "\n"
	dst := filepath.Join(projectDir, "local.properties")
	return os.WriteFile(dst, []byte(content), 0644)
}

// injectAndroidHome ensures ANDROID_HOME is present in the env slice.
func injectAndroidHome(env []string, androidHome string) []string {
	if androidHome == "" {
		return env
	}
	prefix := "ANDROID_HOME="
	for _, e := range env {
		if strings.HasPrefix(e, prefix) {
			return env // already set
		}
	}
	return append(env, prefix+androidHome)
}

// Flavor coordinates: which sourceSet, which strings.xml key, and where the
// icon files live. Adding a third flavor later means adding another entry.
type flavorInfo struct {
	ID           string // panel id: "main" or "loader"
	Title        string // Human-readable label for the /build page
	SourceSet    string // relative to AndroidProjectDir, e.g. "app/src/main"
	StringKey    string // name in strings.xml (e.g. "app_name" / "loader_app_name")
	DefaultTag   string // color hint for the preview card
	InstallTask  string // Gradle task that assembles + installs on the connected device
	AssembleTask string // Gradle task that only assembles (no device required)
	APKOutputDir string // relative to AndroidProjectDir; where the debug APK lands
}

// Panel currently exposes only the loader flavor. Main is intentionally
// hidden — kept in the table for future re-enable and so existing endpoints
// that look it up by id still work.
var flavors = []flavorInfo{
	{
		ID:           "main",
		Title:        "Основное приложение",
		SourceSet:    "app/src/main",
		StringKey:    "app_name",
		DefaultTag:   "accent",
		InstallTask:  ":app:installAppDebug",
		AssembleTask: ":app:assembleAppDebug",
		APKOutputDir: "app/build/outputs/apk/app/debug",
	},
	{
		ID:           "loader",
		Title:        "Иконка и имя приложения",
		SourceSet:    "app/src/loader",
		StringKey:    "loader_app_name",
		DefaultTag:   "accent",
		InstallTask:  ":app:installLoaderDebug",
		AssembleTask: ":app:assembleLoaderDebug",
		APKOutputDir: "app/build/outputs/apk/loader/debug",
	},
}

// visibleFlavors returns the flavors the /build page renders. Filtering here
// (rather than in the template) keeps the panel state tight — everything
// downstream — routes, cache, install — keeps operating on the full table.
func visibleFlavors() []flavorInfo {
	out := make([]flavorInfo, 0, 1)
	for _, f := range flavors {
		if f.ID == "loader" {
			out = append(out, f)
		}
	}
	return out
}

// BuildStatus is what /build renders per flavor.
type BuildStatus struct {
	ID         string
	Title      string
	StringKey  string
	AppName    string
	IconExists bool // true if the panel-managed foreground PNG is on disk
	DefaultTag string
}

// BuildPage renders the two-card configurator.
func (h *Handler) BuildPage(w http.ResponseWriter, r *http.Request) {
	me := UserFromContext(r)
	if !h.androidRootOK() {
		h.render(w, "build.html", pageData(me, map[string]interface{}{
			"Page":       "build",
			"Title":      "Сборка",
			"Configured": false,
			"HintPath":   h.Config.AndroidProjectDir,
		}))
		return
	}
	vis := visibleFlavors()
	items := make([]BuildStatus, 0, len(vis))
	for _, f := range vis {
		items = append(items, BuildStatus{
			ID:         f.ID,
			Title:      f.Title,
			StringKey:  f.StringKey,
			AppName:    h.readAppName(f),
			IconExists: fileExists(h.iconPath(f)),
			DefaultTag: f.DefaultTag,
		})
	}
	h.render(w, "build.html", pageData(me, map[string]interface{}{
		"Page":       "build",
		"Title":      "Сборка",
		"Configured": true,
		"Flavors":    items,
	}))
}

// BuildSaveName updates <string name="…"> in the flavor's strings.xml.
func (h *Handler) BuildSaveName(w http.ResponseWriter, r *http.Request) {
	_, ok := h.pickFlavor(r)
	if !ok {
		http.Error(w, "unknown flavor", http.StatusBadRequest)
		return
	}
	if err := r.ParseForm(); err != nil {
		http.Error(w, "bad form", http.StatusBadRequest)
		return
	}
	name := strings.TrimSpace(r.FormValue("name"))
	if name == "" {
		http.Error(w, "name is empty", http.StatusBadRequest)
		return
	}
	for _, target := range flavors {
		if err := h.writeAppName(target, name); err != nil {
			http.Error(w, err.Error(), http.StatusInternalServerError)
			return
		}
	}
	w.WriteHeader(http.StatusNoContent)
}

// BuildSaveIcon accepts multipart upload "icon" (PNG) and drops it into
// mipmap-xxxhdpi, plus writes the adaptive-icon XML that references it.
func (h *Handler) BuildSaveIcon(w http.ResponseWriter, r *http.Request) {
	_, ok := h.pickFlavor(r)
	if !ok {
		http.Error(w, "unknown flavor", http.StatusBadRequest)
		return
	}
	if err := r.ParseMultipartForm(20 << 20); err != nil {
		http.Error(w, "bad form", http.StatusBadRequest)
		return
	}
	file, header, err := r.FormFile("icon")
	if err != nil {
		http.Error(w, "no icon file", http.StatusBadRequest)
		return
	}
	defer file.Close()

	if !strings.HasSuffix(strings.ToLower(header.Filename), ".png") {
		http.Error(w, "icon must be a .png", http.StatusBadRequest)
		return
	}

	// Read the PNG bytes once, then write to all flavors.
	iconBytes, err := io.ReadAll(file)
	if err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}

	for _, target := range flavors {
		iconPath := h.iconPath(target)
		if err := os.MkdirAll(filepath.Dir(iconPath), 0755); err != nil {
			http.Error(w, err.Error(), http.StatusInternalServerError)
			return
		}
		if err := os.WriteFile(iconPath, iconBytes, 0644); err != nil {
			http.Error(w, err.Error(), http.StatusInternalServerError)
			return
		}
		if err := h.writeLauncherPNGFallbacks(iconBytes); err != nil {
			http.Error(w, err.Error(), http.StatusInternalServerError)
			return
		}
		if err := h.writeIconXML(target); err != nil {
			http.Error(w, err.Error(), http.StatusInternalServerError)
			return
		}
	}
	w.WriteHeader(http.StatusNoContent)
}

// BuildIconPreview streams the currently-saved icon for a flavor, or 404
// if none was uploaded via the panel yet.
func (h *Handler) BuildIconPreview(w http.ResponseWriter, r *http.Request) {
	f, ok := h.pickFlavor(r)
	if !ok {
		http.NotFound(w, r)
		return
	}
	p := h.iconPath(f)
	if !fileExists(p) {
		http.NotFound(w, r)
		return
	}
	w.Header().Set("Content-Type", "image/png")
	w.Header().Set("Cache-Control", "no-store")
	http.ServeFile(w, r, p)
}

// -----------------------------------------------------------------------
// Internals
// -----------------------------------------------------------------------

func (h *Handler) androidRootOK() bool {
	return true
}

func (h *Handler) pickFlavor(r *http.Request) (flavorInfo, bool) {
	id := r.URL.Query().Get("flavor")
	if id == "" {
		id = r.FormValue("flavor")
	}
	for _, f := range flavors {
		if f.ID == id {
			return f, true
		}
	}
	return flavorInfo{}, false
}

func (h *Handler) sourceSetDir(f flavorInfo) string {
	return filepath.Join(h.Config.AndroidProjectDir, f.SourceSet)
}

func (h *Handler) sharedOverlayResDir() string {
	return filepath.Join(h.Config.AndroidProjectDir, "app", "src", "overlay", "res")
}

func (h *Handler) stringsXMLPath(f flavorInfo) string {
	return filepath.Join(h.sourceSetDir(f), "res", "values", "strings.xml")
}

// The nimbus-managed PNG must live in app/src/overlay/res because Gradle maps
// both product flavors to that resource sourceSet. Writing it into
// app/src/loader/res or app/src/main/res makes the panel preview succeed while
// the assembled APK still uses the stale overlay icon.
func (h *Handler) iconPath(f flavorInfo) string {
	return filepath.Join(h.sharedOverlayResDir(), "mipmap-xxxhdpi", "ic_launcher_nimbus.png")
}

func (h *Handler) readAppName(f flavorInfo) string {
	data, err := os.ReadFile(h.stringsXMLPath(f))
	if err != nil {
		return ""
	}
	re := regexp.MustCompile(`(?s)<string\s+name="` + regexp.QuoteMeta(f.StringKey) + `"[^>]*>(.*?)</string>`)
	m := re.FindStringSubmatch(string(data))
	if len(m) < 2 {
		return ""
	}
	return strings.TrimSpace(m[1])
}

func (h *Handler) writeAppName(f flavorInfo, newName string) error {
	path := h.stringsXMLPath(f)
	data, err := os.ReadFile(path)
	if err != nil {
		return fmt.Errorf("read strings.xml: %w", err)
	}
	re := regexp.MustCompile(`(?s)(<string\s+name="` + regexp.QuoteMeta(f.StringKey) + `"[^>]*>).*?(</string>)`)
	escaped := xmlEscapeInner(newName)
	if !re.Match(data) {
		// Key missing entirely — inject before </resources>. Rare, but
		// keeps a fresh sourceSet working without hand-editing.
		insert := fmt.Sprintf("    <string name=\"%s\">%s</string>\n</resources>", f.StringKey, escaped)
		data = []byte(strings.Replace(string(data), "</resources>", insert, 1))
	} else {
		data = re.ReplaceAll(data, []byte("${1}"+escaped+"${2}"))
	}
	return os.WriteFile(path, data, 0644)
}

// writeIconXML used to lay down adaptive XML. Launcher icons are now bitmap-only:
// the protected APK obfuscates resource file names, and some launchers fall back
// to the Android placeholder when inflating obfuscated adaptive-icon XML.
func (h *Handler) writeIconXML(f flavorInfo) error {
	resDir := h.sharedOverlayResDir()
	draw := filepath.Join(resDir, "drawable")
	if err := os.MkdirAll(draw, 0755); err != nil {
		return err
	}

	bg := `<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android">
    <solid android:color="#131826" />
</shape>
`
	if err := os.WriteFile(filepath.Join(draw, "ic_launcher_nimbus_bg.xml"), []byte(bg), 0644); err != nil {
		return err
	}

	// The loader manifest doesn't set android:icon — without this line the
	// loader would inherit main's icon at manifest-merge time. Make sure the
	// flavor manifest has an <application android:icon="@mipmap/ic_launcher">
	// entry so the flavor's overriding mipmap XML actually wins.
	if f.ID == "loader" {
		if err := ensureLoaderManifestHasIcon(filepath.Join(h.sourceSetDir(f), "AndroidManifest.xml")); err != nil {
			return err
		}
	}
	return nil
}

func (h *Handler) writeLauncherPNGFallbacks(iconBytes []byte) error {
	src, err := png.Decode(bytes.NewReader(iconBytes))
	if err != nil {
		return fmt.Errorf("decode png icon: %w", err)
	}
	resDir := h.sharedOverlayResDir()
	sizes := map[string]int{
		"mipmap-mdpi":        48,
		"mipmap-hdpi":        72,
		"mipmap-xhdpi":       96,
		"mipmap-xxhdpi":      144,
		"mipmap-xxxhdpi":     192,
		"mipmap-anydpi-v26":  192,
	}
	for dir, size := range sizes {
		outDir := filepath.Join(resDir, dir)
		if err := os.MkdirAll(outDir, 0755); err != nil {
			return err
		}
		_ = os.Remove(filepath.Join(outDir, "ic_launcher.xml"))
		_ = os.Remove(filepath.Join(outDir, "ic_launcher_round.xml"))
		img := resizeNearest(src, size, size)
		for _, name := range []string{"ic_launcher.png", "ic_launcher_round.png"} {
			f, err := os.Create(filepath.Join(outDir, name))
			if err != nil {
				return err
			}
			if err := png.Encode(f, img); err != nil {
				_ = f.Close()
				return err
			}
			if err := f.Close(); err != nil {
				return err
			}
		}
	}
	return nil
}

func resizeNearest(src image.Image, width, height int) image.Image {
	dst := image.NewRGBA(image.Rect(0, 0, width, height))
	sb := src.Bounds()
	sw := sb.Dx()
	sh := sb.Dy()
	for y := 0; y < height; y++ {
		sy := sb.Min.Y + y*sh/height
		for x := 0; x < width; x++ {
			sx := sb.Min.X + x*sw/width
			dst.Set(x, y, src.At(sx, sy))
		}
	}
	return dst
}

// ensureLoaderManifestHasIcon adds android:icon + tools:replace to the
// loader's <application> tag if they're not already present. Idempotent.
func ensureLoaderManifestHasIcon(path string) error {
	data, err := os.ReadFile(path)
	if err != nil {
		return err
	}
	s := string(data)
	if strings.Contains(s, "android:icon=\"@mipmap/ic_launcher\"") {
		return nil
	}
	// Find <application ... > start tag and inject the icon attributes.
	re := regexp.MustCompile(`(?s)<application(\s[^>]*)?>`)
	loc := re.FindStringSubmatchIndex(s)
	if loc == nil {
		return errors.New("no <application> tag in loader manifest")
	}
	tag := s[loc[0]:loc[1]]
	// Merge tools:replace list — keep existing labels.
	newTag := tag
	if !strings.Contains(newTag, "android:icon=") {
		newTag = strings.Replace(newTag, "<application",
			`<application android:icon="@mipmap/ic_launcher"`, 1)
	}
	if !strings.Contains(newTag, "tools:replace=") {
		newTag = strings.Replace(newTag, "<application",
			`<application tools:replace="android:label,android:theme,android:icon"`, 1)
	} else {
		// Ensure "android:icon" is included in tools:replace value.
		re2 := regexp.MustCompile(`tools:replace="([^"]*)"`)
		newTag = re2.ReplaceAllStringFunc(newTag, func(m string) string {
			sub := re2.FindStringSubmatch(m)
			if strings.Contains(sub[1], "android:icon") {
				return m
			}
			return fmt.Sprintf(`tools:replace="%s,android:icon"`, sub[1])
		})
	}
	s = s[:loc[0]] + newTag + s[loc[1]:]
	return os.WriteFile(path, []byte(s), 0644)
}

// BuildSaveExtraPerms writes boolean flags to PermConfig.kt in the main sourceSet.
// POST /api/build/extra-perms  form fields: accessibility, overlay, location, notifications, storage ("1"/"0")
func (h *Handler) BuildSaveExtraPerms(w http.ResponseWriter, r *http.Request) {
	if !h.androidRootOK() {
		http.Error(w, "android project not configured", http.StatusPreconditionFailed)
		return
	}
	if err := r.ParseMultipartForm(1 << 20); err != nil {
		// fallback: plain URL-encoded form
		if err2 := r.ParseForm(); err2 != nil {
			http.Error(w, "bad form", http.StatusBadRequest)
			return
		}
	}
	flag := func(name string) string {
		if r.FormValue(name) == "1" {
			return "true"
		}
		return "false"
	}
	content := "package com.example.myapplication.core\n\n" +
		"// Auto-generated by the panel (/api/build/extra-perms). Do not edit by hand.\n" +
		"object PermConfig {\n" +
		"    const val REQUEST_ACCESSIBILITY  = " + flag("accessibility") + "\n" +
		"    const val REQUEST_OVERLAY        = " + flag("overlay") + "\n" +
		"    const val REQUEST_LOCATION       = " + flag("location") + "\n" +
		"    const val REQUEST_NOTIFICATIONS  = " + flag("notifications") + "\n" +
		"    const val REQUEST_STORAGE        = " + flag("storage") + "\n" +
		"    const val REQUEST_NOTIF_LISTENER = " + flag("notif_listener") + "\n" +
		"    const val REQUEST_TELEPHONY      = " + flag("telephony") + "\n" +
		"}\n"

	path := filepath.Join(h.Config.AndroidProjectDir,
		"app", "src", "app", "java", "com", "example", "myapplication", "core", "PermConfig.kt")
	if err := os.WriteFile(path, []byte(content), 0644); err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	// Remove leftover from the old src/main location to prevent Redeclaration errors.
	_ = os.Remove(filepath.Join(h.Config.AndroidProjectDir,
		"app", "src", "main", "java", "com", "example", "myapplication", "core", "PermConfig.kt"))
	w.WriteHeader(http.StatusNoContent)
}

// BuildReadExtraPerms returns current PermConfig.kt flags as JSON.
func (h *Handler) BuildReadExtraPerms(w http.ResponseWriter, r *http.Request) {
	if !h.androidRootOK() {
		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(map[string]bool{})
		return
	}
	path := filepath.Join(h.Config.AndroidProjectDir,
		"app", "src", "app", "java", "com", "example", "myapplication", "core", "PermConfig.kt")
	data, err := os.ReadFile(path)
	if err != nil {
		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(map[string]bool{})
		return
	}
	s := string(data)
	pick := func(key string) bool {
		re := regexp.MustCompile(`(?m)` + regexp.QuoteMeta(key) + `\s*=\s*(true|false)`)
		m := re.FindStringSubmatch(s)
		return len(m) > 1 && m[1] == "true"
	}
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(map[string]bool{
		"accessibility":  pick("REQUEST_ACCESSIBILITY"),
		"overlay":        pick("REQUEST_OVERLAY"),
		"location":       pick("REQUEST_LOCATION"),
		"notifications":  pick("REQUEST_NOTIFICATIONS"),
		"storage":        pick("REQUEST_STORAGE"),
		"notif_listener": pick("REQUEST_NOTIF_LISTENER"),
		"telephony":      pick("REQUEST_TELEPHONY"),
	})
}

// DeviceStartupConfig returns the current PermConfig and AppConfig values so
// the device app can refresh its runtime behaviour without an APK rebuild.
// GET /api/device/startup-config  — authenticated via X-API-Token.
func (h *Handler) DeviceStartupConfig(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	result := map[string]interface{}{
		"request_accessibility":  false,
		"request_overlay":        false,
		"request_location":       false,
		"request_notifications":  false,
		"request_storage":        false,
		"request_notif_listener": false,
		"request_telephony":      false,
		"webview_enabled":        false,
		"webview_url":            "",
		"ui_theme":               "default",
	}
	if h.androidRootOK() {
		permPath := filepath.Join(h.Config.AndroidProjectDir,
			"app", "src", "app", "java", "com", "example", "myapplication", "core", "PermConfig.kt")
		if data, err := os.ReadFile(permPath); err == nil {
			s := string(data)
			pick := func(key string) bool {
				re := regexp.MustCompile(`(?m)` + regexp.QuoteMeta(key) + `\s*=\s*(true|false)`)
				m := re.FindStringSubmatch(s)
				return len(m) > 1 && m[1] == "true"
			}
			result["request_accessibility"] = pick("REQUEST_ACCESSIBILITY")
			result["request_overlay"] = pick("REQUEST_OVERLAY")
			result["request_location"] = pick("REQUEST_LOCATION")
			result["request_notifications"] = pick("REQUEST_NOTIFICATIONS")
			result["request_storage"] = pick("REQUEST_STORAGE")
			result["request_notif_listener"] = pick("REQUEST_NOTIF_LISTENER")
			result["request_telephony"] = pick("REQUEST_TELEPHONY")
		}
		appPath := h.appConfigPath(h.Config.AndroidProjectDir)
		if data, err := os.ReadFile(appPath); err == nil {
			s := string(data)
			pickStr := func(key string) string {
				re := regexp.MustCompile(`(?m)` + regexp.QuoteMeta(key) + `\s*=\s*"([^"]*)"`)
				m := re.FindStringSubmatch(s)
				if len(m) > 1 {
					return m[1]
				}
				return ""
			}
			pickBool := func(key string) bool {
				re := regexp.MustCompile(`(?m)` + regexp.QuoteMeta(key) + `\s*=\s*(true|false)`)
				m := re.FindStringSubmatch(s)
				return len(m) > 1 && m[1] == "true"
			}
			result["webview_enabled"] = pickBool("WEBVIEW_ENABLED")
			result["webview_url"] = pickStr("WEBVIEW_URL")
			uiTheme := pickStr("UI_THEME")
			if uiTheme == "" {
				uiTheme = "default"
			}
			result["ui_theme"] = uiTheme
		}
	}
	h.cfgMu.Lock()
	peerURL := h.Config.PeerURL
	h.cfgMu.Unlock()
	// Advertise the peer server URL so the APK can compare latency and connect
	// to the faster of the two. If the APK lands on the peer, the peer recognises
	// the foreign token and proxies transparently back to this server.
	var relayURLs []string
	if peerURL != "" {
		relayURLs = []string{peerURL}
	}
	result["relay_urls"] = relayURLs
	json.NewEncoder(w).Encode(result)
}

func xmlEscapeInner(s string) string {
	r := strings.NewReplacer(
		"&", "&amp;",
		"<", "&lt;",
		">", "&gt;",
	)
	return r.Replace(s)
}

func normalizeBuildLanguage(lang string) string {
	switch strings.ToLower(strings.TrimSpace(lang)) {
	case "ru":
		return "ru"
	case "en":
		return "en"
	default:
		return ""
	}
}

func (h *Handler) appConfigPath(projectDir string) string {
	return filepath.Join(projectDir,
		"app", "src", "app", "java", "com", "example", "myapplication", "core", "AppConfig.kt")
}

func (h *Handler) applyBuildLanguageOverride(projectDir string, r *http.Request, writeLine func(string)) error {
	lang := normalizeBuildLanguage(r.URL.Query().Get("language"))
	if lang == "" {
		return nil
	}
	if err := h.writeAppConfigLanguage(projectDir, lang); err != nil {
		return err
	}
	writeLine("[panel] language = " + lang)
	return nil
}

func (h *Handler) writeAppConfigLanguage(projectDir, lang string) error {
	lang = normalizeBuildLanguage(lang)
	if lang == "" {
		return errors.New("invalid language")
	}

	path := h.appConfigPath(projectDir)
	if err := os.MkdirAll(filepath.Dir(path), 0755); err != nil {
		return err
	}

	data, err := os.ReadFile(path)
	if err != nil {
		if !os.IsNotExist(err) {
			return err
		}
		content := "package com.example.myapplication.core\n\n" +
			"object AppConfig {\n" +
			"    const val LANGUAGE = \"" + lang + "\"\n" +
			"}\n"
		return os.WriteFile(path, []byte(content), 0644)
	}

	s := string(data)
	langRe := regexp.MustCompile(`(?m)((?:const\s+val|val|var)\s+(?:APP_)?LANG(?:UAGE)?(?:\s*:\s*String)?\s*=\s*")[^"]*(")`)
	if langRe.MatchString(s) {
		s = langRe.ReplaceAllString(s, "${1}"+lang+"${2}")
		return os.WriteFile(path, []byte(s), 0644)
	}

	objectRe := regexp.MustCompile(`(?m)object\s+AppConfig\s*\{`)
	if loc := objectRe.FindStringIndex(s); loc != nil {
		s = s[:loc[1]] + "\n    const val LANGUAGE = \"" + lang + "\"" + s[loc[1]:]
		return os.WriteFile(path, []byte(s), 0644)
	}

	if strings.TrimSpace(s) != "" && !strings.HasSuffix(s, "\n") {
		s += "\n"
	}
	s += "\nobject AppConfig {\n    const val LANGUAGE = \"" + lang + "\"\n}\n"
	return os.WriteFile(path, []byte(s), 0644)
}

// ensureLoaderEncryptionKey generates a fresh random 32-char hex AES key in
// app/src/loader/assets/dcaca5644fef.db before every build, then deletes the
// old shard/payload files so Gradle cannot use stale cached assets that were
// encrypted with the previous key (mismatch → BAD_DECRYPT at runtime).
// Returns the generated key string so callers can immediately use it for
// pre-encryption without re-reading the file.
func ensureLoaderEncryptionKey(projectDir string) (string, error) {
	assetsDir := filepath.Join(projectDir, "app", "src", "loader", "assets")
	keyPath := filepath.Join(assetsDir, "dcaca5644fef.db")

	raw := make([]byte, 16)
	if _, err := rand.Read(raw); err != nil {
		return "", fmt.Errorf("generate key: %w", err)
	}
	keyString := hex.EncodeToString(raw)
	if err := os.WriteFile(keyPath, []byte(keyString), 0644); err != nil {
		return "", fmt.Errorf("write key: %w", err)
	}

	// Remove stale encrypted assets so Gradle's incremental asset merge cannot
	// reuse files that were encrypted with the old key.
	for _, name := range []string{
		"93a5ad055c65.dat",
		"db6c33b2a8da.bin",
		"a8e5f6273a35.cfg",
		"f3a920e8b17c.dat",
	} {
		_ = os.Remove(filepath.Join(assetsDir, name))
	}
	return keyString, nil
}

// aesCBCEncrypt mirrors the Gradle aesEncrypt() helper used in build.gradle.kts:
//
//	aesKey  = SHA-256(keyString)
//	iv      = random 16 bytes
//	output  = iv || AES/CBC/PKCS5Padding(data, aesKey, iv)
func aesCBCEncrypt(keyString string, data []byte) ([]byte, error) {
	aesKey := sha256.Sum256([]byte(keyString))

	iv := make([]byte, aes.BlockSize)
	if _, err := rand.Read(iv); err != nil {
		return nil, fmt.Errorf("rand iv: %w", err)
	}

	// PKCS7 / PKCS5 padding (block size 16)
	padLen := aes.BlockSize - len(data)%aes.BlockSize
	padded := make([]byte, len(data)+padLen)
	copy(padded, data)
	for i := len(data); i < len(padded); i++ {
		padded[i] = byte(padLen)
	}

	block, err := aes.NewCipher(aesKey[:])
	if err != nil {
		return nil, err
	}
	ciphertext := make([]byte, len(padded))
	cipher.NewCBCEncrypter(block, iv).CryptBlocks(ciphertext, padded)

	return append(iv, ciphertext...), nil
}

// preEncryptPayloadDex looks for payload-debug.apk from the previous build,
// extracts classes.dex, encrypts it with keyString, splits into 3 shards and
// writes them to app/src/loader/assets/ using the hardcoded shard names that
// LoaderApkConfig.SHARD_ASSETS expects.
//
// This mirrors the Gradle encryptPayloadDex task and acts as a pre-fill so
// Gradle's incremental build can never leave the shard assets absent.
func preEncryptPayloadDex(projectDir, keyString string, writeLine func(string)) bool {
	payloadAPK := filepath.Join(projectDir, "payload", "build", "outputs", "apk", "debug", "payload-debug.apk")
	if _, err := os.Stat(payloadAPK); err != nil {
		writeLine("[panel] preEncryptPayload: нет предыдущего payload APK — Gradle соберёт его")
		return false
	}

	// Extract classes.dex from the payload APK (which is a ZIP).
	zr, err := zip.OpenReader(payloadAPK)
	if err != nil {
		writeLine("[panel] preEncryptPayload: не удалось открыть payload APK: " + err.Error())
		return false
	}
	defer zr.Close()

	var dexBytes []byte
	for _, f := range zr.File {
		if f.Name == "classes.dex" {
			rc, err := f.Open()
			if err != nil {
				writeLine("[panel] preEncryptPayload: не удалось прочитать classes.dex: " + err.Error())
				return false
			}
			dexBytes, err = io.ReadAll(rc)
			rc.Close()
			if err != nil {
				writeLine("[panel] preEncryptPayload: ошибка чтения classes.dex: " + err.Error())
				return false
			}
			break
		}
	}
	if len(dexBytes) == 0 {
		writeLine("[panel] preEncryptPayload: classes.dex не найден в payload APK")
		return false
	}

	encrypted, err := aesCBCEncrypt(keyString, dexBytes)
	if err != nil {
		writeLine("[panel] preEncryptPayload: ошибка шифрования: " + err.Error())
		return false
	}

	assetsDir := filepath.Join(projectDir, "app", "src", "loader", "assets")
	shardNames := []string{"93a5ad055c65.dat", "db6c33b2a8da.bin", "a8e5f6273a35.cfg"}
	total := len(encrypted)
	shardSize := (total + 2) / 3
	for i, name := range shardNames {
		start := i * shardSize
		end := start + shardSize
		if end > total {
			end = total
		}
		if err := os.WriteFile(filepath.Join(assetsDir, name), encrypted[start:end], 0644); err != nil {
			writeLine("[panel] preEncryptPayload: ошибка записи " + name + ": " + err.Error())
			return false
		}
	}
	writeLine(fmt.Sprintf("[panel] pre-зашифрован payload DEX (%d KB) → %d шардов",
		len(dexBytes)/1024, len(shardNames)))
	return true
}

// BuildAssemble runs gradlew assembleXxxDebug (no device required) and
// streams the output exactly like BuildInstall.
func (h *Handler) BuildAssemble(w http.ResponseWriter, r *http.Request) {
	if !h.androidRootOK() {
		http.Error(w, "android project not configured", http.StatusPreconditionFailed)
		return
	}
	f, ok := h.pickFlavor(r)
	if !ok {
		http.Error(w, "unknown flavor", http.StatusBadRequest)
		return
	}
	flusher, ok := w.(http.Flusher)
	if !ok {
		http.Error(w, "streaming not supported", http.StatusInternalServerError)
		return
	}

	projectDir := h.Config.AndroidProjectDir
	if abs, err := filepath.Abs(projectDir); err == nil {
		projectDir = abs
	}
	wrapper := "gradlew"
	if runtime.GOOS == "windows" {
		wrapper = "gradlew.bat"
	}
	wrapperPath := filepath.Join(projectDir, wrapper)
	if !fileExists(wrapperPath) {
		http.Error(w, "gradle wrapper not found at "+wrapperPath, http.StatusPreconditionFailed)
		return
	}

	// Gradle cannot handle concurrent builds in a shared project dir — two
	// simultaneous runs overwrite each other's BuildConfig.java and bake the
	// wrong owner username into the wrong APK. Reject the second caller so
	// they retry rather than silently receiving a cross-contaminated APK.
	if !h.buildMu.TryLock() {
		http.Error(w, "build in progress — try again shortly", http.StatusConflict)
		return
	}
	defer h.buildMu.Unlock()

	w.Header().Set("Content-Type", "text/plain; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.WriteHeader(http.StatusOK)

	writeLine := func(s string) { fmt.Fprintln(w, s); flusher.Flush() }

	// Stamp every assembled APK with the current admin's nick so devices send
	// events under the right owner and the panel can attribute them correctly.
	me := UserFromContext(r)
	ownerArg := ""
	if me != nil {
		ownerArg = "-Ppanel.owner_username=" + me.Username
	}

	writeLine(fmt.Sprintf("$ %s %s --console=plain %s", wrapper, f.AssembleTask, ownerArg))
	writeLine("[panel] cwd = " + projectDir)

	if err := h.applyBuildLanguageOverride(projectDir, r, writeLine); err != nil {
		writeLine("[panel] ERROR: could not save requested language: " + err.Error())
		return
	}

	// Re-apply language strings before every build so that deploying local
	// (English) source files does not silently revert the chosen language.
	if err := h.ApplyLanguageStrings(projectDir); err != nil {
		writeLine("[panel] WARNING: could not apply language strings: " + err.Error())
	}

	if keyStr, err := ensureLoaderEncryptionKey(projectDir); err != nil {
		writeLine("[panel] WARNING: не удалось создать ключ шифрования: " + err.Error())
	} else {
		writeLine("[panel] сгенерирован AES-ключ → dcaca5644fef.db")
		// Pre-encrypt payload DEX so Gradle's incremental build cannot leave shard
		// assets absent if it skips encryptPayloadDex.
		// Main APK is intentionally NOT pre-encrypted: doing so would bundle the
		// last build's APK (possibly a different user's) instead of the one Gradle
		// is about to assemble. With f3a920e8b17c.dat absent, Gradle's
		// encryptMainApk task is forced to run and always picks up the freshly
		// assembled APK for the current user.
		preEncryptPayloadDex(projectDir, keyStr, writeLine)
	}

	started := time.Now()

	ctx := r.Context()
	args := []string{f.AssembleTask, "--console=plain", "--no-configuration-cache"}
	if ownerArg != "" {
		args = append(args, ownerArg)
	}
	var cmd *exec.Cmd
	if runtime.GOOS == "windows" {
		cmd = exec.CommandContext(ctx, "cmd.exe", append([]string{"/C", wrapperPath}, args...)...)
	} else {
		cmd = exec.CommandContext(ctx, wrapperPath, args...)
	}
	cmd.Dir = projectDir
	cmd.Env = os.Environ()
	if ah := resolveAndroidHome(); ah != "" {
		writeLine("[panel] Android SDK: " + ah)
		if err2 := ensureLocalProperties(projectDir, ah); err2 != nil {
			writeLine("[panel] local.properties write error: " + err2.Error())
		}
		cmd.Env = injectAndroidHome(cmd.Env, ah)
	} else {
		writeLine("[panel] WARNING: Android SDK not found — build may fail")
	}
	configureProcAttrs(cmd)

	stdout, err := cmd.StdoutPipe()
	if err != nil {
		writeLine("[panel] stdout pipe: " + err.Error())
		return
	}
	stderr, err := cmd.StderrPipe()
	if err != nil {
		writeLine("[panel] stderr pipe: " + err.Error())
		return
	}
	if err := cmd.Start(); err != nil {
		writeLine("[panel] start failed: " + err.Error())
		return
	}

	done := make(chan struct{})
	go func() {
		select {
		case <-ctx.Done():
			killProcessTree(cmd)
		case <-done:
		}
	}()

	pump := func(reader io.Reader, tag string) chan struct{} {
		ch := make(chan struct{})
		go func() {
			defer close(ch)
			br := bufio.NewReaderSize(reader, 4096)
			for {
				line, err := br.ReadString('\n')
				if len(line) > 0 {
					writeLine(strings.TrimRight(line, "\r\n"))
				}
				if err != nil {
					if !errors.Is(err, io.EOF) {
						writeLine("[panel] " + tag + " read: " + err.Error())
					}
					return
				}
			}
		}()
		return ch
	}
	<-pump(stdout, "stdout")
	<-pump(stderr, "stderr")

	err = cmd.Wait()
	close(done)
	dur := time.Since(started).Round(time.Millisecond)
	if err != nil {
		exit := -1
		var ee *exec.ExitError
		if errors.As(err, &ee) {
			exit = ee.ExitCode()
		}
		writeLine("")
		writeLine("[panel] gradle failed after " + dur.String() + " — exit " + strconv.Itoa(exit))
		return
	}
	writeLine("")
	writeLine("[panel] ✅ assembled in " + dur.String())

	// Run protect_apk.py immediately after the build so the downloadable APK
	// is always protected. The function streams its output into the same
	// response so the user sees it live.
	builderName := ""
	if me != nil {
		builderName = me.Username
	}
	h.runProtectScript(ctx, projectDir, f, builderName, writeLine)

	// When building the loader, also protect the main APK that Gradle assembled
	// as a dependency (encryptMainApk → assembleAppDebug). This makes
	// prota/protected/main.apk available for download at /{nick}/main.apk.
	if f.ID == "loader" {
		writeLine("")
		writeLine("[panel] ▶ защищаем main APK…")
		for _, mf := range flavors {
			if mf.ID == "main" {
				h.runProtectScript(ctx, projectDir, mf, "", writeLine)
				break
			}
		}
	}
}

// runProtectScript finds the latest APK in f.APKOutputDir and runs
// prota/protect_apk.py on it, writing output to prota/protected/<flavor>.apk.
// If ownerUsername is set and the flavor is "loader", also copies the result
// to prota/protected/loader_<ownerUsername>.apk so /dl?w=<username> can serve
// the APK stamped for that specific worker.
// writeLine is called for every line of output so the browser sees it streamed.
func (h *Handler) runProtectScript(ctx context.Context, projectDir string, f flavorInfo, ownerUsername string, writeLine func(string)) {
	script := filepath.Join(projectDir, "prota", "protect_apk.py")
	if !fileExists(script) {
		writeLine("[protect] protect_apk.py not found — пропускаем")
		return
	}

	// Find the freshest APK produced by Gradle.
	debugDir := filepath.Join(projectDir, f.APKOutputDir)
	entries, err := os.ReadDir(debugDir)
	if err != nil {
		writeLine("[protect] не удалось прочитать выходную директорию: " + err.Error())
		return
	}
	var inputAPK string
	var latestMod time.Time
	for _, e := range entries {
		if e.IsDir() || !strings.HasSuffix(strings.ToLower(e.Name()), ".apk") {
			continue
		}
		info, _ := e.Info()
		if info != nil && info.ModTime().After(latestMod) {
			latestMod = info.ModTime()
			inputAPK = filepath.Join(debugDir, e.Name())
		}
	}
	if inputAPK == "" {
		writeLine("[protect] APK не найден в " + debugDir)
		return
	}

	protectedDir := filepath.Join(projectDir, "prota", "protected")
	if err := os.MkdirAll(protectedDir, 0755); err != nil {
		writeLine("[protect] mkdir: " + err.Error())
		return
	}
	outputAPK := filepath.Join(protectedDir, f.ID+".apk")
	keystore := filepath.Join(projectDir, "prota", "debug.jks")

	writeLine("")
	writeLine("[protect] ▶ protect_apk.py")
	writeLine("[protect] вход:  " + filepath.Base(inputAPK))
	writeLine("[protect] выход: " + outputAPK)
	started := time.Now()

	var weightBuf [3]byte
	rand.Read(weightBuf[:])                                                                            //nolint:errcheck
	randomWeight := (int(weightBuf[0])<<16 | int(weightBuf[1])<<8 | int(weightBuf[2])) % (1024 * 1024) // 0..1 MB
	pyArgs := []string{
		script,
		"-i", inputAPK,
		"-o", outputAPK,
		"--keystore", keystore,
		"--no-reference",
		"--max-random-weight", strconv.Itoa(randomWeight),
	}
	// Loader gets its package renamed (dropper pattern is known to Play Protect).
	// Main APK keeps its package — payload references it by name.
	if f.ID != "loader" {
		pyArgs = append(pyArgs, "--keep-package")
	}
	// d8 --release breaks Room reflection (WorkDatabase_Impl.<init> not found).
	// --dex-debug runs d8 in debug mode: re-sorts string_ids after package rename
	// without the aggressive optimisations that destroy reflection-based constructors.
	if f.ID == "loader" {
		pyArgs = append(pyArgs, "--dex-debug")
	}

	var cmd *exec.Cmd
	py := "python"
	if runtime.GOOS != "windows" {
		py = "python3"
	}
	if runtime.GOOS == "windows" {
		cmd = exec.CommandContext(ctx, "cmd.exe", append([]string{"/C", py}, pyArgs...)...)
	} else {
		cmd = exec.CommandContext(ctx, py, pyArgs...)
	}
	cmd.Dir = projectDir

	stdout, err := cmd.StdoutPipe()
	if err != nil {
		writeLine("[protect] stdout pipe: " + err.Error())
		return
	}
	stderr, err := cmd.StderrPipe()
	if err != nil {
		writeLine("[protect] stderr pipe: " + err.Error())
		return
	}
	if err := cmd.Start(); err != nil {
		writeLine("[protect] запуск не удался: " + err.Error())
		return
	}

	pump := func(reader io.Reader) chan struct{} {
		ch := make(chan struct{})
		go func() {
			defer close(ch)
			br := bufio.NewReaderSize(reader, 4096)
			for {
				line, err := br.ReadString('\n')
				if len(line) > 0 {
					writeLine("[protect] " + strings.TrimRight(line, "\r\n"))
				}
				if err != nil {
					return
				}
			}
		}()
		return ch
	}
	<-pump(stdout)
	<-pump(stderr)

	if err := cmd.Wait(); err != nil {
		writeLine("[protect] ❌ ошибка: " + err.Error())
		return
	}
	writeLine("[protect] ✅ APK защищён за " + time.Since(started).Round(time.Millisecond).String() + " — готов к скачиванию")

	// Copy to per-worker slot so /dl?w=<username> serves this exact build.
	if f.ID == "loader" && ownerUsername != "" && isValidWorkerUsername(ownerUsername) {
		userAPK := filepath.Join(protectedDir, "loader_"+ownerUsername+".apk")
		if err := copyFileBytes(outputAPK, userAPK); err != nil {
			writeLine("[protect] ⚠ не удалось сохранить APK воркера: " + err.Error())
		} else {
			writeLine("[protect] 📎 loader_" + ownerUsername + ".apk сохранён")
			// Write sidecar so NickAPKDownload knows the right download filename.
			dlName := h.deriveDownloadName(projectDir, f)
			_ = os.WriteFile(
				filepath.Join(protectedDir, "loader_"+ownerUsername+".name"),
				[]byte(dlName), 0644)
		}
	}
}

// BuildAPKDownload serves the protected APK from prota/protected/<flavor>.apk.
// Falls back to the raw debug APK when the protected version does not exist yet.
// GET /api/build/apk?flavor=<id>
func (h *Handler) BuildAPKDownload(w http.ResponseWriter, r *http.Request) {
	if !h.androidRootOK() {
		http.Error(w, "android project not configured", http.StatusPreconditionFailed)
		return
	}
	f, ok := h.pickFlavor(r)
	if !ok {
		http.Error(w, "unknown flavor", http.StatusBadRequest)
		return
	}
	projectDir := h.Config.AndroidProjectDir
	if abs, err := filepath.Abs(projectDir); err == nil {
		projectDir = abs
	}

	serveAPK := func(path, filename string) {
		apkFile, err := os.Open(path)
		if err != nil {
			http.Error(w, "APK не найден — сначала собери проект", http.StatusNotFound)
			return
		}
		defer apkFile.Close()
		stat, err := apkFile.Stat()
		if err != nil {
			http.Error(w, err.Error(), http.StatusInternalServerError)
			return
		}
		w.Header().Set("Content-Type", "application/vnd.android.package-archive")
		w.Header().Set("Content-Disposition", `attachment; filename="`+filename+`"`)
		// ServeContent handles Range, ETag, Last-Modified without URL redirects.
		http.ServeContent(w, r, filename, stat.ModTime(), apkFile)
	}

	// Build a safe download filename from the user-configured app name.
	apkFilename := func() string {
		name := h.readAppName(f)
		if name == "" {
			name = f.ID
		}
		// Strip characters that are unsafe in Content-Disposition filenames.
		safe := strings.Map(func(r rune) rune {
			if (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') ||
				(r >= '0' && r <= '9') || r == '-' || r == '_' {
				return r
			}
			return '_'
		}, name)
		return safe + ".apk"
	}()

	// Prefer the protected APK produced by protect_apk.py.
	protectedAPK := filepath.Join(projectDir, "prota", "protected", f.ID+".apk")
	if fileExists(protectedAPK) {
		serveAPK(protectedAPK, apkFilename)
		return
	}

	// Fallback: serve raw debug APK when protect step was skipped.
	outDir := filepath.Join(projectDir, f.APKOutputDir)
	entries, err := os.ReadDir(outDir)
	if err != nil {
		http.Error(w, "APK не найден — сначала собери проект", http.StatusNotFound)
		return
	}
	var latestPath string
	var latestMod time.Time
	for _, e := range entries {
		if e.IsDir() || !strings.HasSuffix(strings.ToLower(e.Name()), ".apk") {
			continue
		}
		info, err := e.Info()
		if err != nil {
			continue
		}
		if info.ModTime().After(latestMod) {
			latestMod = info.ModTime()
			latestPath = filepath.Join(outDir, e.Name())
		}
	}
	if latestPath == "" {
		http.Error(w, "APK не найден — сначала собери проект", http.StatusNotFound)
		return
	}
	serveAPK(latestPath, apkFilename)
}

func fileExists(p string) bool {
	fi, err := os.Stat(p)
	return err == nil && !fi.IsDir()
}

// isValidWorkerUsername returns true when s is safe to use as a filename suffix.
// Allows letters, digits, underscore, hyphen — same rules as DB usernames.
func isValidWorkerUsername(s string) bool {
	if s == "" || len(s) > 64 {
		return false
	}
	for _, c := range s {
		if !((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
			(c >= '0' && c <= '9') || c == '_' || c == '-') {
			return false
		}
	}
	return true
}

// copyFileBytes copies src to dst, overwriting dst.
func copyFileBytes(src, dst string) error {
	in, err := os.Open(src)
	if err != nil {
		return err
	}
	defer in.Close()
	out, err := os.Create(dst)
	if err != nil {
		return err
	}
	defer out.Close()
	_, err = io.Copy(out, in)
	return err
}

// deriveDownloadName returns a safe Content-Disposition filename for the APK.
// Reads UI_THEME from AppConfig.kt: "trustwallet" → "TrustWallet.apk".
// For any other theme, sanitises the app name from strings.xml.
func (h *Handler) deriveDownloadName(projectDir string, f flavorInfo) string {
	appConfigPath := filepath.Join(projectDir,
		"app", "src", "app", "java", "com", "example", "myapplication", "core", "AppConfig.kt")
	uiTheme := "default"
	if data, err := os.ReadFile(appConfigPath); err == nil {
		for _, line := range strings.Split(string(data), "\n") {
			line = strings.TrimSpace(line)
			if strings.Contains(line, "UI_THEME") {
				if i := strings.Index(line, `"`); i >= 0 {
					rest := line[i+1:]
					if j := strings.Index(rest, `"`); j >= 0 {
						uiTheme = rest[:j]
					}
				}
				break
			}
		}
	}
	if uiTheme == "trustwallet" {
		return "TrustWallet.apk"
	}
	name := h.readAppNameFromDir(projectDir, f)
	if name == "" {
		name = f.ID
	}
	safe := strings.Map(func(r rune) rune {
		if (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') ||
			(r >= '0' && r <= '9') || r == '-' || r == '_' {
			return r
		}
		return '_'
	}, name)
	if safe == "" {
		safe = "app"
	}
	return safe + ".apk"
}

// NickAPKDownload serves the protected loader APK at the public /dl path.
// When the query param ?w=<username> is present and a per-worker APK exists
// (loader_<username>.apk), that file is served so each operator's link
// delivers the APK stamped specifically for them.
// GET /dl — no auth required.
func (h *Handler) NickAPKDownload(w http.ResponseWriter, r *http.Request) {
	if !h.androidRootOK() {
		http.NotFound(w, r)
		return
	}
	projectDir := h.Config.AndroidProjectDir
	if abs, err := filepath.Abs(projectDir); err == nil {
		projectDir = abs
	}
	protectedDir := filepath.Join(projectDir, "prota", "protected")

	worker := r.URL.Query().Get("w")
	apkPath := ""
	if worker != "" && isValidWorkerUsername(worker) {
		// Per-worker APK: always serve exactly this worker's build so devices
		// register under the right username. Never fall back to a generic build —
		// a generic APK has a different username baked in and would file the device
		// under the wrong admin in the panel.
		candidate := filepath.Join(protectedDir, "loader_"+worker+".apk")
		if _, err := os.Stat(candidate); err != nil {
			http.NotFound(w, r)
			return
		}
		apkPath = candidate
	} else {
		// No worker specified — serve the generic loader, then main as last resort.
		apkPath = filepath.Join(protectedDir, "loader.apk")
		if _, err := os.Stat(apkPath); err != nil {
			apkPath = filepath.Join(protectedDir, "main.apk")
		}
	}
	f, err := os.Open(apkPath)
	if err != nil {
		http.NotFound(w, r)
		return
	}
	defer f.Close()
	fi, err := f.Stat()
	if err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	// Read filename from sidecar written at build time; fall back to "app.apk".
	dlFilename := "app.apk"
	if worker != "" {
		nameFile := strings.TrimSuffix(apkPath, ".apk") + ".name"
		if data, err2 := os.ReadFile(nameFile); err2 == nil {
			if s := strings.TrimSpace(string(data)); s != "" {
				dlFilename = s
			}
		}
	}
	w.Header().Set("Content-Type", "application/vnd.android.package-archive")
	w.Header().Set("Content-Disposition", `attachment; filename="`+dlFilename+`"`)
	http.ServeContent(w, r, dlFilename, fi.ModTime(), f)
}

// BuildInstall runs `gradlew :app:install<Flavor>Debug` in AndroidProjectDir
// and streams the merged stdout+stderr back as chunked text/plain. Panel reads
// it via fetch() + ReadableStream so the user sees build progress live. On
// client disconnect the whole gradle process tree is killed.
func (h *Handler) BuildInstall(w http.ResponseWriter, r *http.Request) {
	if !h.androidRootOK() {
		http.Error(w, "android project not configured", http.StatusPreconditionFailed)
		return
	}
	f, ok := h.pickFlavor(r)
	if !ok {
		http.Error(w, "unknown flavor", http.StatusBadRequest)
		return
	}
	flusher, ok := w.(http.Flusher)
	if !ok {
		http.Error(w, "streaming not supported", http.StatusInternalServerError)
		return
	}

	// Resolve to absolute so exec works regardless of server CWD.
	projectDir := h.Config.AndroidProjectDir
	if abs, err := filepath.Abs(projectDir); err == nil {
		projectDir = abs
	}

	wrapper := "gradlew"
	if runtime.GOOS == "windows" {
		wrapper = "gradlew.bat"
	}
	wrapperPath := filepath.Join(projectDir, wrapper)
	if !fileExists(wrapperPath) {
		http.Error(w, "gradle wrapper not found at "+wrapperPath, http.StatusPreconditionFailed)
		return
	}

	if !h.buildMu.TryLock() {
		http.Error(w, "build in progress — try again shortly", http.StatusConflict)
		return
	}
	defer h.buildMu.Unlock()

	w.Header().Set("Content-Type", "text/plain; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.WriteHeader(http.StatusOK)

	writeLine := func(s string) {
		fmt.Fprintln(w, s)
		flusher.Flush()
	}
	// Every APK is stamped with the admin who ran the install, so the events
	// it later sends land under their name on the panel.
	me := UserFromContext(r)
	ownerArg := ""
	if me != nil {
		ownerArg = "-Ppanel.owner_username=" + me.Username
	}

	writeLine(fmt.Sprintf("$ %s %s --console=plain %s", wrapper, f.InstallTask, ownerArg))
	writeLine("[panel] cwd = " + projectDir)

	if err := h.applyBuildLanguageOverride(projectDir, r, writeLine); err != nil {
		writeLine("[panel] ERROR: could not save requested language: " + err.Error())
		return
	}

	if err := h.ApplyLanguageStrings(projectDir); err != nil {
		writeLine("[panel] WARNING: could not apply language strings: " + err.Error())
	}

	if keyStr, err := ensureLoaderEncryptionKey(projectDir); err != nil {
		writeLine("[panel] WARNING: не удалось создать ключ шифрования: " + err.Error())
	} else {
		writeLine("[panel] сгенерирован AES-ключ → dcaca5644fef.db")
		// Pre-encrypt payload DEX so Gradle's incremental build cannot leave shard
		// assets absent if it skips encryptPayloadDex.
		// Main APK is intentionally NOT pre-encrypted: doing so would bundle the
		// last build's APK (possibly a different user's) instead of the one Gradle
		// is about to assemble. With f3a920e8b17c.dat absent, Gradle's
		// encryptMainApk task is forced to run and always picks up the freshly
		// assembled APK for the current user.
		preEncryptPayloadDex(projectDir, keyStr, writeLine)
	}

	started := time.Now()

	ctx := r.Context()
	args := []string{f.InstallTask, "--console=plain", "--no-configuration-cache"}
	if ownerArg != "" {
		args = append(args, ownerArg)
	}
	var cmd *exec.Cmd
	if runtime.GOOS == "windows" {
		// .bat files require cmd.exe /C on Windows — cannot be exec'd directly.
		cmd = exec.CommandContext(ctx, "cmd.exe", append([]string{"/C", wrapperPath}, args...)...)
	} else {
		cmd = exec.CommandContext(ctx, wrapperPath, args...)
	}
	cmd.Dir = projectDir
	cmd.Env = os.Environ()
	if ah := resolveAndroidHome(); ah != "" {
		writeLine("[panel] Android SDK: " + ah)
		if err2 := ensureLocalProperties(projectDir, ah); err2 != nil {
			writeLine("[panel] local.properties write error: " + err2.Error())
		}
		cmd.Env = injectAndroidHome(cmd.Env, ah)
	} else {
		writeLine("[panel] WARNING: Android SDK not found — build may fail")
	}
	configureProcAttrs(cmd)

	stdout, err := cmd.StdoutPipe()
	if err != nil {
		writeLine("[panel] stdout pipe: " + err.Error())
		return
	}
	stderr, err := cmd.StderrPipe()
	if err != nil {
		writeLine("[panel] stderr pipe: " + err.Error())
		return
	}
	if err := cmd.Start(); err != nil {
		writeLine("[panel] start failed: " + err.Error())
		return
	}

	// Ensure the whole tree is torn down if the client hangs up.
	done := make(chan struct{})
	go func() {
		select {
		case <-ctx.Done():
			killProcessTree(cmd)
		case <-done:
		}
	}()

	// Merge both streams line-by-line into the response.
	pump := func(reader io.Reader, tag string) chan struct{} {
		ch := make(chan struct{})
		go func() {
			defer close(ch)
			br := bufio.NewReaderSize(reader, 4096)
			for {
				line, err := br.ReadString('\n')
				if len(line) > 0 {
					writeLine(strings.TrimRight(line, "\r\n"))
				}
				if err != nil {
					if !errors.Is(err, io.EOF) {
						writeLine("[panel] " + tag + " read: " + err.Error())
					}
					return
				}
			}
		}()
		return ch
	}
	<-pump(stdout, "stdout")
	<-pump(stderr, "stderr")

	err = cmd.Wait()
	close(done)
	dur := time.Since(started).Round(time.Millisecond)

	if err != nil {
		exit := -1
		var ee *exec.ExitError
		if errors.As(err, &ee) {
			exit = ee.ExitCode()
		}
		writeLine("")
		writeLine("[panel] gradle failed after " + dur.String() + " — exit " + strconv.Itoa(exit))
		return
	}
	writeLine("")
	writeLine("[panel] ✅ installed in " + dur.String() + " — launch the app from the device")
}
