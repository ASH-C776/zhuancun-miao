# 当 git over https 端点被网络阻断时，用 GitHub Git Data API 把本地某个 commit 的树推到指定分支
# 用法：pwsh -File tools\push_via_api.ps1 -Commit 7b6dcea -Branch dev -Parent e9c85c2
param(
    [Parameter(Mandatory = $true)][string]$Commit,
    [string]$Branch = "dev",
    [string]$Parent = ""
)

$ErrorActionPreference = "Stop"
$repo = "ASH-C776/zhuancun-miao"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root
$git = "D:\Program Files\Git\cmd\git.exe"

# 令牌：优先环境变量，其次 ~/.git-credentials
$token = $env:GITHUB_TOKEN
if (-not $token) {
    foreach ($line in Get-Content (Join-Path $env:USERPROFILE ".git-credentials")) {
        if ($line -match "^https://([^@]+)@github\.com$") {
            $cred = $matches[1]
            if ($cred -match "^ASH-C776:(.+)$") { $token = $matches[1]; break }
            if ($cred -match "^([^:]+):(.+)$") { $token = $matches[2] }
        }
    }
}
if (-not $token) { throw "找不到 GitHub 令牌" }

$headers = @{ Authorization = "token $token"; "User-Agent" = "zhuancun-miao-push"; Accept = "application/vnd.github+json" }
$api = "https://api.github.com/repos/$repo"

if (-not $Parent) { $Parent = (& $git rev-parse "$Commit^").Trim() }
$parentRemote = (Invoke-RestMethod -Method Get -Uri "$api/git/commits/$Parent" -Headers $headers -TimeoutSec 60).sha
$baseTree = (Invoke-RestMethod -Method Get -Uri "$api/git/commits/$parentRemote" -Headers $headers -TimeoutSec 60).tree.sha

# 变更清单：相对 parent 提交的本地差异
$diff = & $git diff --name-status $Parent $Commit
$entries = @()
foreach ($row in $diff) {
    $parts = $row -split "`t"
    $status = $parts[0]; $path = $parts[1]
    if ($status -eq "D") {
        $entries += @{ path = $path; mode = "100644"; type = "blob"; sha = $null }
        continue
    }
    $full = Join-Path $root $path
    $bytes = [System.IO.File]::ReadAllBytes($full)
    $b64 = [Convert]::ToBase64String($bytes)
    $blob = Invoke-RestMethod -Method Post -Uri "$api/git/blobs" -Headers $headers `
        -Body (@{ content = $b64; encoding = "base64" } | ConvertTo-Json -Compress) `
        -ContentType "application/json" -TimeoutSec 300
    $entries += @{ path = $path; mode = "100644"; type = "blob"; sha = $blob.sha }
    Write-Host "blob  $path  -> $($blob.sha.Substring(0,7))  ($($bytes.Length) 字节)"
}

$treeBody = @{ base_tree = $baseTree; tree = $entries } | ConvertTo-Json -Depth 6 -Compress
$tree = Invoke-RestMethod -Method Post -Uri "$api/git/trees" -Headers $headers -Body $treeBody -ContentType "application/json" -TimeoutSec 300

$msg = (((& $git log -1 --format=%B $Commit) -join "`n").Trim())
$commitBody = @{ message = $msg; tree = $tree.sha; parents = @($parentRemote) } | ConvertTo-Json -Depth 4
$newCommit = Invoke-RestMethod -Method Post -Uri "$api/git/commits" -Headers $headers -Body $commitBody -ContentType "application/json" -TimeoutSec 120

$refBody = @{ sha = $newCommit.sha; force = $false } | ConvertTo-Json
Invoke-RestMethod -Method Patch -Uri "$api/git/refs/heads/$Branch" -Headers $headers -Body $refBody -ContentType "application/json" -TimeoutSec 120 | Out-Null

Write-Host "已推送 $Branch -> $($newCommit.sha.Substring(0,7))（tree $($tree.sha.Substring(0,7))，$($entries.Count) 个文件）"
