package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"

	"golang.org/x/oauth2/google"
)

// ErrFcmUnregistered возвращается из SendWake когда FCM вернул 404 —
// токен устройства протух (переустановка приложения, обновление Play Services).
// Вызывающий код должен удалить этот токен из хранилища.
var ErrFcmUnregistered = errors.New("fcm: token unregistered")

// FcmSender шлёт data-only high-priority FCM через HTTP v1 API.
// Выключается молча, если ключ сервис-аккаунта не найден.
type FcmSender struct {
	projectID string
	tokenSrc  func() (string, error)
	client    *http.Client
}

// findCredentials ищет ключ сервис-аккаунта: сначала service_account.json
// рядом с сервером, затем любой *-firebase-adminsdk-*.json (server/ или app/).
func findCredentials(credPath string) []byte {
	candidates := []string{credPath}
	for _, dir := range []string{".", "../app", ".."} {
		if matches, err := filepath.Glob(filepath.Join(dir, "*-firebase-adminsdk-*.json")); err == nil {
			candidates = append(candidates, matches...)
		}
	}
	for _, path := range candidates {
		if data, err := os.ReadFile(path); err == nil {
			log.Printf("fcm: ключ сервис-аккаунта: %s", path)
			return data
		}
	}
	return nil
}

func NewFcmSender(credPath string) *FcmSender {
	data := findCredentials(credPath)
	if data == nil {
		log.Printf("fcm: ключ не найден (%s или *-firebase-adminsdk-*.json) — FCM выключен", credPath)
		return nil
	}
	cfg, err := google.JWTConfigFromJSON(data, "https://www.googleapis.com/auth/firebase.messaging")
	if err != nil {
		log.Printf("fcm: битый ключ сервис-аккаунта: %v — FCM выключен", err)
		return nil
	}
	var meta struct {
		ProjectID string `json:"project_id"`
	}
	if err := json.Unmarshal(data, &meta); err != nil || meta.ProjectID == "" {
		log.Printf("fcm: нет project_id в ключе — FCM выключен")
		return nil
	}
	ts := cfg.TokenSource(context.Background())
	log.Printf("fcm: включён, проект %s", meta.ProjectID)
	return &FcmSender{
		projectID: meta.ProjectID,
		tokenSrc: func() (string, error) {
			t, err := ts.Token()
			if err != nil {
				return "", err
			}
			return t.AccessToken, nil
		},
		client: &http.Client{Timeout: 15 * time.Second},
	}
}

// SendWake будит устройство data-only high-priority сообщением.
func (f *FcmSender) SendWake(token string) error {
	if f == nil || token == "" {
		return nil
	}
	accessToken, err := f.tokenSrc()
	if err != nil {
		return fmt.Errorf("oauth token: %w", err)
	}
	body, _ := json.Marshal(map[string]any{
		"message": map[string]any{
			"token": token,
			"data":  map[string]string{"reason": "wake"},
			"android": map[string]any{
				"priority": "HIGH",
			},
		},
	})
	url := fmt.Sprintf("https://fcm.googleapis.com/v1/projects/%s/messages:send", f.projectID)
	req, err := http.NewRequest(http.MethodPost, url, bytes.NewReader(body))
	if err != nil {
		return err
	}
	req.Header.Set("Authorization", "Bearer "+accessToken)
	req.Header.Set("Content-Type", "application/json")
	resp, err := f.client.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode == http.StatusOK {
		return nil
	}
	// Читаем тело для диагностики (ограничиваем 1 КБ).
	bodyBytes, _ := io.ReadAll(io.LimitReader(resp.Body, 1024))
	if resp.StatusCode == http.StatusNotFound {
		// FCM UNREGISTERED — токен больше не существует.
		return ErrFcmUnregistered
	}
	return fmt.Errorf("fcm status %d: %s", resp.StatusCode, strings.TrimSpace(string(bodyBytes)))
}
