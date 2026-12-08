param([int]$Sample = 6)
$ErrorActionPreference = 'Continue'
$dir = 'C:\Users\yexingyu\Documents\deepseek-harness\default-workspace\ks-probe'
$UA_M = 'Mozilla/5.0 (Linux; Android 12; SM-G975N) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36'
$ck = 'did=web_6f5d3301f3954132417de099a1039ac2; didv=1796625211765'

$hot = ([IO.File]::ReadAllText("$dir\visionHotRank.json", [Text.Encoding]::UTF8) | ConvertFrom-Json).data.visionHotRank.items
$picked = @()
foreach ($t in $hot) {
    if ($picked.Count -ge $Sample) { break }
    $firstId = $t.photoIds[0]
    if ($firstId) { $picked += [pscustomobject]@{ topic = $t.name; id = $firstId } }
}

function Extract-InitState([string]$html) {
    $at = $html.IndexOf('window.INIT_STATE')
    if ($at -lt 0) { return $null }
    $start = $html.IndexOf('{', $at)
    if ($start -lt 0) { return $null }
    $depth = 0; $inStr = $false; $esc = $false; $end = -1
    for ($p = $start; $p -lt $html.Length; $p++) {
        $ch = $html[$p]
        if ($inStr) {
            if ($esc) { $esc = $false }
            elseif ($ch -eq '\') { $esc = $true }
            elseif ($ch -eq '"') { $inStr = $false }
        } else {
            if ($ch -eq '"') { $inStr = $true }
            elseif ($ch -eq '{') { $depth++ }
            elseif ($ch -eq '}') { $depth--; if ($depth -eq 0) { $end = $p; break } }
        }
    }
    if ($end -lt 0) { return $null }
    try { return ($html.Substring($start, $end - $start + 1) | ConvertFrom-Json) } catch { return $null }
}

function Find-PhotoNode($node, $depth = 0) {
    if ($depth -gt 14 -or $null -eq $node) { return $null }
    if ($node -is [System.Management.Automation.PSCustomObject]) {
        $names = $node.PSObject.Properties.Name
        if ($names -contains 'mainMvUrls' -or ($names -contains 'manifest' -and $names -contains 'coverUrls')) { return $node }
        foreach ($p in $node.PSObject.Properties) {
            $r = Find-PhotoNode $p.Value ($depth + 1)
            if ($r) { return $r }
        }
    } elseif ($node -is [Array]) {
        foreach ($x in $node) { $r = Find-PhotoNode $x ($depth + 1); if ($r) { return $r } }
    }
    return $null
}

$ok = 0; $fail = 0; $rows = @()
foreach ($item in $picked) {
    $sw = [Diagnostics.Stopwatch]::StartNew()
    try {
        $u = "https://v.m.chenzhongtech.com/fw/photo/$($item.id)"
        $r = Invoke-WebRequest -Uri $u -UseBasicParsing -Headers @{
            'User-Agent' = $UA_M; 'Cookie' = $ck; 'Referer' = 'https://v.m.chenzhongtech.com/'
            'Accept' = 'text/html,application/xhtml+xml,*/*'; 'Accept-Language' = 'zh-CN,zh;q=0.9'
        } -TimeoutSec 25
        $r.RawContentStream.Position = 0
        $sr = New-Object IO.StreamReader($r.RawContentStream, [Text.Encoding]::UTF8)
        $html = $sr.ReadToEnd(); $sr.Close()
        $state = Extract-InitState $html
        $node = if ($state) { Find-PhotoNode $state } else { $null }
        $sw.Stop()
        if ($node) {
            $mp4 = $null
            if ($node.mainMvUrls -and @($node.mainMvUrls).Count -gt 0) { $mp4 = $node.mainMvUrls[0].url }
            if (-not $mp4 -and $node.manifest.adaptationSet) { $mp4 = $node.manifest.adaptationSet[0].representation[0].url }
            if ($mp4) {
                $ok++
                $rows += [pscustomobject]@{ id = $item.id; ok = $true; ms = $sw.ElapsedMilliseconds; dur = $node.duration; q = @($node.manifest.adaptationSet[0].representation).Count; url = $mp4 }
            } else {
                $fail++; $rows += [pscustomobject]@{ id = $item.id; ok = $false; ms = $sw.ElapsedMilliseconds; note = 'no_mp4' }
            }
        } else {
            $fail++
            $rows += [pscustomobject]@{ id = $item.id; ok = $false; ms = $sw.ElapsedMilliseconds; note = "no_node html=$($html.Length)" }
        }
    } catch {
        $sw.Stop(); $fail++
        $rows += [pscustomobject]@{ id = $item.id; ok = $false; ms = $sw.ElapsedMilliseconds; note = 'exception' }
    }
    Start-Sleep -Milliseconds 700
}

Write-Output "=== PARSE RESULT ok=$ok fail=$fail ==="
$rows | ForEach-Object {
    if ($_.ok) { Write-Output ("  OK   {0}  {1,5}ms  dur={2}  qualities={3}" -f $_.id, $_.ms, $_.dur, $_.q) }
    else { Write-Output ("  FAIL {0}  {1,5}ms  {2}" -f $_.id, $_.ms, $_.note) }
}

$first = ($rows | Where-Object { $_.ok } | Select-Object -First 1)
if ($first) {
    Write-Output ""
    Write-Output "=== STREAM CHECK (first 128KB) id=$($first.id) ==="
    $tmp = "$dir\sample.mp4"
    if (Test-Path $tmp) { Remove-Item $tmp -Force }
    & curl.exe -s -L -r 0-131071 -A $UA_M -e 'https://v.m.chenzhongtech.com/' -o $tmp $first.url
    if (Test-Path $tmp) {
        $fi = Get-Item $tmp
        $bytes = [IO.File]::ReadAllBytes($tmp)
        $ascii = [Text.Encoding]::ASCII.GetString($bytes)
        $brands = @()
        foreach ($m in [regex]::Matches($ascii, '(ftyp|isom|mp42|mp41|avc1|iso2|dash)')) { $brands += $m.Value }
        Write-Output ("  bytes      : {0}" -f $fi.Length)
        Write-Output ("  markers    : {0}" -f (($brands | Sort-Object -Unique) -join ','))
        Write-Output ("  is_valid   : {0}" -f ($ascii.Contains('ftyp')))
        Copy-Item $tmp "$dir\verified_sample.mp4" -Force
    } else {
        Write-Output "  curl produced no file"
    }
}