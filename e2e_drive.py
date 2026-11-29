import re
import subprocess
import sys
import time

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

ADB = r"C:\Users\fre1zik\AppData\Local\Android\Sdk\platform-tools\adb.exe"


def sh(*args, timeout=30):
    return subprocess.run([ADB, *args], capture_output=True, timeout=timeout).stdout.decode("utf-8", "replace")


def dump():
    sh("shell", "uiautomator", "dump")
    return sh("shell", "cat", "/sdcard/window_dump.xml")


def texts(xml):
    return sorted({t for t in re.findall(r'text="([^"]*)"', xml) if t})


def show(tag, xml):
    print(f"--- {tag} ---")
    for t in texts(xml):
        print("   ", t)


def tap_text(xml, *needles):
    nodes = []
    for m in re.finditer(r'<node[^>]*/?>', xml):
        node = m.group(0)
        t = re.search(r'text="([^"]*)"', node)
        text = t.group(1) if t else ""
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
        if text and b:
            nodes.append((text, b))
    for exact in (True, False):
        for text, b in nodes:
            hit = any(text.lower() == n.lower() for n in needles) if exact else any(n.lower() in text.lower() for n in needles)
            if hit:
                x = (int(b.group(1)) + int(b.group(3))) // 2
                y = (int(b.group(2)) + int(b.group(4))) // 2
                print(f">>> tap '{text}' at {x},{y}")
                sh("shell", "input", "tap", str(x), str(y))
                return True
    print(f"!!! not found: {needles}")
    return False


def back():
    sh("shell", "input", "keyevent", "KEYCODE_BACK")


step = sys.argv[1]

if step == "show":
    show("screen", dump())

elif step == "grant_vpn":
    xml = dump()
    tap_text(xml, "Выдать")
    time.sleep(3)
    xml = dump()
    show("after Выдать (ожидаем VPN-диалог)", xml)
    tap_text(xml, "OK", "ОК")
    time.sleep(2)
    show("после OK", dump())

elif step == "grant_unknown":
    xml = dump()
    tap_text(xml, "Выдать")
    time.sleep(3)
    xml = dump()
    show("настройки", xml)
    tap_text(xml, "Allow from this source", "Разрешить из этого источника")
    time.sleep(2)
    back()
    time.sleep(2)
    show("после возврата", dump())

elif step == "grant_notif":
    xml = dump()
    tap_text(xml, "Выдать")
    time.sleep(3)
    xml = dump()
    show("диалог уведомлений", xml)
    tap_text(xml, "Allow", "Разрешить")
    time.sleep(2)
    show("после Allow", dump())

elif step == "download":
    xml = dump()
    tap_text(xml, "Скачать и установить")
    for i in range(60):
        time.sleep(1)
        xml = dump()
        ts = texts(xml)
        if any("установ" in t.lower() and "диалог" not in t.lower() for t in ts) or any(t in ("Install", "Установить") for t in ts):
            break
    show("после скачивания", xml)

elif step == "install":
    xml = dump()
    show("экран установки", xml)
    tap_text(xml, "Install", "Установить")
    for i in range(30):
        time.sleep(1)
        xml = dump()
        ts = texts(xml)
        if any("installed" in t.lower() or "установлено" in t.lower() for t in ts):
            break
    show("после установки", xml)
    tap_text(xml, "Open", "Открыть")
    time.sleep(4)
    show("main запущен", dump())

print("=== DONE", step)
