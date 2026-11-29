package main

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"sort"
	"strings"
	"sync"
	"time"
)

// Invite — запись приглашения в 159 TEAM.
type Invite struct {
	Code      string `json:"code"`
	Role      string `json:"role"`
	Theme     string `json:"theme,omitempty"` // "default", "skeet", "cyber", "terminal"
	Note      string `json:"note"`
	MaxUses   int    `json:"max_uses"`   // 0 = без ограничений
	UsedCount int    `json:"used_count"` // сколько раз использован
	ExpiresAt int64  `json:"expires_at"` // unix timestamp (0 = бессрочно)
	CreatedAt int64  `json:"created_at"`
	CreatedBy string `json:"created_by"`
	Active    bool   `json:"active"`
	TeamID    string `json:"team_id,omitempty"` // если задан — инвайт в конкретную тиму
}

// InviteStore — потокобезопасное хранилище инвайтов в data/invites.json.
type InviteStore struct {
	mu      sync.RWMutex
	invites []*Invite
	byCode  map[string]*Invite
	file    string
}

func NewInviteStore(file string) *InviteStore {
	_ = os.MkdirAll("data", 0755)
	store := &InviteStore{
		byCode: make(map[string]*Invite),
		file:   file,
	}
	store.load()
	return store
}

func (s *InviteStore) load() {
	data, err := os.ReadFile(s.file)
	if err != nil {
		return
	}
	var list []*Invite
	if json.Unmarshal(data, &list) != nil {
		return
	}
	for _, inv := range list {
		s.invites = append(s.invites, inv)
		s.byCode[strings.ToUpper(inv.Code)] = inv
	}
}

func (s *InviteStore) saveLocked() {
	data, err := json.MarshalIndent(s.invites, "", "  ")
	if err != nil {
		return
	}
	tmp := s.file + ".tmp"
	if os.WriteFile(tmp, data, 0600) == nil {
		_ = os.Rename(tmp, s.file)
	}
}

func generateInviteCode() string {
	b := make([]byte, 4)
	_, _ = rand.Read(b)
	part1 := strings.ToUpper(hex.EncodeToString(b[:2]))
	part2 := strings.ToUpper(hex.EncodeToString(b[2:]))
	return fmt.Sprintf("159-%s-%s", part1, part2)
}

func (s *InviteStore) CreateInvite(role, theme, note string, maxUses int, expiresInDays int, createdBy string) (*Invite, error) {
	validRoles := map[string]bool{RoleAdmin: true, RoleWorker: true, RoleVbiver: true}
	if role == "" {
		role = RoleWorker
	}
	if !validRoles[role] {
		return nil, fmt.Errorf("недопустимая роль: %s", role)
	}

	validThemes := map[string]bool{"default": true, "skeet": true, "cyber": true, "terminal": true}
	theme = strings.ToLower(strings.TrimSpace(theme))
	if !validThemes[theme] {
		theme = "default"
	}

	note = sanitizeAuthStr(note, 120)
	if maxUses < 0 {
		maxUses = 0
	}

	var expiresAt int64
	if expiresInDays > 0 {
		expiresAt = time.Now().Add(time.Duration(expiresInDays) * 24 * time.Hour).Unix()
	}

	s.mu.Lock()
	defer s.mu.Unlock()

	var code string
	for i := 0; i < 10; i++ {
		c := generateInviteCode()
		if _, exists := s.byCode[c]; !exists {
			code = c
			break
		}
	}
	if code == "" {
		code = fmt.Sprintf("159-%d", time.Now().UnixNano())
	}

	inv := &Invite{
		Code:      code,
		Role:      role,
		Theme:     theme,
		Note:      note,
		MaxUses:   maxUses,
		UsedCount: 0,
		ExpiresAt: expiresAt,
		CreatedAt: time.Now().Unix(),
		CreatedBy: createdBy,
		Active:    true,
	}

	s.invites = append(s.invites, inv)
	s.byCode[strings.ToUpper(code)] = inv
	s.saveLocked()

	return inv, nil
}

func (s *InviteStore) ListInvites() []*Invite {
	s.mu.RLock()
	defer s.mu.RUnlock()
	out := make([]*Invite, len(s.invites))
	copy(out, s.invites)
	sort.Slice(out, func(i, j int) bool { return out[i].CreatedAt > out[j].CreatedAt })
	return out
}

func (s *InviteStore) GetInvite(code string) (*Invite, bool) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	inv, ok := s.byCode[strings.ToUpper(strings.TrimSpace(code))]
	return inv, ok
}

func (s *InviteStore) DeleteInvite(code string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	cleanCode := strings.ToUpper(strings.TrimSpace(code))
	inv, ok := s.byCode[cleanCode]
	if !ok {
		return fmt.Errorf("инвайт не найден")
	}
	delete(s.byCode, cleanCode)
	for i, it := range s.invites {
		if strings.EqualFold(it.Code, code) {
			s.invites = append(s.invites[:i], s.invites[i+1:]...)
			break
		}
	}
	inv.Active = false
	s.saveLocked()
	return nil
}

func (s *InviteStore) ValidateInvite(code string) (*Invite, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	cleanCode := strings.ToUpper(strings.TrimSpace(code))
	inv, ok := s.byCode[cleanCode]
	if !ok || !inv.Active {
		return nil, fmt.Errorf("инвайт недействителен или удалён")
	}
	if inv.ExpiresAt > 0 && time.Now().Unix() > inv.ExpiresAt {
		return nil, fmt.Errorf("срок действия инвайта истёк")
	}
	if inv.MaxUses > 0 && inv.UsedCount >= inv.MaxUses {
		return nil, fmt.Errorf("лимит активаций данного инвайта исчерпан")
	}
	return inv, nil
}

func (s *InviteStore) UseInvite(code string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	cleanCode := strings.ToUpper(strings.TrimSpace(code))
	inv, ok := s.byCode[cleanCode]
	if !ok || !inv.Active {
		return fmt.Errorf("инвайт недействителен")
	}
	if inv.ExpiresAt > 0 && time.Now().Unix() > inv.ExpiresAt {
		return fmt.Errorf("срок действия инвайта истёк")
	}
	if inv.MaxUses > 0 && inv.UsedCount >= inv.MaxUses {
		return fmt.Errorf("лимит активаций исчерпан")
	}
	inv.UsedCount++
	s.saveLocked()
	return nil
}

// CreateInviteForTeam — создаёт инвайт привязанный к тиме.
func (s *InviteStore) CreateInviteForTeam(role string, maxUses, expiresInDays int, createdBy, teamID string) (*Invite, error) {
	validRoles := map[string]bool{RoleWorker: true, RoleVbiver: true, RoleTrafer: true}
	if role == "" {
		role = RoleWorker
	}
	if !validRoles[role] {
		return nil, fmt.Errorf("недопустимая роль: %s", role)
	}
	if maxUses < 0 {
		maxUses = 0
	}
	var expiresAt int64
	if expiresInDays > 0 {
		expiresAt = time.Now().Add(time.Duration(expiresInDays) * 24 * time.Hour).Unix()
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	var code string
	for i := 0; i < 10; i++ {
		c := generateInviteCode()
		if _, exists := s.byCode[c]; !exists {
			code = c
			break
		}
	}
	if code == "" {
		code = fmt.Sprintf("159-%d", time.Now().UnixNano())
	}
	inv := &Invite{
		Code:      code,
		Role:      role,
		Theme:     "default",
		MaxUses:   maxUses,
		ExpiresAt: expiresAt,
		CreatedAt: time.Now().Unix(),
		CreatedBy: createdBy,
		Active:    true,
		TeamID:    teamID,
	}
	s.invites = append(s.invites, inv)
	s.byCode[strings.ToUpper(code)] = inv
	s.saveLocked()
	return inv, nil
}

// HTTP handlers for invites

// handleListInvites GET /api/invites (owner only)
func handleListInvites(store *InviteStore, auth *AuthStore) http.HandlerFunc {
	return auth.RequireJSON(func(w http.ResponseWriter, r *http.Request) {
		u := userFromCtx(r)
		if u.Role != RoleOwner {
			writeJSON(w, http.StatusForbidden, map[string]string{"error": "только владелец"})
			return
		}
		writeJSON(w, http.StatusOK, store.ListInvites())
	})
}

// handleCreateInvite POST /api/invites (owner only)
func handleCreateInvite(store *InviteStore, auth *AuthStore) http.HandlerFunc {
	return auth.RequireJSON(func(w http.ResponseWriter, r *http.Request) {
		u := userFromCtx(r)
		if u.Role != RoleOwner {
			writeJSON(w, http.StatusForbidden, map[string]string{"error": "только владелец"})
			return
		}
		var req struct {
			Role          string `json:"role"`
			Theme         string `json:"theme"`
			Note          string `json:"note"`
			MaxUses       int    `json:"max_uses"`
			ExpiresInDays int    `json:"expires_in_days"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<14)).Decode(&req); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "некорректный JSON"})
			return
		}
		inv, err := store.CreateInvite(req.Role, req.Theme, req.Note, req.MaxUses, req.ExpiresInDays, u.ID)
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, inv)
	})
}

// handleDeleteInvite DELETE /api/invites/{code} (owner only)
func handleDeleteInvite(store *InviteStore, auth *AuthStore) http.HandlerFunc {
	return auth.RequireJSON(func(w http.ResponseWriter, r *http.Request) {
		u := userFromCtx(r)
		if u.Role != RoleOwner {
			writeJSON(w, http.StatusForbidden, map[string]string{"error": "только владелец"})
			return
		}
		code := r.PathValue("code")
		if err := store.DeleteInvite(code); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
	})
}

// handleInviteInfo GET /api/invite/info?code=... (public)
func handleInviteInfo(store *InviteStore) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		code := strings.TrimSpace(r.URL.Query().Get("code"))
		if code == "" {
			writeJSON(w, http.StatusBadRequest, map[string]any{"valid": false, "error": "код инвайта обязателен"})
			return
		}
		inv, err := store.ValidateInvite(code)
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]any{
				"valid": false,
				"error": err.Error(),
			})
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{
			"valid":      true,
			"code":       inv.Code,
			"role":       inv.Role,
			"theme":      inv.Theme,
			"note":       inv.Note,
			"max_uses":   inv.MaxUses,
			"used_count": inv.UsedCount,
			"expires_at": inv.ExpiresAt,
			"created_at": inv.CreatedAt,
		})
	}
}

// handleAcceptInvite POST /api/invite/accept (public)
func handleAcceptInvite(store *InviteStore, auth *AuthStore, ts *TeamStore) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			Code     string `json:"code"`
			Login    string `json:"login"`
			Password string `json:"password"`
			Nick     string `json:"nick"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<14)).Decode(&req); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "некорректный запрос"})
			return
		}
		req.Code = strings.TrimSpace(req.Code)
		req.Login = strings.TrimSpace(req.Login)
		req.Nick = strings.TrimSpace(req.Nick)

		if req.Code == "" {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "код инвайта обязателен"})
			return
		}
		if req.Login == "" {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "укажите логин"})
			return
		}
		if len(req.Password) < 4 {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "пароль должен быть не менее 4 символов"})
			return
		}
		if req.Nick == "" {
			req.Nick = req.Login
		}

		inv, err := store.ValidateInvite(req.Code)
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
			return
		}

		// Создаём пользователя с ролью из инвайта
		createdUser, err := auth.CreateUser(req.Login, req.Password, inv.Role, req.Nick, "invite:"+inv.Code)
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
			return
		}

		// Фиксируем использование инвайта
		_ = store.UseInvite(req.Code)

		// Если инвайт привязан к тиме — добавляем пользователя в тиму
		if inv.TeamID != "" && ts != nil {
			auth.SetTeamID(createdUser.ID, inv.TeamID)
			ts.AddMember(inv.TeamID, createdUser.ID)
		}

		// Автоматически авторизуем нового пользователя и ставим сессионную куку
		_, token, ok := auth.Authenticate(req.Login, req.Password)
		if ok {
			http.SetCookie(w, &http.Cookie{
				Name:     "session",
				Value:    token,
				Path:     "/",
				HttpOnly: true,
				SameSite: http.SameSiteLaxMode,
				MaxAge:   30 * 24 * 3600,
			})
		}

		writeJSON(w, http.StatusOK, map[string]any{
			"ok":       true,
			"redirect": "/",
			"user":     toPublic(createdUser),
		})
	}
}
