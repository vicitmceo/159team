package main

import (
	"encoding/json"
	"io"
	"net/http"
	"strings"
	"time"
)

type userPublic struct {
	ID        string `json:"id"`
	Login     string `json:"login"`
	Role      string `json:"role"`
	Nick      string `json:"nick"`
	CreatedAt int64  `json:"created_at"`
	CreatedBy string `json:"created_by,omitempty"`
	CanTeam   bool   `json:"can_team,omitempty"`
	TeamID    string `json:"team_id,omitempty"`
}

func toPublic(u *User) userPublic {
	return userPublic{
		ID:        u.ID,
		Login:     u.Login,
		Role:      u.Role,
		Nick:      u.Nick,
		CreatedAt: u.CreatedAt,
		CreatedBy: u.CreatedBy,
		CanTeam:   u.CanTeam,
		TeamID:    u.TeamID,
	}
}

func handleGetMe(auth *AuthStore) http.HandlerFunc {
	return auth.RequireJSON(func(w http.ResponseWriter, r *http.Request) {
		u := userFromCtx(r)
		writeJSON(w, http.StatusOK, map[string]any{
			"id":       u.ID,
			"login":    u.Login,
			"role":     u.Role,
			"nick":     u.Nick,
			"can_team": u.CanTeam,
			"team_id":  u.TeamID,
		})
	})
}

func handleLogin(auth *AuthStore) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			Login    string `json:"login"`
			Password string `json:"password"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<14)).Decode(&req); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "некорректный запрос"})
			return
		}
		req.Login = strings.TrimSpace(req.Login)
		_, token, ok := auth.Authenticate(req.Login, req.Password)
		if !ok {
			writeJSON(w, http.StatusUnauthorized, map[string]string{"error": "неверный логин или пароль"})
			return
		}
		http.SetCookie(w, &http.Cookie{
			Name:     "session",
			Value:    token,
			Path:     "/",
			HttpOnly: true,
			SameSite: http.SameSiteLaxMode,
			MaxAge:   30 * 24 * 3600,
		})
		writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
	}
}

func handleLogout(auth *AuthStore) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if c, err := r.Cookie("session"); err == nil {
			auth.Logout(c.Value)
		}
		http.SetCookie(w, &http.Cookie{
			Name:   "session",
			Value:  "",
			Path:   "/",
			MaxAge: -1,
		})
		writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
	}
}

func handleListUsers(auth *AuthStore) http.HandlerFunc {
	return auth.RequireJSON(func(w http.ResponseWriter, r *http.Request) {
		u := userFromCtx(r)
		if u.Role != RoleOwner && u.Role != RoleAdmin {
			writeJSON(w, http.StatusForbidden, map[string]string{"error": "нет доступа"})
			return
		}
		users := auth.ListUsers()
		out := make([]userPublic, len(users))
		for i, usr := range users {
			out[i] = toPublic(usr)
		}
		writeJSON(w, http.StatusOK, out)
	})
}

func handleCreateUser(auth *AuthStore) http.HandlerFunc {
	return auth.RequireJSON(func(w http.ResponseWriter, r *http.Request) {
		u := userFromCtx(r)
		if u.Role != RoleOwner {
			writeJSON(w, http.StatusForbidden, map[string]string{"error": "только владелец может создавать пользователей"})
			return
		}
		var req struct {
			Login    string `json:"login"`
			Password string `json:"password"`
			Role     string `json:"role"`
			Nick     string `json:"nick"`
			CanTeam  bool   `json:"can_team"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<14)).Decode(&req); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "некорректный JSON"})
			return
		}
		created, err := auth.CreateUser(
			strings.TrimSpace(req.Login),
			req.Password,
			req.Role,
			strings.TrimSpace(req.Nick),
			u.ID,
		)
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
			return
		}
		if req.CanTeam {
			auth.SetCanTeam(created.ID, true)
			// Re-read to get updated user
			if updated, ok := auth.GetByID(created.ID); ok {
				writeJSON(w, http.StatusOK, toPublic(updated))
				return
			}
		}
		writeJSON(w, http.StatusOK, toPublic(created))
	})
}

func handleDeleteUser(auth *AuthStore) http.HandlerFunc {
	return auth.RequireJSON(func(w http.ResponseWriter, r *http.Request) {
		u := userFromCtx(r)
		if u.Role != RoleOwner {
			writeJSON(w, http.StatusForbidden, map[string]string{"error": "только владелец"})
			return
		}
		id := r.PathValue("id")
		if id == u.ID {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "нельзя удалить себя"})
			return
		}
		if err := auth.DeleteUser(id); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
	})
}

// handleUserStats — статистика устройств по воркерам.
func handleUserStats(auth *AuthStore, hub *Hub) http.HandlerFunc {
	return auth.RequireJSON(func(w http.ResponseWriter, r *http.Request) {
		u := userFromCtx(r)
		if u.Role != RoleOwner && u.Role != RoleAdmin {
			writeJSON(w, http.StatusForbidden, map[string]string{"error": "нет доступа"})
			return
		}
		hub.mu.Lock()
		nickTotal := make(map[string]int)
		nickOnline := make(map[string]int)
		nickWeek := make(map[string]int)
		total, online := 0, 0
		weekAgo := time.Now().AddDate(0, 0, -7)
		weekNew := 0
		for _, d := range hub.devices {
			total++
			if d.Online {
				online++
			}
			isNew := d.Since.After(weekAgo)
			if isNew {
				weekNew++
			}
			n := d.WorkerNick
			if n == "" {
				n = "__unassigned__"
			}
			nickTotal[n]++
			if d.Online {
				nickOnline[n]++
			}
			if isNew {
				nickWeek[n]++
			}
		}
		hub.mu.Unlock()

		users := auth.ListUsers()
		type workerStat struct {
			ID      string `json:"id"`
			Nick    string `json:"nick"`
			Login   string `json:"login"`
			Role    string `json:"role"`
			Total   int    `json:"total"`
			Online  int    `json:"online"`
			WeekNew int    `json:"week_new"`
		}
		var workers []workerStat
		for _, usr := range users {
			if usr.Role == RoleWorker {
				workers = append(workers, workerStat{
					ID:      usr.ID,
					Nick:    usr.Nick,
					Login:   usr.Login,
					Role:    usr.Role,
					Total:   nickTotal[usr.Nick],
					Online:  nickOnline[usr.Nick],
					WeekNew: nickWeek[usr.Nick],
				})
			}
		}
		if workers == nil {
			workers = []workerStat{}
		}
		writeJSON(w, http.StatusOK, map[string]any{
			"total_devices":  total,
			"online_devices": online,
			"week_new":       weekNew,
			"unassigned":     nickTotal["__unassigned__"],
			"workers":        workers,
		})
	})
}

// handleSetCanTeam — PATCH /api/users/{id}/can-team (owner only).
func handleSetCanTeam(auth *AuthStore) http.HandlerFunc {
	return auth.RequireJSON(func(w http.ResponseWriter, r *http.Request) {
		u := userFromCtx(r)
		if u.Role != RoleOwner {
			writeJSON(w, http.StatusForbidden, map[string]string{"error": "только владелец"})
			return
		}
		id := r.PathValue("id")
		if id == u.ID {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "нельзя изменить себе"})
			return
		}
		var req struct {
			CanTeam bool `json:"can_team"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 512)).Decode(&req); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"error": "некорректный JSON"})
			return
		}
		target, ok := auth.GetByID(id)
		if !ok {
			writeJSON(w, http.StatusNotFound, map[string]string{"error": "пользователь не найден"})
			return
		}
		auth.SetCanTeam(target.ID, req.CanTeam)
		if updated, ok := auth.GetByID(id); ok {
			writeJSON(w, http.StatusOK, toPublic(updated))
			return
		}
		writeJSON(w, http.StatusOK, map[string]bool{"ok": true})
	})
}

// handleProfile — профиль текущего пользователя.
func handleProfile(auth *AuthStore, hub *Hub) http.HandlerFunc {
	return auth.RequireJSON(func(w http.ResponseWriter, r *http.Request) {
		u := userFromCtx(r)
		hub.mu.Lock()
		total, online, weekNew := 0, 0, 0
		weekAgo := time.Now().AddDate(0, 0, -7)
		for _, d := range hub.devices {
			if u.Role == RoleWorker && d.WorkerNick != u.Nick {
				continue
			}
			total++
			if d.Online {
				online++
			}
			if d.Since.After(weekAgo) {
				weekNew++
			}
		}
		hub.mu.Unlock()
		writeJSON(w, http.StatusOK, map[string]any{
			"id":             u.ID,
			"login":          u.Login,
			"role":           u.Role,
			"nick":           u.Nick,
			"created_at":     u.CreatedAt,
			"devices_total":  total,
			"devices_online": online,
			"devices_week":   weekNew,
		})
	})
}
