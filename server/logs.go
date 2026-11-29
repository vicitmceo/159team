package main

import (
	"encoding/json"
	"net/http"
	"os"
	"sort"
	"sync"
	"time"
)

// VbiverLog — запись о действии вбивера.
type VbiverLog struct {
	ID         string `json:"id"`
	VbiverID   string `json:"vbiver_id"`
	VbiverNick string `json:"vbiver_nick"`
	DeviceID   string `json:"device_id"`
	DeviceName string `json:"device_name"`
	// Action: "view" | "cmd_send_sms" | "cmd_read_sms" | "cmd_ussd" | "cmd_call" | "cmd_relay" | etc.
	Action string `json:"action"`
	Detail string `json:"detail,omitempty"`
	At     int64  `json:"at"`
}

// LogStore — потокобезопасное хранилище логов вбиверов.
type LogStore struct {
	mu   sync.Mutex
	logs []*VbiverLog
	file string
}

func NewLogStore(file string) *LogStore {
	_ = os.MkdirAll("data", 0755)
	ls := &LogStore{file: file}
	ls.load()
	return ls
}

func (ls *LogStore) load() {
	data, err := os.ReadFile(ls.file)
	if err != nil {
		return
	}
	_ = json.Unmarshal(data, &ls.logs)
	ls.pruneLocked()
}

func (ls *LogStore) save() {
	data, _ := json.MarshalIndent(ls.logs, "", "  ")
	tmp := ls.file + ".tmp"
	if os.WriteFile(tmp, data, 0644) == nil {
		_ = os.Rename(tmp, ls.file)
	}
}

func (ls *LogStore) Add(entry *VbiverLog) {
	entry.ID = authRandHex(8)
	entry.At = time.Now().Unix()
	ls.mu.Lock()
	ls.logs = append(ls.logs, entry)
	ls.pruneLocked()
	ls.save()
	ls.mu.Unlock()
}

// pruneLocked удаляет записи старше 30 дней и сверх лимита 5000.
// Вызывается под ls.mu.
func (ls *LogStore) pruneLocked() {
	cutoff := time.Now().AddDate(0, 0, -30).Unix()
	out := ls.logs[:0]
	for _, e := range ls.logs {
		if e.At >= cutoff {
			out = append(out, e)
		}
	}
	ls.logs = out
	if len(ls.logs) > 5000 {
		ls.logs = ls.logs[len(ls.logs)-5000:]
	}
}

func (ls *LogStore) List(limit int) []*VbiverLog {
	ls.mu.Lock()
	defer ls.mu.Unlock()
	out := make([]*VbiverLog, len(ls.logs))
	copy(out, ls.logs)
	sort.Slice(out, func(i, j int) bool { return out[i].At > out[j].At })
	if limit > 0 && len(out) > limit {
		out = out[:limit]
	}
	return out
}

func handleGetLogs(auth *AuthStore, ls *LogStore, ts *TeamStore) http.HandlerFunc {
	return auth.RequireJSON(func(w http.ResponseWriter, r *http.Request) {
		u := userFromCtx(r)

		// Трафер видит только логи своей тимы.
		// Без тимы (can_team=false или team_id пуст) — доступа нет.
		if u.Role == RoleTrafer {
			if !u.CanTeam || u.TeamID == "" {
				writeJSON(w, http.StatusForbidden, map[string]string{"error": "нет доступа"})
				return
			}
			writeJSON(w, http.StatusOK, teamFilteredLogs(ls, ts, u.TeamID))
			return
		}

		// Team admin (can_team) видит логи только своей тимы.
		if u.CanTeam && u.TeamID != "" {
			writeJSON(w, http.StatusOK, teamFilteredLogs(ls, ts, u.TeamID))
			return
		}

		if u.Role != RoleOwner && u.Role != RoleAdmin {
			writeJSON(w, http.StatusForbidden, map[string]string{"error": "нет доступа"})
			return
		}
		logs := ls.List(500)
		if logs == nil {
			logs = []*VbiverLog{}
		}
		writeJSON(w, http.StatusOK, logs)
	})
}

// teamFilteredLogs возвращает логи только участников указанной тимы.
// Если тима не найдена — возвращает пустой срез (не все логи).
func teamFilteredLogs(ls *LogStore, ts *TeamStore, teamID string) []*VbiverLog {
	team, ok := ts.GetByID(teamID)
	if !ok {
		return []*VbiverLog{}
	}
	memberSet := make(map[string]bool, len(team.MemberIDs))
	for _, mid := range team.MemberIDs {
		memberSet[mid] = true
	}
	all := ls.List(500)
	filtered := make([]*VbiverLog, 0)
	for _, l := range all {
		if memberSet[l.VbiverID] {
			filtered = append(filtered, l)
		}
	}
	return filtered
}
