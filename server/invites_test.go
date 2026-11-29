package main

import (
	"os"
	"testing"
	"time"
)

func TestInviteStore(t *testing.T) {
	testFile := "data/test_invites.json"
	defer os.Remove(testFile)

	store := NewInviteStore(testFile)

	// Create invite
	inv, err := store.CreateInvite(RoleWorker, "default", "Тестовый инвайт", 1, 7, "owner_test")
	if err != nil {
		t.Fatalf("CreateInvite failed: %v", err)
	}
	if inv.Code == "" || inv.Role != RoleWorker || inv.Theme != "default" || inv.MaxUses != 1 {
		t.Fatalf("Invalid invite fields: %+v", inv)
	}

	// Validate invite
	validInv, err := store.ValidateInvite(inv.Code)
	if err != nil {
		t.Fatalf("ValidateInvite failed: %v", err)
	}
	if validInv.Code != inv.Code {
		t.Fatalf("Expected code %s, got %s", inv.Code, validInv.Code)
	}

	// Use invite
	if err := store.UseInvite(inv.Code); err != nil {
		t.Fatalf("UseInvite failed: %v", err)
	}

	// After 1 use (max 1), should fail validation
	_, err = store.ValidateInvite(inv.Code)
	if err == nil {
		t.Fatalf("Expected validation error for exhausted invite, got nil")
	}

	// List invites
	list := store.ListInvites()
	if len(list) != 1 {
		t.Fatalf("Expected 1 invite in list, got %d", len(list))
	}

	// Delete invite
	if err := store.DeleteInvite(inv.Code); err != nil {
		t.Fatalf("DeleteInvite failed: %v", err)
	}
	if len(store.ListInvites()) != 0 {
		t.Fatalf("Expected 0 invites after delete")
	}
}

func TestInviteExpiration(t *testing.T) {
	testFile := "data/test_invites_exp.json"
	defer os.Remove(testFile)

	store := NewInviteStore(testFile)
	inv, err := store.CreateInvite(RoleVbiver, "skeet", "Expired invite", 10, 1, "owner_test")
	if err != nil {
		t.Fatalf("CreateInvite failed: %v", err)
	}

	// Manually set past expiration
	store.mu.Lock()
	inv.ExpiresAt = time.Now().Unix() - 100
	store.mu.Unlock()

	_, err = store.ValidateInvite(inv.Code)
	if err == nil {
		t.Fatalf("Expected error for expired invite, got nil")
	}
}
