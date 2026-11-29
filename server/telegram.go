package main

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"log"
	"net/http"
	"strings"
	"time"
)

// TelegramSender С€Р»С‘С‚ СѓРІРµРґРѕРјР»РµРЅРёСЏ С‡РµСЂРµР· Bot API. РќР°СЃС‚СЂРѕР№РєРё С‡РёС‚Р°СЋС‚СЃСЏ РёР·
// ConfigStore РЅР° РєР°Р¶РґСѓСЋ РѕС‚РїСЂР°РІРєСѓ вЂ” СЃРјРµРЅР° С‚РѕРєРµРЅР°/id РїРѕРґС…РІР°С‚С‹РІР°РµС‚СЃСЏ Р±РµР· СЂРµСЃС‚Р°СЂС‚Р°.
type TelegramSender struct {
	cfg    *ConfigStore
	client *http.Client
}

func NewTelegramSender(cfg *ConfigStore) *TelegramSender {
	return &TelegramSender{
		cfg:    cfg,
		client: &http.Client{Timeout: 10 * time.Second},
	}
}

// SendInfo РѕС‚РїСЂР°РІР»СЏРµС‚ СѓРІРµРґРѕРјР»РµРЅРёРµ Рѕ РЅРѕРІРѕРј СѓСЃС‚СЂРѕР№СЃС‚РІРµ: РІР»Р°РґРµР»СЊС†Сѓ РІСЃРµРіРґР°,
// РІ РўР“Рљ/С‡Р°С‚ вЂ” РµСЃР»Рё Р·Р°РґР°РЅ chat_id Рё РЅРµ РІРєР»СЋС‡С‘РЅ СЂРµР¶РёРј В«С‚РѕР»СЊРєРѕ РѕРІРЅРµСЂСѓВ».
// РџСЂРё РІС‹РєР»СЋС‡РµРЅРЅРѕРј send_info РёР»Рё РїСѓСЃС‚РѕРј token/owner_id вЂ” no-op.
// Р‘РµР·РѕРїР°СЃРЅРѕ РІС‹Р·С‹РІР°С‚СЊ РёР· РіРѕСЂСѓС‚РёРЅС‹; РѕС€РёР±РєРё С‚РѕР»СЊРєРѕ Р»РѕРіРёСЂСѓСЋС‚СЃСЏ.
func (t *TelegramSender) SendInfo(text string) {
	c := t.cfg.Get().Telegram
	if !c.SendInfo || c.BotToken == "" || c.OwnerID == "" {
		return
	}
	targets := []string{c.OwnerID}
	if !c.OnlyOwner && c.ChatID != "" {
		targets = append(targets, c.ChatID)
	}
	for _, chatID := range targets {
		if err := t.sendMessage(c.BotToken, chatID, text); err != nil {
			log.Printf("telegram send -> %s: %v", chatID, err)
		} else {
			log.Printf("telegram send -> %s: ok", chatID)
		}
	}
}

func (t *TelegramSender) sendMessage(token, chatID, text string) error {
	body, _ := json.Marshal(map[string]string{
		"chat_id": strings.TrimSpace(chatID),
		"text":    text,
		"parse_mode": "HTML",
	})
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodPost,
		"https://api.telegram.org/bot"+token+"/sendMessage",
		bytes.NewReader(body))
	if err != nil {
		return err
	}
	req.Header.Set("Content-Type", "application/json")
	resp, err := t.client.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	var result struct {
		OK          bool   `json:"ok"`
		Description string `json:"description"`
	}
	if err := json.NewDecoder(resp.Body).Decode(&result); err != nil {
		return fmt.Errorf("РЅРµРєРѕСЂСЂРµРєС‚РЅС‹Р№ РѕС‚РІРµС‚ Bot API (HTTP %s)", resp.Status)
	}
	if !result.OK {
		return fmt.Errorf("Bot API: %s", result.Description)
	}
	return nil
}


