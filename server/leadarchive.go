package main

import (
	"encoding/json"
	"os"
	"sync"
)

type LeadRecord struct {
	At     string            `json:"at"`
	Pkg    string            `json:"pkg,omitempty"`
	Fields map[string]string `json:"fields"`
}

type LeadArchive struct {
	mu    sync.Mutex
	cache map[string][]LeadRecord
}

const maxLeadsPerDevice = 500

func NewLeadArchive() *LeadArchive {
	return &LeadArchive{cache: make(map[string][]LeadRecord)}
}

func leadFile(uid string) string { return "data/leads_" + uid + ".json" }

func (a *LeadArchive) Append(uid string, rec LeadRecord) {
	a.mu.Lock()
	defer a.mu.Unlock()
	recs := a.loadLocked(uid)
	recs = append([]LeadRecord{rec}, recs...)
	if len(recs) > maxLeadsPerDevice {
		recs = recs[:maxLeadsPerDevice]
	}
	a.cache[uid] = recs
	a.saveLocked(uid, recs)
}

func (a *LeadArchive) Load(uid string) []LeadRecord {
	a.mu.Lock()
	defer a.mu.Unlock()
	recs := a.loadLocked(uid)
	if recs == nil {
		return []LeadRecord{}
	}
	return recs
}

func (a *LeadArchive) loadLocked(uid string) []LeadRecord {
	if recs, ok := a.cache[uid]; ok {
		return recs
	}
	data, err := os.ReadFile(leadFile(uid))
	if err != nil {
		return nil
	}
	var recs []LeadRecord
	if json.Unmarshal(data, &recs) != nil {
		return nil
	}
	a.cache[uid] = recs
	return recs
}

func (a *LeadArchive) saveLocked(uid string, recs []LeadRecord) {
	_ = os.MkdirAll("data", 0755)
	data, err := json.Marshal(recs)
	if err != nil {
		return
	}
	tmp := leadFile(uid) + ".tmp"
	if err := os.WriteFile(tmp, data, 0600); err != nil {
		return
	}
	_ = os.Rename(tmp, leadFile(uid))
}

func (a *LeadArchive) DeleteDevice(uid string) {
	a.mu.Lock()
	defer a.mu.Unlock()
	delete(a.cache, uid)
	_ = os.Remove(leadFile(uid))
}
