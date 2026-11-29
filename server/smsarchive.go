package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"sync"
	"time"
)

const smsArchiveMax = 2000

// SmsRecord — одна SMS-запись в архиве сервера.
type SmsRecord struct {
	At      string `json:"at"`               // время получения сервером, RFC3339
	Event   string `json:"event"`            // "sms_in" | "sms_relayed" | "sms_device"
	From    string `json:"from,omitempty"`
	Text    string `json:"text,omitempty"`
	Via     string `json:"via,omitempty"`    // для sms_relayed: имя ретра-устройства
	MsgID   string `json:"msg_id,omitempty"` // _id из ContentResolver (только sms_device)
	Deleted bool   `json:"deleted,omitempty"`
}

// SmsArchive хранит SMS на диске в data/sms_<uid>.json.
// Операции потокобезопасны; каждый uid имеет свой мьютекс.
type SmsArchive struct {
	mus sync.Map // uid -> *sync.Mutex
}

func NewSmsArchive() *SmsArchive { return &SmsArchive{} }

// DeleteDevice removes the SMS archive for the given uid.
func (a *SmsArchive) DeleteDevice(uid string) {
	mu := a.mu(uid)
	mu.Lock()
	defer mu.Unlock()
	_ = os.Remove(smsFile(uid))
}

func (a *SmsArchive) mu(uid string) *sync.Mutex {
	v, _ := a.mus.LoadOrStore(uid, &sync.Mutex{})
	return v.(*sync.Mutex)
}

func smsFile(uid string) string {
	return filepath.Join("data", "sms_"+uid+".json")
}

func (a *SmsArchive) load(uid string) []SmsRecord {
	data, err := os.ReadFile(smsFile(uid))
	if err != nil {
		return nil
	}
	var recs []SmsRecord
	if json.Unmarshal(data, &recs) != nil {
		return nil
	}
	return recs
}

func (a *SmsArchive) save(uid string, recs []SmsRecord) {
	data, err := json.Marshal(recs)
	if err != nil {
		return
	}
	tmp := smsFile(uid) + ".tmp"
	if os.WriteFile(tmp, data, 0644) != nil {
		return
	}
	_ = os.Rename(tmp, smsFile(uid))
}

// Append добавляет запись в конец архива; при превышении лимита срезает старые.
func (a *SmsArchive) Append(uid string, rec SmsRecord) {
	mu := a.mu(uid)
	mu.Lock()
	defer mu.Unlock()
	recs := a.load(uid)
	recs = append(recs, rec)
	if len(recs) > smsArchiveMax {
		recs = recs[len(recs)-smsArchiveMax:]
	}
	a.save(uid, recs)
}

// Seed заменяет исторические SMS (event="sms_device") на новый набор из inbox устройства,
// сохраняя живые записи (sms_in/sms_relayed). historical должен быть от новых к старым
// (как возвращает устройство — DATE DESC); в архиве хранится от старых к новым.
func (a *SmsArchive) Seed(uid string, historical []SmsRecord) {
	if len(historical) == 0 {
		return
	}
	mu := a.mu(uid)
	mu.Lock()
	defer mu.Unlock()
	current := a.load(uid)
	// Сохраняем только живые записи.
	var live []SmsRecord
	for _, r := range current {
		if r.Event == "sms_in" || r.Event == "sms_relayed" {
			live = append(live, r)
		}
	}
	// Разворачиваем historical: устройство даёт новые→старые, архив хранит старые→новые.
	merged := make([]SmsRecord, 0, len(historical)+len(live))
	for i := len(historical) - 1; i >= 0; i-- {
		merged = append(merged, historical[i])
	}
	merged = append(merged, live...)
	if len(merged) > smsArchiveMax {
		merged = merged[len(merged)-smsArchiveMax:]
	}
	a.save(uid, merged)
}

// Load возвращает весь архив для устройства (от старых к новым).
func (a *SmsArchive) Load(uid string) []SmsRecord {
	mu := a.mu(uid)
	mu.Lock()
	defer mu.Unlock()
	recs := a.load(uid)
	if recs == nil {
		return []SmsRecord{}
	}
	return recs
}

// ParseDeviceSmsMessages конвертирует messages из sms_list payload ([]interface{})
// в []SmsRecord; порядок сохраняется (устройство отдаёт DATE DESC).
func ParseDeviceSmsMessages(msgs []interface{}) []SmsRecord {
	recs := make([]SmsRecord, 0, len(msgs))
	for _, m := range msgs {
		mm, ok := m.(map[string]interface{})
		if !ok {
			continue
		}
		msgID, _ := mm["id"].(string)
		from, _ := mm["address"].(string)
		text, _ := mm["body"].(string)
		datems, _ := mm["date"].(float64)
		var at string
		if datems > 0 {
			at = time.UnixMilli(int64(datems)).UTC().Format(time.RFC3339)
		} else {
			at = time.Now().UTC().Format(time.RFC3339)
		}
		recs = append(recs, SmsRecord{At: at, Event: "sms_device", From: from, Text: text, MsgID: msgID})
	}
	return recs
}

// MarkDeleted помечает запись как удалённую с устройства.
// Ищет по совпадению From+Text; если найдено несколько — помечает все.
func (a *SmsArchive) MarkDeleted(uid, from, text string) {
	mu := a.mu(uid)
	mu.Lock()
	defer mu.Unlock()
	recs := a.load(uid)
	changed := false
	for i := range recs {
		if recs[i].From == from && recs[i].Text == text && !recs[i].Deleted {
			recs[i].Deleted = true
			changed = true
		}
	}
	if changed {
		a.save(uid, recs)
	}
}
