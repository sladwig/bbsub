# Start a tool of your own with bbsub, on Windows:
#
#   & ([scriptblock]::Create((irm https://raw.githubusercontent.com/sladwig/bbsub/main/install.ps1))) <name> [dir]
#
# Without a name (irm ... | iex) it clones bbsub itself into .\bbsub to play
# with. Babashka is fetched on first run if it isn't installed.
& {
  # No global 'Stop': git writes progress to stderr, which Windows PowerShell
  # turns into errors when output is redirected. Exit codes are checked instead.
  $ErrorActionPreference = 'Continue'   # also when the caller has 'Stop'
  $ProgressPreference = 'SilentlyContinue'
  $repo = if ($env:BBSUB_REPO) { $env:BBSUB_REPO } else { 'https://github.com/sladwig/bbsub' }
  $ref  = if ($env:BBSUB_REF) { $env:BBSUB_REF } else { 'main' }

  function Fetch($into) {
    if (Get-Command git -ErrorAction SilentlyContinue) {
      git clone -q --depth 1 --branch $ref $repo $into
      if ($LASTEXITCODE) { throw "bbsub: couldn't clone $repo" }
    } else {
      $zip = "$into.zip"
      Invoke-WebRequest -UseBasicParsing "$repo/archive/refs/heads/$ref.zip" -OutFile $zip -ErrorAction Stop
      Expand-Archive $zip "$into.x" -ErrorAction Stop
      Move-Item (Get-ChildItem "$into.x")[0].FullName $into -ErrorAction Stop
      Remove-Item -Recurse -Force $zip, "$into.x"
    }
  }

  if (-not $args.Count) {
    if (Test-Path bbsub) { throw '.\bbsub already exists' }
    Fetch (Join-Path (Get-Location) 'bbsub')
    & .\bbsub\bin\bbsub.cmd
    return
  }
  $tmp = Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid())
  try {
    Fetch $tmp
    & (Join-Path $tmp 'bin\bbsub.cmd') init @args
    if ($LASTEXITCODE) { throw 'bbsub: init failed' }
  } finally { Remove-Item -Recurse -Force $tmp -ErrorAction SilentlyContinue }
} @args
