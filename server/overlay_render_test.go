package main

import (
	"image"
	"image/color"
	"image/png"
	"os"
	"path/filepath"
	"testing"
)

func TestPrepareOverlayGeneratesLegacyIcons(t *testing.T) {
	tmp := t.TempDir()

	// Тестовая аватарка 64x64.
	src := image.NewNRGBA(image.Rect(0, 0, 64, 64))
	for y := 0; y < 64; y++ {
		for x := 0; x < 64; x++ {
			src.Set(x, y, color.NRGBA{R: 0x12, G: 0x8C, B: 0x4E, A: 0xFF})
		}
	}
	avatar := filepath.Join(tmp, "avatar.png")
	f, err := os.Create(avatar)
	if err != nil {
		t.Fatal(err)
	}
	if err := png.Encode(f, src); err != nil {
		t.Fatal(err)
	}
	f.Close()

	b := &Builder{projectDir: tmp}
	j := &Job{ID: "test", AvatarPath: avatar}
	if err := b.prepareOverlay(j); err != nil {
		t.Fatalf("prepareOverlay: %v", err)
	}

	resDir := filepath.Join(tmp, "app", "src", "overlay", "res")
	checks := []string{
		"mipmap-nodpi/avatar.png",
		"mipmap-anydpi-v26/ic_launcher.xml",
		"mipmap-anydpi-v26/ic_launcher_round.xml",
		"values/colors.xml",
	}
	for _, d := range []string{"mipmap-mdpi", "mipmap-hdpi", "mipmap-xhdpi", "mipmap-xxhdpi", "mipmap-xxxhdpi"} {
		checks = append(checks, d+"/ic_launcher.png", d+"/ic_launcher_round.png")
	}
	for _, rel := range checks {
		p := filepath.Join(resDir, filepath.FromSlash(rel))
		if _, err := os.Stat(p); err != nil {
			t.Errorf("нет файла оверлея: %s", rel)
		}
	}

	// Размеры legacy-битмапов.
	want := map[string]int{
		"mipmap-mdpi": 48, "mipmap-hdpi": 72, "mipmap-xhdpi": 96,
		"mipmap-xxhdpi": 144, "mipmap-xxxhdpi": 192,
	}
	for dir, size := range want {
		p := filepath.Join(resDir, dir, "ic_launcher.png")
		f, err := os.Open(p)
		if err != nil {
			t.Fatal(err)
		}
		img, err := png.Decode(f)
		f.Close()
		if err != nil {
			t.Fatalf("%s: %v", dir, err)
		}
		if img.Bounds().Dx() != size {
			t.Errorf("%s: ширина %d, ожидалось %d", dir, img.Bounds().Dx(), size)
		}
	}
}
