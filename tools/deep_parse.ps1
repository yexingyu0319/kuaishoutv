param([string]$JsonFile)
$ErrorActionPreference='Stop'
$raw = [IO.File]::ReadAllText($JsonFile,[Text.Encoding]::UTF8)
$root = $raw | ConvertFrom-Json

$script:hits = @()
function DeepFind($node, $path, $depth){
  if($depth -gt 12 -or $null -eq $node){ return }
  if($node -is [System.Management.Automation.PSCustomObject]){
    foreach($p in $node.PSObject.Properties){
      $name = $p.Name
      if($name -eq 'mainMvUrls' -or $name -eq 'manifest' -or $name -eq 'coverUrls' -or $name -eq 'caption' -or $name -eq 'userName'){
        $script:hits += [pscustomobject]@{ key=$name; path=$path; type=$p.Value.GetType().Name }
      }
      $v = $p.Value
      if($v -is [System.Management.Automation.PSCustomObject] -or $v -is [Array]){
        DeepFind $v "$path/$name" ($depth+1)
      }
    }
  } elseif($node -is [Array]){
    for($i=0;$i -lt $node.Count -and $i -lt 30;$i++){ DeepFind $node[$i] "$path[$i]" ($depth+1) }
  }
}
DeepFind $root '' 0

Write-Output "=== deep-find hits ==="
$script:hits | Group-Object key | ForEach-Object { Write-Output ("  {0} x{1}" -f $_.Name, $_.Count) }
$script:hits | Select-Object -First 8 | ForEach-Object { Write-Output ("   - {0} @ {1}" -f $_.key, $_.path) }

function GetByPath($node, $segments){
  $cur = $node
  foreach($s in $segments){
    if($cur -is [Array]){ $cur = $cur[[int]$s] }
    elseif($cur.PSObject.Properties.Name -contains $s){ $cur = $cur.$s }
    else { return $null }
  }
  return $cur
}

$target = $script:hits | Where-Object { $_.key -eq 'mainMvUrls' } | Select-Object -First 1
if($target){
  Write-Output "`n=== resolved photo object (holds mainMvUrls) ==="
  $segs = $target.path -split '/' | Where-Object { $_ -ne '' }
  $obj = $root
  foreach($s in $segs){
    if($s -match '^(.+)\[(\d+)\]$'){
      $obj = $obj.($Matches[1]); $obj = $obj[[int]$Matches[2]]
    } else { $obj = $obj.$s }
  }
  Write-Output "  userName     : $($obj.userName)"
  Write-Output "  caption      : $($obj.caption)"
  Write-Output "  duration(ms) : $($obj.duration)"
  Write-Output "  likeCount    : $($obj.likeCount)"
  Write-Output "  viewCount    : $($obj.viewCount)"
  Write-Output "  photoId      : $($obj.id)"
  Write-Output "  cover        : $($obj.coverUrls[0].url)"
  Write-Output "  --- mainMvUrls (no watermark) ---"
  $obj.mainMvUrls | ForEach-Object { Write-Output "    [$($_.cdn)] $($_.url)" }
  Write-Output "  --- manifest representations ---"
  foreach($as in $obj.manifest.adaptationSet){
    foreach($rep in $as.representation){
      Write-Output ("    [{0}] {1}x{2} codec={3} br={4} size={5}`n        {6}" -f $rep.qualityLabel,$rep.width,$rep.height,$rep.videoCodec,$rep.avgBitrate,$rep.fileSize,$rep.url)
    }
  }
} else { Write-Output "mainMvUrls NOT FOUND" }