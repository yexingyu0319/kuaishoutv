param(
    [string]$Ranking = "$PSScriptRoot/../samples/graphql-visionHotRank-响应.json",
    [string]$BaseCatalog = "$PSScriptRoot/../src/kuaishou-tv/app/src/main/assets/tv-catalog-sample.json",
    [Parameter(Mandatory)][string]$Output,
    [ValidateRange(1, 100)][int]$Count = 24
)

$ErrorActionPreference = 'Stop'
$rankingData = Get-Content -LiteralPath $Ranking -Raw | ConvertFrom-Json -AsHashtable
$catalog = Get-Content -LiteralPath $BaseCatalog -Raw | ConvertFrom-Json -AsHashtable
$topics = @($rankingData.data.visionHotRank.items)
$longestTopic = ($topics | ForEach-Object { $_.photoIds.Count } | Measure-Object -Maximum).Maximum
$ids = @(
    for ($position = 0; $position -lt $longestTopic; $position++) {
        foreach ($topic in $topics) {
            if ($topic.photoIds.Count -gt $position) { $topic.photoIds[$position] }
        }
    }
) | Where-Object { $_ -cmatch '^3x[a-z0-9]{8,30}$' } | Select-Object -Unique -First $Count

$cards = $ids | ForEach-Object -ThrottleLimit 4 -Parallel {
    $shareId = $_
    try {
        $pageFile = New-TemporaryFile
        try {
            & curl.exe -fsSL --max-time 12 --max-filesize 2097152 -o $pageFile.FullName -- "https://v.m.chenzhongtech.com/fw/photo/$shareId" 2>$null
            if ($LASTEXITCODE -ne 0) { return }
            $html = Get-Content -LiteralPath $pageFile.FullName -Raw -Encoding utf8
        } finally {
            Remove-Item -LiteralPath $pageFile.FullName
        }
        $match = [regex]::Match($html, 'window\.INIT_STATE\s*=\s*(\{.*?\})\s*;?\s*</script>', 'Singleline')
        if (!$match.Success) { return }
        $state = $match.Groups[1].Value | ConvertFrom-Json -AsHashtable -Depth 100
        $photo = $state.Values | ForEach-Object { $_.photo } |
            Where-Object { $_.photoId -is [string] -and $_.mainMvUrls -and $_.caption } |
            Select-Object -First 1
        if (!$photo) { return }
        $streams = @(
            foreach ($route in $photo.mainMvUrls) {
                $url = $route.url -as [uri]
                if (!$url -or !$url.IsAbsoluteUri -or $url.Scheme -ne 'https' -or
                    $url.UserInfo -or $url.Host -notmatch '\.(kwimgs|kwaicdn)\.com$') { continue }
                $check = & curl.exe -sS --max-time 6 --max-filesize 2 --range 0-1 -o NUL -w '%{http_code} %{content_type}' -- $route.url 2>$null
                if ($LASTEXITCODE -eq 0 -and $check -match '^206 video/') { $route.url }
            }
        ) | Select-Object -Unique
        if (!$streams) { return }
        [ordered]@{
            shareId = $shareId
            id = "sample-$($photo.photoId)"
            title = $photo.caption
            durationMs = $photo.duration
            coverUrl = $photo.coverUrls[0].url
            streamUrls = @($streams)
        }
    } catch {
        Write-Warning "Could not read public work $shareId"
    }
}

$seen = [System.Collections.Generic.HashSet[string]]::new()
$cardsByShareId = @{}
foreach ($card in $cards) { $cardsByShareId[$card.shareId] = $card }
$catalog.recommended = @(
    foreach ($card in $catalog.recommended) {
        if ($card -and $seen.Add($card.id)) { $card }
    }
    foreach ($shareId in $ids) {
        $card = $cardsByShareId[$shareId]
        if ($card -and $seen.Add($card.id)) {
            $card.Remove('shareId')
            $card
        }
    }
)
$catalog | ConvertTo-Json -Depth 10 | Set-Content -LiteralPath $Output -Encoding utf8
"Checked $(@($ids).Count) public pages; wrote $($catalog.recommended.Count) cards."
