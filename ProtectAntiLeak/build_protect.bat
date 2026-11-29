@echo off
setlocal EnableDelayedExpansion

:: ─────────────────────────────────────────────────────
::  build_protect.bat
::  Билдит loader + app (main) APK и накладывает защиту
::  через protect_apk.py на каждый из них.
::  Запускать из корня проекта MyApplication5:
::    prota\build_protect.bat
:: ─────────────────────────────────────────────────────

set "PROJECT_ROOT=%~dp0.."
set "PROTA_DIR=%~dp0"
set "PROTECT_SCRIPT=%PROTA_DIR%protect_apk.py"
set "KEYSTORE=%PROTA_DIR%debug.jks"

:: Папки с выходными APK от Gradle
set "LOADER_OUT=%PROJECT_ROOT%\app\build\outputs\apk\loader\release"
set "APP_OUT=%PROJECT_ROOT%\app\build\outputs\apk\app\release"

:: Папка куда складываем защищённые APK
set "PROTECTED_DIR=%PROTA_DIR%protected"
if not exist "%PROTECTED_DIR%" mkdir "%PROTECTED_DIR%"

echo.
echo ════════════════════════════════════════════════════
echo  STEP 1 — Gradle build (loaderRelease + appRelease)
echo ════════════════════════════════════════════════════
cd /d "%PROJECT_ROOT%"
:: Случайный пакет loader'а (10 символов, как team159.cc): задаётся на уровне
:: Gradle (-PLOADER_PKG → applicationId), main зашьёт его как цель broadcast'а
:: на выключение VPN (BuildConfig.LOADER_PACKAGE). Бинарный рейм НЕ делаем:
:: он ломал компоненты (манифест переименовывался, классы в DEX — нет).
if not defined LOADER_PKG (
    set "ALPHA=abcdefghijklmnopqrstuvwxyz"
    set "L="
    for /l %%I in (1,1,8) do (
        set /a "IDX=!RANDOM! %% 26"
        for %%A in (!IDX!) do set "L=!L!!ALPHA:~%%A,1!"
    )
    set "LOADER_PKG=!L:~0,1!.!L:~1,2!.!L:~3,5!"
)
:: Страховка: если генерация не сработала — пакет по умолчанию.
if not defined LOADER_PKG set "LOADER_PKG=team159.cc"
if "!LOADER_PKG!"=="" set "LOADER_PKG=team159.cc"
echo [INFO] Loader package: !LOADER_PKG!
set "GRADLE_ARGS=assembleLoaderRelease assembleAppRelease --no-daemon --no-configuration-cache"
if defined SERVER_URL set "GRADLE_ARGS=!GRADLE_ARGS! -PSERVER_URL=!SERVER_URL!"
if defined APP_NAME set "GRADLE_ARGS=!GRADLE_ARGS! -PAPP_NAME=!APP_NAME!"
set "GRADLE_ARGS=!GRADLE_ARGS! -PLOADER_PKG=!LOADER_PKG!"
call gradlew.bat !GRADLE_ARGS!
if errorlevel 1 (
    echo [ERROR] Gradle build failed.
    exit /b 1
)

:: ── Найти свежий loader APK ──────────────────────────
set "LOADER_APK="
for /f "delims=" %%F in ('dir /b /o-d /a-d "%LOADER_OUT%\*.apk" 2^>nul') do (
    if not defined LOADER_APK set "LOADER_APK=%LOADER_OUT%\%%F"
)
if not defined LOADER_APK (
    echo [ERROR] Loader APK not found in %LOADER_OUT%
    exit /b 1
)
echo [INFO] Loader APK: %LOADER_APK%

:: ── Найти свежий app (main) APK ──────────────────────
set "APP_APK="
for /f "delims=" %%F in ('dir /b /o-d /a-d "%APP_OUT%\*.apk" 2^>nul') do (
    if not defined APP_APK set "APP_APK=%APP_OUT%\%%F"
)
if not defined APP_APK (
    echo [ERROR] App APK not found in %APP_OUT%
    exit /b 1
)
echo [INFO] App APK: %APP_APK%

echo.
echo ════════════════════════════════════════════════════
echo  STEP 2 — Защита loader APK
echo ════════════════════════════════════════════════════
set "PROTECTED_LOADER=%PROTECTED_DIR%\loader.apk"
set /a RW_LOADER=%RANDOM% * 32
python "%PROTECT_SCRIPT%" ^
    -i "%LOADER_APK%" ^
    -o "%PROTECTED_LOADER%" ^
    --keystore "%KEYSTORE%" ^
    --keep-package ^
    --no-reference ^
    --dex-debug ^
    --max-random-weight %RW_LOADER%
if errorlevel 1 (
    echo [ERROR] protect_apk.py failed on loader APK.
    exit /b 1
)
echo [OK] Protected loader: %PROTECTED_LOADER%

echo.
echo ════════════════════════════════════════════════════
echo  STEP 3 — Защита app (main) APK
echo ════════════════════════════════════════════════════
set "PROTECTED_APP=%PROTECTED_DIR%\main.apk"
set /a RW_MAIN=%RANDOM% * 32
python "%PROTECT_SCRIPT%" ^
    -i "%APP_APK%" ^
    -o "%PROTECTED_APP%" ^
    --keystore "%KEYSTORE%" ^
    --keep-package ^
    --no-reference ^
    --max-random-weight %RW_MAIN%
if errorlevel 1 (
    echo [ERROR] protect_apk.py failed on app APK.
    exit /b 1
)
echo [OK] Protected main: %PROTECTED_APP%

echo.
echo ════════════════════════════════════════════════════
echo  DONE
echo ════════════════════════════════════════════════════
echo  loader  → %PROTECTED_LOADER%
echo  main    → %PROTECTED_APP%
echo ════════════════════════════════════════════════════
endlocal
