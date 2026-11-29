package main

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net/http"
	"os"
	"sort"
	"sync"
	"time"

	"golang.org/x/crypto/bcrypt"
)

const (
	RoleOwner  = "owner"
	RoleAdmin  = "admin"
	RoleWorker = "worker"
	RoleVbiver = "vbiver"
	RoleTrafer = "trafer"
)

// User — запись пользователя панели.
type User struct {
	ID        string `json:"id"`
	Login     string `json:"login"`
	PassHash  string `json:"pass_hash"`
	Role      string `json:"role"`
	Nick      string `json:"nick"`
	CreatedAt int64  `json:"created_at"`
	CreatedBy string `json:"created_by,omitempty"`
	CanTeam   bool   `json:"can_team,omitempty"`
	TeamID    string `json:"team_id,omitempty"`
}

type authSession struct {
	UserID    string
	ExpiresAt time.Time
}

// AuthStore — хранилище пользователей и сессий.
type AuthStore struct {
	mu       sync.RWMutex
	users    []*User
	byID     map[string]*User
	byLogin  map[string]*User
	sessions map[string]*authSession
	file     string
}

type ctxUserKey struct{}

func NewAuthStore(file string) *AuthStore {
	_ = os.MkdirAll("data", 0755)
	as := &AuthStore{
		byID:     make(map[string]*User),
		byLogin:  make(map[string]*User),
		sessions: make(map[string]*authSession),
		file:     file,
	}
	as.load()
	as.ensureOwner()
	return as
}

func (as *AuthStore) load() {
	data, err := os.ReadFile(as.file)
	if err != nil {
		return
	}
	var users []*User
	if json.Unmarshal(data, &users) != nil {
		return
	}
	for _, u := range users {
		as.users = append(as.users, u)
		as.byID[u.ID] = u
		as.byLogin[u.Login] = u
	}
}

func (as *AuthStore) saveLocked() {
	data, err := json.MarshalIndent(as.users, "", "  ")
	if err != nil {
		return
	}
	tmp := as.file + ".tmp"
	if os.WriteFile(tmp, data, 0600) == nil {
		_ = os.Rename(tmp, as.file)
	}
}

func (as *AuthStore) ensureOwner() {
	as.mu.Lock()
	defer as.mu.Unlock()
	for _, u := range as.users {
		if u.Role == RoleOwner {
			return
		}
	}
	hash, _ := bcrypt.GenerateFromPassword([]byte("owwnerka133777"), 12)
	u := &User{
		ID:        authRandHex(8),
		Login:     "owner",
		PassHash:  string(hash),
		Role:      RoleOwner,
		Nick:      "Владелец",
		CreatedAt: time.Now().Unix(),
	}
	as.users = append(as.users, u)
	as.byID[u.ID] = u
	as.byLogin[u.Login] = u
	as.saveLocked()
}

func authRandHex(n int) string {
	b := make([]byte, n)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

// Authenticate — проверяет логин/пароль и создаёт сессию.
func (as *AuthStore) Authenticate(login, password string) (*User, string, bool) {
	as.mu.RLock()
	u, ok := as.byLogin[login]
	as.mu.RUnlock()
	if !ok {
		bcrypt.CompareHashAndPassword([]byte("$2a$12$placeholder"), []byte(password)) // timing
		return nil, "", false
	}
	if bcrypt.CompareHashAndPassword([]byte(u.PassHash), []byte(password)) != nil {
		return nil, "", false
	}
	token := authRandHex(32)
	as.mu.Lock()
	as.sessions[token] = &authSession{
		UserID:    u.ID,
		ExpiresAt: time.Now().Add(30 * 24 * time.Hour),
	}
	as.mu.Unlock()
	return u, token, true
}

// GetByToken — возвращает пользователя по токену сессии.
func (as *AuthStore) GetByToken(token string) (*User, bool) {
	if token == "" {
		return nil, false
	}
	as.mu.RLock()
	sess, ok := as.sessions[token]
	as.mu.RUnlock()
	if !ok || time.Now().After(sess.ExpiresAt) {
		return nil, false
	}
	as.mu.RLock()
	u, ok := as.byID[sess.UserID]
	as.mu.RUnlock()
	return u, ok
}

func (as *AuthStore) Logout(token string) {
	as.mu.Lock()
	delete(as.sessions, token)
	as.mu.Unlock()
}

func (as *AuthStore) GetByID(id string) (*User, bool) {
	as.mu.RLock()
	defer as.mu.RUnlock()
	u, ok := as.byID[id]
	return u, ok
}

func (as *AuthStore) ListUsers() []*User {
	as.mu.RLock()
	defer as.mu.RUnlock()
	out := make([]*User, len(as.users))
	copy(out, as.users)
	sort.Slice(out, func(i, j int) bool { return out[i].CreatedAt < out[j].CreatedAt })
	return out
}

func (as *AuthStore) CreateUser(login, password, role, nick, createdByID string) (*User, error) {
	login = sanitizeAuthStr(login, 50)
	nick = sanitizeAuthStr(nick, 80)
	if login == "" {
		return nil, fmt.Errorf("логин обязателен")
	}
	if len(password) < 4 || len(password) > 128 {
		return nil, fmt.Errorf("пароль: 4-128 символов")
	}
	validRoles := map[string]bool{RoleAdmin: true, RoleWorker: true, RoleVbiver: true, RoleTrafer: true}
	if !validRoles[role] {
		return nil, fmt.Errorf("недопустимая роль: %s", role)
	}
	if nick == "" {
		nick = login
	}
	hash, err := bcrypt.GenerateFromPassword([]byte(password), 12)
	if err != nil {
		return nil, err
	}
	as.mu.Lock()
	defer as.mu.Unlock()
	if _, exists := as.byLogin[login]; exists {
		return nil, fmt.Errorf("логин занят")
	}
	u := &User{
		ID:        authRandHex(8),
		Login:     login,
		PassHash:  string(hash),
		Role:      role,
		Nick:      nick,
		CreatedAt: time.Now().Unix(),
		CreatedBy: createdByID,
	}
	as.users = append(as.users, u)
	as.byID[u.ID] = u
	as.byLogin[u.Login] = u
	as.saveLocked()
	return u, nil
}

func (as *AuthStore) DeleteUser(id string) error {
	as.mu.Lock()
	defer as.mu.Unlock()
	u, ok := as.byID[id]
	if !ok {
		return fmt.Errorf("пользователь не найден")
	}
	if u.Role == RoleOwner {
		return fmt.Errorf("нельзя удалить владельца")
	}
	delete(as.byID, id)
	delete(as.byLogin, u.Login)
	for i, usr := range as.users {
		if usr.ID == id {
			as.users = append(as.users[:i], as.users[i+1:]...)
			break
		}
	}
	as.saveLocked()
	return nil
}

func (as *AuthStore) SetCanTeam(id string, v bool) {
	as.mu.Lock()
	defer as.mu.Unlock()
	u, ok := as.byID[id]
	if !ok {
		return
	}
	u.CanTeam = v
	as.saveLocked()
}

func (as *AuthStore) SetTeamID(userID, teamID string) {
	as.mu.Lock()
	defer as.mu.Unlock()
	u, ok := as.byID[userID]
	if !ok {
		return
	}
	u.TeamID = teamID
	as.saveLocked()
}

func (as *AuthStore) ClearTeamID(userID string) {
	as.mu.Lock()
	defer as.mu.Unlock()
	u, ok := as.byID[userID]
	if !ok {
		return
	}
	u.TeamID = ""
	as.saveLocked()
}

func sanitizeAuthStr(s string, max int) string {
	if len(s) > max {
		return s[:max]
	}
	return s
}

// tokenFromRequest — достаёт токен из cookie или query-параметра token.
func tokenFromRequest(r *http.Request) string {
	if c, err := r.Cookie("session"); err == nil && c.Value != "" {
		return c.Value
	}
	return r.URL.Query().Get("token")
}

// Require — HTTP middleware: редирект на /login если не авторизован.
func (as *AuthStore) Require(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		u, ok := as.GetByToken(tokenFromRequest(r))
		if !ok {
			http.Redirect(w, r, "/login", http.StatusFound)
			return
		}
		ctx := context.WithValue(r.Context(), ctxUserKey{}, u)
		next(w, r.WithContext(ctx))
	}
}

// RequireJSON — middleware для API: возвращает 401 JSON вместо редиректа.
func (as *AuthStore) RequireJSON(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		u, ok := as.GetByToken(tokenFromRequest(r))
		if !ok {
			writeJSON(w, http.StatusUnauthorized, map[string]string{"error": "не авторизован"})
			return
		}
		ctx := context.WithValue(r.Context(), ctxUserKey{}, u)
		next(w, r.WithContext(ctx))
	}
}

func userFromCtx(r *http.Request) *User {
	u, _ := r.Context().Value(ctxUserKey{}).(*User)
	return u
}
