# Windows end-to-end checks; CI runs them on windows-latest with Windows
# PowerShell 5.1. The clojure.test suite (bb test) covers macOS and Linux.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$repo = Split-Path -Parent $PSScriptRoot
$work = Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid())
New-Item -ItemType Directory $work | Out-Null
$env:BBSUB_CACHE = Join-Path $work 'cache'
$script:failures = 0

function Check($name, $cond, $detail) {
  if ($cond) { Write-Host "ok   $name" }
  else { Write-Host "FAIL $name"; if ($detail) { Write-Host "     $detail" }; $script:failures++ }
}
# run a command, capturing stdout+stderr and the exit code
function Run([string]$exe, [string[]]$argv = @()) {
  $ErrorActionPreference = 'Continue'
  $out = & $exe @argv 2>&1 | ForEach-Object { "$_" } | Out-String
  [pscustomobject]@{ Out = $out.Trim(); Exit = $LASTEXITCODE }
}
function Write-File($path, $text) {
  New-Item -ItemType Directory -Force (Split-Path $path) | Out-Null
  [IO.File]::WriteAllText($path, $text)
}
function Commit($dir) {
  git -C $dir add -A
  git -C $dir -c user.email=t@t -c user.name=t commit -qm init
}

$bbsub = Join-Path $repo 'bin\bbsub.cmd'

# --- the launcher on a machine without bb
Check 'no bb on PATH' (-not (Get-Command bb -ErrorAction SilentlyContinue))
$r = Run $bbsub
Check 'bbsub.cmd fetches bb and lists commands' ($r.Exit -eq 0 -and $r.Out -match 'Usage: bbsub <command>' -and $r.Out -match 'fetching babashka') $r.Out
Check 'bb is cached' (Get-ChildItem -Recurse -Filter bb.exe $env:BBSUB_CACHE)
$r = Run $bbsub @('example', 'greet', 'Win', '--shout')
Check 'a .clj command with flags' ($r.Out -eq 'HELLO, WIN!') $r.Out

# --- a new tool, on this checkout's framework
$r = Run $bbsub @('init', 'ops', (Join-Path $work 'ops'))
Check 'init' ($r.Exit -eq 0) $r.Out
$env:BBSUB_LIB = Join-Path $repo 'lib'
$ops = Join-Path $work 'ops\bin\ops.cmd'
Check 'init wrote bin\ops.cmd' (Test-Path $ops)
$r = Run $ops @('new', 'deploy')
$r = Run $ops @('deploy', 'prod', '--dry-run')
Check 'new + run' ($r.Out -eq 'deploy [prod] {:dry-run true}') $r.Out
Write-File (Join-Path $work 'ops\bb.edn') '{:tasks {hi {:doc "Say hi" :task (println "hi from task" *command-line-args*)}}}'
$r = Run $ops @('hi', 'x')
Check 'a bb task' ($r.Out -eq 'hi from task (x)') $r.Out
Write-File (Join-Path $work 'ops\script\hello.cmd') "@echo off`r`nrem Summary: Hello from cmd`r`necho hello from cmd %1`r`n"
$r = Run $ops @('hello', 'x')
Check 'a .cmd command' ($r.Out -eq 'hello from cmd x') $r.Out
Write-File (Join-Path $work 'ops\script\pshello.ps1') "# Summary: Hello from PowerShell`nWrite-Output ""ps `$args"""
$r = Run $ops @('pshello', 'a', 'b')
Check 'a .ps1 command' ($r.Out -eq 'ps a b') $r.Out
Write-File (Join-Path $work 'ops\script\shy') "#!/bin/sh`n# Summary: A sh script`necho shebang `$1`n"
$r = Run $ops @('shy', 'z')
Check 'a #! script runs with bash' ($r.Out -eq 'shebang z') $r.Out
Write-File (Join-Path $work 'ops\script\notes.txt') 'not a command'
$r = Run $ops
Check 'listing' ($r.Out -match 'deploy' -and $r.Out -match 'hello' -and $r.Out -match 'pshello' -and $r.Out -match 'Tasks' -and $r.Out -notmatch 'notes') $r.Out
$r = Run $ops @('help', 'deploy')
Check 'help' ($r.Out -match 'Usage: ops deploy') $r.Out
$r = Run $ops @('nope')
Check 'unknown command exits 1' ($r.Exit -eq 1 -and $r.Out -match 'no such command') $r.Out
$r = Run $ops @('_completions')
Check '_completions' ($r.Out -match 'deploy' -and $r.Out -match 'hi' -and $r.Out -match 'shy') $r.Out

# --- PowerShell tab completion
$r = Run $ops @('shell')
Check 'shell defaults to powershell on Windows' ($r.Out -match 'Register-ArgumentCompleter') $r.Out
& $ops shell powershell | Out-String | Invoke-Expression
$m = (TabExpansion2 -inputScript 'ops dep' -cursorColumn 7).CompletionMatches.CompletionText
Check 'TabExpansion2 completes a command' ($m -contains 'deploy') ($m -join ' ')
$m = (TabExpansion2 -inputScript 'ops help ' -cursorColumn 9).CompletionMatches.CompletionText
Check 'TabExpansion2 completes after help' ($m -contains 'pshello') ($m -join ' ')

# --- steps
Write-File (Join-Path $work 'ops\script\setup.clj') @'
(require '[bbsub.steps :as steps] '[babashka.fs :as fs] '[bbsub.core :as sub])
(def f (fs/path (sub/root) "made"))
(steps/run! [{:name "make a file" :done? #(fs/exists? f) :run! #(spit (str f) "x")}] *command-line-args*)
'@
$r = Run $ops @('setup')
Check 'steps run' ($r.Exit -eq 0 -and $r.Out -match 'All 1 steps done') $r.Out
$r = Run $ops @('setup')
Check 'steps are skipped the second time' (([regex]::Matches($r.Out, 'make a file')).Count -eq 1) $r.Out

$r = Run $ops @('setup', '--check')
Check 'steps --check exits 0 when done' ($r.Exit -eq 0 -and $r.Out -match 'Nothing to do') $r.Out

# --- the agent skill: a link, or a copy where links need extra rights
$r = Run $ops @('skill')
Check 'skill writes .agents/skills' ((Test-Path (Join-Path $work 'ops\.agents\skills\ops\SKILL.md')) -and $r.Exit -eq 0) $r.Out
Check 'and Claude Code finds it' (Test-Path (Join-Path $work 'ops\.claude\skills\ops\SKILL.md')) $r.Out
$r = Run $ops @('skill', '--remove')
Check 'skill --remove' (-not (Test-Path (Join-Path $work 'ops\.claude'))) $r.Out

# --- seed and app: mounts, call, clone on demand
$src = Join-Path $work 'src'; $ws = Join-Path $work 'ws'
Run $bbsub @('init', 'seed', (Join-Path $src 'seed')) | Out-Null
Run $bbsub @('init', 'app', (Join-Path $src 'app')) | Out-Null
$seedSrc = Join-Path $src 'seed\bin\seed.cmd'; $appSrc = Join-Path $src 'app\bin\app.cmd'
Run $seedSrc @('new', 'app', '--mount', (Join-Path $src 'app')) | Out-Null
Run $appSrc @('new', 'seed', '--mount', (Join-Path $src 'seed')) | Out-Null
$log = (Join-Path $work 'log').Replace('\', '/')
Write-File (Join-Path $src 'seed\script\setup.clj') "(spit `"$log`" `"seed setup\n`" :append true)`n"
Write-File (Join-Path $src 'app\script\setup.clj') "(require '[bbsub.core :as sub])`n(sub/call `"seed`" `"setup`")`n(spit `"$log`" `"app setup\n`" :append true)`n"
Commit (Join-Path $src 'seed'); Commit (Join-Path $src 'app')
git clone -q (Join-Path $src 'app') (Join-Path $ws 'app')
$r = Run (Join-Path $ws 'app\bin\app.cmd') @('setup')
Check 'app setup clones seed and calls seed setup' ($r.Exit -eq 0 -and (Test-Path (Join-Path $ws 'seed\bin\seed.cmd'))) $r.Out
Check 'in that order' ((Get-Content -Raw (Join-Path $work 'log')) -eq "seed setup`napp setup`n") (Get-Content -Raw (Join-Path $work 'log'))
$r = Run (Join-Path $ws 'seed\bin\seed.cmd') @('_completions', 'app')
Check 'completion through a mount' ($r.Out -match 'setup') $r.Out

# --- the generated install.ps1
Run $bbsub @('init', 'inst', (Join-Path $work 'inst'), '--repo', 'https://github.com/acme/inst') | Out-Null
Write-File (Join-Path $work 'inst\script\setup.clj') "(println `"inst setup ran`")`n"
Commit (Join-Path $work 'inst')
$env:INSTALL_REPO = Join-Path $work 'inst'
Push-Location $work
$out = & ([scriptblock]::Create((Get-Content -Raw (Join-Path $work 'inst\install.ps1')))) 'copy' 2>&1 | Out-String
Pop-Location
Remove-Item Env:INSTALL_REPO
Check 'install.ps1 clones and runs setup' ($out -match 'inst setup ran' -and (Test-Path (Join-Path $work 'copy\bin\inst.cmd'))) $out

# --- fetching a pinned release, without BBSUB_LIB
Remove-Item Env:BBSUB_LIB
$dist = Join-Path $work 'dist'
$env:BBSUB_LIB = Join-Path $repo 'lib'
$r = Run $bbsub @('release', '9.9.9', '--build-only', '--out', $dist)
Remove-Item Env:BBSUB_LIB
Check 'release --build-only' ($r.Exit -eq 0) $r.Out
$sum = (Get-Content -Raw (Join-Path $dist 'bbsub-9.9.9.tar.gz.sha256')).Trim()
$fetchy = Join-Path $work 'fetchy\bin'
New-Item -ItemType Directory -Force $fetchy | Out-Null
$pins = (Get-Content -Raw (Join-Path $repo 'bin\bbsub')) -replace '(?m)^BBSUB_VERSION=.*$', 'BBSUB_VERSION=9.9.9' -replace '(?m)^BBSUB_SHA256=.*$', "BBSUB_SHA256=$sum"
[IO.File]::WriteAllText((Join-Path $fetchy 'fetchy'), $pins.Replace("`r`n", "`n"))
Copy-Item (Join-Path $repo 'bin\bbsub.cmd') (Join-Path $fetchy 'fetchy.cmd')
$env:BBSUB_DIST = 'file:///' + $dist.Replace('\', '/')
$r = Run (Join-Path $fetchy 'fetchy.cmd')
Check 'a one-file tool fetches its pinned release' ($r.Exit -eq 0 -and $r.Out -match 'fetching bbsub 9.9.9' -and $r.Out -match 'Usage: fetchy') $r.Out
Check 'the release is cached' (Test-Path (Join-Path $env:BBSUB_CACHE 'bbsub-9.9.9\lib\bbsub\core.clj'))
$r = Run (Join-Path $fetchy 'fetchy.cmd') @('vendor')
Check 'vendor' ($r.Exit -eq 0 -and (Test-Path (Join-Path $work 'fetchy\lib\bbsub\boot.clj'))) $r.Out

Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
if ($script:failures) { Write-Host "`n$($script:failures) failed"; exit 1 }
Write-Host "`nall passed"
