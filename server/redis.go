package main

import (
	"context"
	"encoding/json"
	"fmt"
	"log"
	"time"

	"github.com/redis/go-redis/v9"
)

// ─── Каналы и ключи ───────────────────────────────────────────────────────────

const (
	rcPresenceCh = "rc:presence" // события online/offline устройств
	rcEventCh    = "rc:event"    // события от устройств (pin, sms, otp, …)
	rcCmdChFmt   = "rc:cmd:%s"   // команды к конкретному серверу: rc:cmd:{serverID}
	rcDevKeyFmt  = "rc:dev:%s"   // TTL-ключ присутствия: rc:dev:{uid} → serverID
	rcDevTTL     = 90 * time.Second
)

// ─── Типы сообщений ───────────────────────────────────────────────────────────

// rcPresenceMsg — событие появления/исчезновения устройства.
// type: "online" | "offline" | "hello" (запрос переброса всех онлайн-устройств)
type rcPresenceMsg struct {
	Type       string `json:"type"`
	UID        string `json:"uid,omitempty"`
	ServerID   string `json:"server"`
	Name       string `json:"name,omitempty"`
	Number     string `json:"number,omitempty"`
	Battery    int    `json:"battery,omitempty"`
	Net        string `json:"net,omitempty"`
	Signal     int    `json:"signal,omitempty"`
	WorkerNick string `json:"worker_nick,omitempty"`
	A11y       bool   `json:"a11y,omitempty"`
}

// rcEventMsg — событие устройства для панелей всех серверов.
type rcEventMsg struct {
	ServerID string          `json:"server"`
	UID      string          `json:"uid"`
	Payload  json.RawMessage `json:"payload"`
}

// rcCmdMsg — команда от панели одного сервера устройству на другом.
type rcCmdMsg struct {
	UID string          `json:"uid"`
	Cmd json.RawMessage `json:"cmd"`
}

// ─── Клиент Redis ─────────────────────────────────────────────────────────────

type redisHub struct {
	rdb      *redis.Client
	serverID string
	ctx      context.Context
	cancel   context.CancelFunc
}

// newRedisHub создаёт подключение к Redis.
// Если url пуст — возвращает «заглушку» (все методы no-op).
func newRedisHub(url, serverID string) *redisHub {
	rh := &redisHub{serverID: serverID}
	if url == "" {
		return rh
	}
	opt, err := redis.ParseURL(url)
	if err != nil {
		log.Printf("redis: неверный URL: %v — Redis отключён", err)
		return rh
	}
	ctx, cancel := context.WithCancel(context.Background())
	rh.ctx = ctx
	rh.cancel = cancel
	rh.rdb = redis.NewClient(opt)
	if pingErr := rh.rdb.Ping(ctx).Err(); pingErr != nil {
		log.Printf("redis: ping не прошёл: %v — Redis отключён", pingErr)
		_ = rh.rdb.Close()
		rh.rdb = nil
		cancel()
		rh.ctx = nil
		rh.cancel = nil
	} else {
		log.Printf("redis: подключён, serverID=%s", serverID)
	}
	return rh
}

func (rh *redisHub) enabled() bool { return rh != nil && rh.rdb != nil }

// publish публикует v в channel (JSON-сериализация).
func (rh *redisHub) publish(channel string, v any) {
	if !rh.enabled() {
		return
	}
	data, err := json.Marshal(v)
	if err != nil {
		return
	}
	if err := rh.rdb.Publish(rh.ctx, channel, data).Err(); err != nil {
		log.Printf("redis: publish %s: %v", channel, err)
	}
}

// subscribe подписывается на каналы и возвращает *redis.PubSub.
func (rh *redisHub) subscribe(channels ...string) *redis.PubSub {
	return rh.rdb.Subscribe(rh.ctx, channels...)
}

// setDeviceOnline выставляет TTL-ключ присутствия.
func (rh *redisHub) setDeviceOnline(uid string) {
	if !rh.enabled() {
		return
	}
	_ = rh.rdb.Set(rh.ctx, fmt.Sprintf(rcDevKeyFmt, uid), rh.serverID, rcDevTTL).Err()
}

// renewDeviceTTL обновляет TTL существующего ключа (вызывается из heartbeat).
func (rh *redisHub) renewDeviceTTL(uid string) {
	if !rh.enabled() {
		return
	}
	_ = rh.rdb.Expire(rh.ctx, fmt.Sprintf(rcDevKeyFmt, uid), rcDevTTL).Err()
}

// setDeviceOffline удаляет ключ присутствия.
func (rh *redisHub) setDeviceOffline(uid string) {
	if !rh.enabled() {
		return
	}
	_ = rh.rdb.Del(rh.ctx, fmt.Sprintf(rcDevKeyFmt, uid)).Err()
}

// getDeviceServer возвращает serverID владельца устройства (пусто = не найден).
func (rh *redisHub) getDeviceServer(uid string) string {
	if !rh.enabled() {
		return ""
	}
	val, err := rh.rdb.Get(rh.ctx, fmt.Sprintf(rcDevKeyFmt, uid)).Result()
	if err != nil {
		return ""
	}
	return val
}

// myCmdChannel — канал для входящих команд от других серверов к этому.
func (rh *redisHub) myCmdChannel() string {
	return fmt.Sprintf(rcCmdChFmt, rh.serverID)
}

// cmdChannelFor — канал команд целевого сервера.
func (rh *redisHub) cmdChannelFor(serverID string) string {
	return fmt.Sprintf(rcCmdChFmt, serverID)
}

func (rh *redisHub) close() {
	if !rh.enabled() {
		return
	}
	rh.cancel()
	_ = rh.rdb.Close()
}
