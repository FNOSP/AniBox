@echo off
REM AniBox web packer (lc-2538): cmd launcher flashes away, then a local HTTP
REM server opens the browser with the packing page and live build log.
REM ASCII-only + CRLF per repo convention. Local build only, no upload.
REM start + -WindowStyle Hidden: the launcher cmd exits immediately (no lingering black box).
start "" pwsh -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "%~dp0tools\packager-web.ps1" %*
exit /b
