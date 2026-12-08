@echo off
rem bbsub launcher for Windows: https://github.com/sladwig/bbsub
rem
rem Works from cmd and PowerShell. The version pins live in bin\<tool>, the
rem sh launcher next to this file, so `<tool> upgrade` keeps both in step.
rem babashka and the framework are fetched once into %LOCALAPPDATA%\bbsub.
setlocal EnableExtensions DisableDelayedExpansion

set "tool=%~n0"
set "pins=%~dp0%~n0"
for %%I in ("%~dp0..") do set "root=%%~fI"
if not exist "%pins%" (
  echo %tool%: %pins% is missing; it holds the version pins 1>&2
  exit /b 1
)
for /f "usebackq tokens=1,* delims==" %%a in (`findstr /b /l "BBSUB_VERSION= BBSUB_SHA256= BBSUB_REPO= BB_VERSION= BB_MIN=" "%pins%"`) do (
  for /f "tokens=1" %%v in ("%%b ") do set "%%a=%%v"
)
if "%BBSUB_SHA256%"=="" set "BBSUB_SHA256="
if not defined BBSUB_CACHE set "BBSUB_CACHE=%LOCALAPPDATA%\bbsub"

rem babashka
if defined BBSUB_BB (
  set "bb=%BBSUB_BB%"
  goto have_bb
)
if defined BBSUB_PINNED goto pinned_bb
for /f "delims=" %%p in ('where bb.exe 2^>nul') do (
  set "bb=%%p"
  goto have_bb
)
:pinned_bb
set "bb=%BBSUB_CACHE%\bb-%BB_VERSION%\bb.exe"
if exist "%bb%" goto have_bb
echo %tool%: fetching babashka %BB_VERSION% (once) 1>&2
set "F_URL=https://github.com/babashka/babashka/releases/download/v%BB_VERSION%/babashka-%BB_VERSION%-windows-amd64.zip"
set "F_SHA="
set "F_TOOL=%tool%"
set "F_DEST=%BBSUB_CACHE%\bb-%BB_VERSION%"
call :fetch || exit /b 1
:have_bb

rem the framework
if defined BBSUB_LIB (
  set "lib=%BBSUB_LIB%"
  goto have_lib
)
if exist "%root%\lib\bbsub\boot.clj" (
  set "lib=%root%\lib"
  goto have_lib
)
set "lib=%BBSUB_CACHE%\bbsub-%BBSUB_VERSION%\lib"
if exist "%lib%\bbsub\boot.clj" goto have_lib
if not defined BBSUB_SHA256 (
  echo %tool%: no bbsub version pinned; run 'bbsub init' again or vendor lib\bbsub 1>&2
  exit /b 1
)
echo %tool%: fetching bbsub %BBSUB_VERSION% (once) 1>&2
set "F_URL=%BBSUB_REPO%/releases/download/v%BBSUB_VERSION%/bbsub-%BBSUB_VERSION%.tar.gz"
if defined BBSUB_DIST set "F_URL=%BBSUB_DIST%/bbsub-%BBSUB_VERSION%.tar.gz"
set "F_SHA=%BBSUB_SHA256%"
set "F_TOOL=%tool%"
set "F_DEST=%BBSUB_CACHE%\bbsub-%BBSUB_VERSION%"
call :fetch || exit /b 1
:have_lib

set "BBSUB_ROOT=%root%"
set "BBSUB_TOOL=%tool%"
set "BBSUB_SELF=%~f0"
set "BBSUB_MIN_BB=%BB_MIN%"
set "BBSUB_BB_BIN=%bb%"
if exist "%root%\bb.edn" (
  "%bb%" --config "%root%\bb.edn" "%lib%\bbsub\boot.clj" %*
) else (
  "%bb%" "%lib%\bbsub\boot.clj" %*
)
exit /b %ERRORLEVEL%

rem fetch: download F_URL, check it against F_SHA (or F_URL.sha256), unpack
rem (.zip or .tar.gz) into F_DEST
:fetch
powershell -NoProfile -ExecutionPolicy Bypass -Command "$ErrorActionPreference='Stop'; $ProgressPreference='SilentlyContinue'; [Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12; $t=Join-Path $env:TEMP ([guid]::NewGuid()); New-Item -ItemType Directory $t | Out-Null; try { $a=Join-Path $t ('archive'+[IO.Path]::GetExtension($env:F_URL)); Invoke-WebRequest -UseBasicParsing $env:F_URL -OutFile $a; $want=$env:F_SHA; if (-not $want) { Invoke-WebRequest -UseBasicParsing ($env:F_URL+'.sha256') -OutFile (Join-Path $t 'sum'); $want=(Get-Content -Raw (Join-Path $t 'sum')).Trim() }; if ((Get-FileHash $a -Algorithm SHA256).Hash.ToLower() -ne $want.Trim().ToLower()) { throw ('checksum mismatch for '+$env:F_URL) }; $o=Join-Path $t 'out'; New-Item -ItemType Directory $o | Out-Null; if ($env:F_URL.EndsWith('.zip')) { Expand-Archive $a $o } else { tar -xzf $a -C $o; if ($LASTEXITCODE) { throw 'tar failed' } }; New-Item -ItemType Directory -Force (Split-Path $env:F_DEST) | Out-Null; if (Test-Path $env:F_DEST) { Remove-Item -Recurse -Force $env:F_DEST }; Move-Item $o $env:F_DEST } catch { [Console]::Error.WriteLine($env:F_TOOL + ': ' + $_.Exception.Message); exit 1 } finally { Remove-Item -Recurse -Force $t -ErrorAction SilentlyContinue }"
exit /b %ERRORLEVEL%
