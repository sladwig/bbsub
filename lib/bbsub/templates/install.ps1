# Install {name} on Windows, then run its setup if it has one. Safe to run
# again: an existing checkout is updated, and setup skips the steps that
# are done. Needs git (https://git-scm.com/download/win).
#
#   irm {raw} | iex                                   # into .\{name}
#   & ([scriptblock]::Create((irm {raw}))) <dir>
#
# Private repo? With the GitHub CLI logged in (gh auth login):
#   gh api repos/{slug}/contents/install.ps1 -H 'Accept: application/vnd.github.raw' | iex
& {
  # No global 'Stop': git and the tool write progress to stderr, which Windows
  # PowerShell turns into errors when output is redirected. Exit codes are
  # checked instead.
  $ErrorActionPreference = 'Continue'   # also when the caller has 'Stop'
  $tool = '{name}'
  $repo = if ($env:INSTALL_REPO) { $env:INSTALL_REPO } else { '{repo}' }
  $dir  = if ($args.Count) { $args[0] } else { $tool }
  function Need($ok, $msg) { if (-not $ok) { throw "${tool}: $msg" } }

  Need (Get-Command git -ErrorAction SilentlyContinue) 'needs git: https://git-scm.com/download/win'
  $short  = $repo -match '^[\w.-]+/[\w.-]+$'
  $github = $short -or ($repo -match 'github\.com[:/]')
  $gh     = $false
  if ($github -and (Get-Command gh -ErrorAction SilentlyContinue)) { gh auth status *> $null; $gh = ($LASTEXITCODE -eq 0) }

  if (Test-Path (Join-Path $dir '.git')) {
    Write-Host "${tool}: updating $dir"
    git -C $dir pull --ff-only
    if ($LASTEXITCODE) { Write-Warning "${tool}: couldn't fast-forward $dir; using it as it is" }
  } elseif ($gh) {
    gh repo clone $repo $dir; Need ($LASTEXITCODE -eq 0) "couldn't clone $repo"
  } else {
    $url = if ($short) { "https://github.com/$repo" } else { $repo }
    git clone $url $dir; Need ($LASTEXITCODE -eq 0) "couldn't clone $url"
  }

  $bin = Join-Path (Resolve-Path $dir -ErrorAction Stop).Path "bin\$tool.cmd"
  & $bin help setup *> $null
  if ($LASTEXITCODE -eq 0) {
    & $bin setup
    Need ($LASTEXITCODE -eq 0) "setup stopped; run it again with: $bin setup"
  }
  Write-Host "`n$tool is ready. For PATH and tab completion, add this to your `$PROFILE:"
  Write-Host "  & '$bin' shell powershell | Out-String | Invoke-Expression"
} @args
