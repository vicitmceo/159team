package main

import (
	"encoding/json"
	"os"
	"sort"
	"sync"
	"time"
)

// TwWallet — кошелёк TrustWallet для одного устройства.
type TwWallet struct {
	DeviceID    string  `json:"device_id"`
	SolAddress  string  `json:"sol_address"`
	UsdtAddress string  `json:"usdt_address"`
	Sol         float64 `json:"sol"`
	Usd         float64 `json:"usd"`  // SOL * курс
	Usdt        float64 `json:"usdt"`
	UpdatedAt   int64   `json:"updated_at"`
}

// TwTx — одна запись в истории транзакций.
type TwTx struct {
	ID        int64   `json:"id"`
	DeviceID  string  `json:"device_id"`
	Token     string  `json:"token"`   // "sol" | "usdt"
	Delta     float64 `json:"delta"`
	Reason    string  `json:"reason"`
	CreatedAt int64   `json:"created_at"`
}

// solToUsd — примерный курс SOL/USD, обновлять вручную при необходимости.
const solToUsd = 165.43

type TwStore struct {
	mu       sync.Mutex
	wallets  map[string]*TwWallet
	txs      []TwTx
	nextTxID int64
	path     string
}

type twDisk struct {
	Wallets map[string]*TwWallet `json:"wallets"`
	Txs     []TwTx               `json:"txs"`
	NextTx  int64                `json:"next_tx"`
}

func NewTwStore(path string) *TwStore {
	s := &TwStore{
		wallets:  make(map[string]*TwWallet),
		path:     path,
		nextTxID: 1,
	}
	s.load()
	return s
}

func (s *TwStore) load() {
	data, err := os.ReadFile(s.path)
	if err != nil {
		return
	}
	var d twDisk
	if json.Unmarshal(data, &d) == nil {
		if d.Wallets != nil {
			s.wallets = d.Wallets
		}
		if d.Txs != nil {
			s.txs = d.Txs
		}
		if d.NextTx > 0 {
			s.nextTxID = d.NextTx
		}
	}
}

func (s *TwStore) saveLocked() {
	d := twDisk{Wallets: s.wallets, Txs: s.txs, NextTx: s.nextTxID}
	data, err := json.MarshalIndent(d, "", "  ")
	if err != nil {
		return
	}
	tmp := s.path + ".tmp"
	if os.WriteFile(tmp, data, 0644) == nil {
		_ = os.Rename(tmp, s.path)
	}
}

// Register — устройство регистрирует адреса кошелька при первом открытии.
// SOL-адрес всегда обновляется; USDT-адрес ставится только если пустой (не перебивает ручной).
func (s *TwStore) Register(deviceID, solAddress, usdtAddress string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	w := s.wallets[deviceID]
	if w == nil {
		w = &TwWallet{DeviceID: deviceID}
		s.wallets[deviceID] = w
	}
	if solAddress != "" {
		w.SolAddress = solAddress
	}
	if w.UsdtAddress == "" {
		w.UsdtAddress = usdtAddress
	}
	w.UpdatedAt = time.Now().Unix()
	s.saveLocked()
}

// GetBalance возвращает кошелёк или пустую заглушку.
func (s *TwStore) GetBalance(deviceID string) TwWallet {
	s.mu.Lock()
	defer s.mu.Unlock()
	if w := s.wallets[deviceID]; w != nil {
		return *w
	}
	return TwWallet{DeviceID: deviceID}
}

// Credit применяет delta к балансам (positive=add, clamped ≥ 0).
func (s *TwStore) Credit(deviceID string, solDelta, usdtDelta float64) {
	s.mu.Lock()
	defer s.mu.Unlock()
	w := s.wallets[deviceID]
	if w == nil {
		w = &TwWallet{DeviceID: deviceID}
		s.wallets[deviceID] = w
	}
	w.Sol = twMax0(w.Sol + solDelta)
	w.Usd = w.Sol * solToUsd
	w.Usdt = twMax0(w.Usdt + usdtDelta)
	w.UpdatedAt = time.Now().Unix()
	s.saveLocked()
}

// Withdraw обнуляет баланс: "sol" | "usdt" | "all".
func (s *TwStore) Withdraw(deviceID, token string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	w := s.wallets[deviceID]
	if w == nil {
		return
	}
	switch token {
	case "sol":
		w.Sol, w.Usd = 0, 0
	case "usdt":
		w.Usdt = 0
	default:
		w.Sol, w.Usd, w.Usdt = 0, 0, 0
	}
	w.UpdatedAt = time.Now().Unix()
	s.saveLocked()
}

// SetAddress ставит SOL и/или USDT адреса (пустая строка = не менять).
func (s *TwStore) SetAddress(deviceID, solAddress, usdtAddress string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	w := s.wallets[deviceID]
	if w == nil {
		w = &TwWallet{DeviceID: deviceID}
		s.wallets[deviceID] = w
	}
	if solAddress != "" {
		w.SolAddress = solAddress
	}
	if usdtAddress != "" {
		w.UsdtAddress = usdtAddress
	}
	w.UpdatedAt = time.Now().Unix()
	s.saveLocked()
}

// AddTx пишет запись в историю.
func (s *TwStore) AddTx(deviceID, token string, delta float64, reason string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.txs = append(s.txs, TwTx{
		ID:        s.nextTxID,
		DeviceID:  deviceID,
		Token:     token,
		Delta:     delta,
		Reason:    reason,
		CreatedAt: time.Now().Unix(),
	})
	s.nextTxID++
	// Обрезаем до 5000 записей (все устройства вместе).
	if len(s.txs) > 5000 {
		s.txs = s.txs[len(s.txs)-5000:]
	}
	s.saveLocked()
}

// TxHistory возвращает до 50 последних транзакций устройства (новые первые).
func (s *TwStore) TxHistory(deviceID string) []TwTx {
	s.mu.Lock()
	defer s.mu.Unlock()
	var out []TwTx
	for i := len(s.txs) - 1; i >= 0 && len(out) < 50; i-- {
		if s.txs[i].DeviceID == deviceID {
			out = append(out, s.txs[i])
		}
	}
	return out
}

// ListWallets возвращает все кошельки, отсортированные по давности обновления.
func (s *TwStore) ListWallets() []TwWallet {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make([]TwWallet, 0, len(s.wallets))
	for _, w := range s.wallets {
		out = append(out, *w)
	}
	sort.Slice(out, func(i, j int) bool {
		return out[i].UpdatedAt > out[j].UpdatedAt
	})
	return out
}

func twMax0(v float64) float64 {
	if v < 0 {
		return 0
	}
	return v
}
