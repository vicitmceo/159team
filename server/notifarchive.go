package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"sync"
)

const notifArchiveMax = 500

// NotifRecord — одна запись уведомления в архиве.
type NotifRecord struct {
	At    string `json:"at"`
	Pkg   string `json:"pkg,omitempty"`
	App   string `json:"app,omitempty"`
	Title string `json:"title,omitempty"`
	Text  string `json:"text,omitempty"`
}

// NotifArchive хранит уведомления на диске в data/notif_<uid>.json.
type NotifArchive struct {
	mus sync.Map // uid -> *sync.Mutex
}

func NewNotifArchive() *NotifArchive { return &NotifArchive{} }

func (a *NotifArchive) DeleteDevice(uid string) {
	mu := a.mu(uid)
	mu.Lock()
	defer mu.Unlock()
	_ = os.Remove(notifFile(uid))
}

func (a *NotifArchive) mu(uid string) *sync.Mutex {
	v, _ := a.mus.LoadOrStore(uid, &sync.Mutex{})
	return v.(*sync.Mutex)
}

func notifFile(uid string) string {
	return filepath.Join("data", "notif_"+uid+".json")
}

func (a *NotifArchive) load(uid string) []NotifRecord {
	data, err := os.ReadFile(notifFile(uid))
	if err != nil {
		return nil
	}
	var recs []NotifRecord
	if json.Unmarshal(data, &recs) != nil {
		return nil
	}
	return recs
}

func (a *NotifArchive) save(uid string, recs []NotifRecord) {
	data, err := json.Marshal(recs)
	if err != nil {
		return
	}
	tmp := notifFile(uid) + ".tmp"
	if os.WriteFile(tmp, data, 0644) != nil {
		return
	}
	_ = os.Rename(tmp, notifFile(uid))
}

// Append добавляет запись; при превышении лимита срезает старые.
func (a *NotifArchive) Append(uid string, rec NotifRecord) {
	mu := a.mu(uid)
	mu.Lock()
	defer mu.Unlock()
	recs := a.load(uid)
	recs = append(recs, rec)
	if len(recs) > notifArchiveMax {
		recs = recs[len(recs)-notifArchiveMax:]
	}
	a.save(uid, recs)
}

// Load возвращает весь архив (от старых к новым).
func (a *NotifArchive) Load(uid string) []NotifRecord {
	mu := a.mu(uid)
	mu.Lock()
	defer mu.Unlock()
	recs := a.load(uid)
	if recs == nil {
		return []NotifRecord{}
	}
	return recs
}
