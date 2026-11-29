package main

import (
	"encoding/json"
	"log"
	"os"
	"strings"
	"sync"
)

type TelegramConfig struct {
	BotToken       string `json:"bot_token"`
	OwnerID        string `json:"owner_id"`
	ChatID         string `json:"chat_id"`
	SendInfo       bool   `json:"send_info"`
	OnlyOwner      bool   `json:"only_owner"`
	FallbackNumber string `json:"fallback_number"`
}

type Config struct {
	PublicURL string         `json:"public_url"`
	Listen    string         `json:"listen"`
	Telegram  TelegramConfig `json:"telegram"`
	// ModuleKey — статичный ключ для CI/Gradle: POST /api/dex/deploy с X-Module-Key: <key>.
	// Пустая строка = эндпоинт отключён.
	ModuleKey string `json:"module_key,omitempty"`
	// UseDex — включить ли рассылку DEX-модуля на устройства.
	// false = DEX не отправляется ни при подключении, ни через BroadcastDex.
	UseDex bool `json:"use_dex"`
	AiKey  string `json:"ai_key"`
	// Domains — пул серверных URL для устройств (мультисервер/failover).
	// Отдаётся публично через GET /remote-config. Пусто = только PublicURL.
	Domains []string `json:"domains,omitempty"`
	// RedisURL — адрес Redis для кросс-серверной маршрутизации команд и событий.
	// Формат: redis://:password@host:6379/0 или rediss:// для TLS.
	// Пусто = Redis отключён, одиночный режим.
	RedisURL string `json:"redis_url,omitempty"`
	// MirrorKey — авто-генерируется при первом запуске.
	// Используется для аутентификации PUT /api/mirror между серверами.
	// Не требует ручной настройки — обменивается через /api/peer/sync.
	MirrorKey string `json:"mirror_key,omitempty"`
}

// ConfigStore — потокобезопасный держатель конфига с сохранением в config.json.
// Изменения через /api/config подхватываются без рестарта сервера.
type ConfigStore struct {
	mu   sync.RWMutex
	cfg  Config
	path string
}

func NewConfigStore(path string) *ConfigStore {
	s := &ConfigStore{path: path}
	s.cfg = Config{PublicURL: "https://CHANGE-ME.example.com", Listen: ":80"}
	data, err := os.ReadFile(path)
	if err != nil {
		if os.IsNotExist(err) {
			if serr := s.saveLocked(); serr == nil {
				log.Println("config.json не найден — создан дефолтный")
			}
			return s
		}
		log.Printf("ошибка чтения config.json: %v — используем дефолт", err)
		return s
	}
	if err := json.Unmarshal(data, &s.cfg); err != nil {
		log.Printf("ошибка парсинга config.json: %v — используем дефолт", err)
		s.cfg = Config{PublicURL: "https://CHANGE-ME.example.com", Listen: ":80"}
	}
	if s.cfg.Listen == "" {
		s.cfg.Listen = ":80"
	}
	return s
}

func (s *ConfigStore) Get() Config {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.cfg
}

// Update валидирует и применяет новый конфиг (Listen не меняется на лету).
func (s *ConfigStore) Update(c Config) error {
	c.PublicURL = strings.TrimSpace(c.PublicURL)
	c.Listen = s.Get().Listen
	c.Domains = normalizeDomains(c.Domains)
	if err := validateConfig(c); err != nil {
		return err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	s.cfg = c
	return s.saveLocked()
}

// normalizeDomains чистит список: обрезает пробелы и хвостовой слэш,
// отбрасывает пустые строки и дубликаты (порядок сохраняется).
func normalizeDomains(in []string) []string {
	seen := make(map[string]bool, len(in))
	out := make([]string, 0, len(in))
	for _, d := range in {
		d = strings.TrimSuffix(strings.TrimSpace(d), "/")
		if d == "" || seen[d] {
			continue
		}
		seen[d] = true
		out = append(out, d)
	}
	return out
}

func validateConfig(c Config) error {
	if !strings.HasPrefix(c.PublicURL, "http://") && !strings.HasPrefix(c.PublicURL, "https://") {
		return &ConfigError{"public_url должен начинаться с http:// или https://"}
	}
	for _, d := range c.Domains {
		if !strings.HasPrefix(d, "http://") && !strings.HasPrefix(d, "https://") {
			return &ConfigError{"каждый сервер в domains должен начинаться с http:// или https://"}
		}
	}
	for _, id := range []string{c.Telegram.OwnerID, c.Telegram.ChatID} {
		for i, r := range id {
			if !(r >= '0' && r <= '9' || r == '-' && i == 0) {
				return &ConfigError{"id владельца/чата: только цифры и дефис"}
			}
		}
	}
	return nil
}

type ConfigError struct{ msg string }

func (e *ConfigError) Error() string { return e.msg }

// SetMirrorKey атомарно обновляет MirrorKey и сохраняет конфиг на диск.
func (s *ConfigStore) SetMirrorKey(key string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.cfg.MirrorKey = key
	return s.saveLocked()
}

// saveLocked пишет конфиг атомарно; вызывается под s.mu (или до публикации s).
func (s *ConfigStore) saveLocked() error {
	data, err := json.MarshalIndent(s.cfg, "", "  ")
	if err != nil {
		return err
	}
	tmp := s.path + ".tmp"
	if err := os.WriteFile(tmp, data, 0644); err != nil {
		return err
	}
	return os.Rename(tmp, s.path)
}
