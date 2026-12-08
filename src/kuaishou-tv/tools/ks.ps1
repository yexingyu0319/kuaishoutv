param(
  [string]$Op = 'visionVideoDetail',
  [string]$PhotoId = '3xzibjusiv4d78w',
  [string]$Extra = ''
)
$ErrorActionPreference = 'Stop'
$UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36'
$DID = 'web_6f5d3301f3954132417de099a1039ac2'
$CK = "did=$DID; didv=1796625211765"

$Q_DETAIL = @'
query visionVideoDetail($photoId: String, $type: String, $page: String, $webPageArea: String) {
  visionVideoDetail(photoId: $photoId, type: $type, page: $page, webPageArea: $webPageArea) {
    status
    type
    author { id name following headerUrl }
    photo {
      id duration caption likeCount viewCount realLikeCount coverUrl
      photoUrl photoH265Url timestamp
      manifest { adaptationSet { representation { url width height avgBitrate qualityLabel mimeType codecs } } }
    }
    tags { type name }
  }
}
'@

$Q_HOT = @'
query visionHotRank($page: String) {
  visionHotRank(page: $page) {
    result
    items { id name photoIds }
  }
}
'@

$Q_SEARCH = @'
query visionSearchPhoto($keyword: String, $pcursor: String, $page: String) {
  visionSearchPhoto(keyword: $keyword, pcursor: $pcursor, page: $page) {
    result
    pcursor
    feeds {
      type
      author { id name headerUrl }
      photo { id caption duration viewCount likeCount coverUrl photoUrl }
    }
  }
}
'@

$Q_COMMENT = @'
query commentListQuery($photoId: String, $pcursor: String) {
  visionCommentList(photoId: $photoId, pcursor: $pcursor) {
    commentCount
    pcursor
    rootComments {
      commentId authorId authorName content headurl timestamp likedCount
    }
  }
}
'@

switch ($Op) {
  'visionVideoDetail' {
    $query = $Q_DETAIL
    $vars = @{ photoId = $PhotoId; page = 'detail' }
  }
  'visionHotRank' {
    $query = $Q_HOT
    $vars = @{ page = 'home' }
  }
  'visionSearchPhoto' {
    $query = $Q_SEARCH
    $vars = @{ keyword = $Extra; pcursor = ''; page = 'search' }
  }
  'visionCommentList' {
    $query = $Q_COMMENT
    $vars = @{ photoId = $PhotoId; pcursor = '' }
  }
  default { throw "unknown op: $Op" }
}

$payload = @{ operationName = $Op; variables = $vars; query = $query } | ConvertTo-Json -Depth 12 -Compress
$bytes = [Text.Encoding]::UTF8.GetBytes($payload)

$h = @{
  'User-Agent'      = $UA
  'Cookie'          = $CK
  'Accept'          = '*/*'
  'Accept-Language' = 'zh-CN,zh;q=0.9'
  'Referer'         = "https://www.kuaishou.com/short-video/$PhotoId"
  'Origin'          = 'https://www.kuaishou.com'
}

$r = Invoke-WebRequest -Uri 'https://www.kuaishou.com/graphql' -Method POST -UseBasicParsing `
     -Headers $h -ContentType 'application/json; charset=utf-8' -Body $bytes -TimeoutSec 25

$r.RawContentStream.Position = 0
$sr = New-Object IO.StreamReader($r.RawContentStream, [Text.Encoding]::UTF8)
$raw = $sr.ReadToEnd()
$sr.Close()

$outDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$outFile = Join-Path $outDir "$Op.json"
[IO.File]::WriteAllText($outFile, $raw, [Text.Encoding]::UTF8)
Write-Output "SAVED: $outFile  ($($raw.Length) chars)  risk=$($r.Headers['Intercept-Result'])"
Write-Output $raw