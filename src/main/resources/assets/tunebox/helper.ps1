# Tunebox asks Windows which music is playing, and presses play, next and back.
# It uses the same thing as the media keys on a keyboard. It stops by itself when Minecraft is closed.
# Commands come in as lines of text, answers go out as lines of JSON.
$ErrorActionPreference = 'Stop'
$utf8 = New-Object System.Text.UTF8Encoding($false)
$out = New-Object System.IO.StreamWriter([Console]::OpenStandardOutput(), $utf8)
$out.AutoFlush = $true
$in = New-Object System.IO.StreamReader([Console]::OpenStandardInput(), $utf8)

function Send($data) { $out.WriteLine(($data | ConvertTo-Json -Compress)) }

try {
    Add-Type -AssemblyName System.Runtime.WindowsRuntime
    $managerType = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager, Windows.Media.Control, ContentType = WindowsRuntime]
    $propertiesType = [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties, Windows.Media.Control, ContentType = WindowsRuntime]
    $streamType = [Windows.Storage.Streams.IRandomAccessStreamWithContentType, Windows.Storage.Streams, ContentType = WindowsRuntime]
    $inputType = [Windows.Storage.Streams.IInputStream, Windows.Storage.Streams, ContentType = WindowsRuntime]
    $repeatType = [Windows.Media.MediaPlaybackAutoRepeatMode, Windows.Media, ContentType = WindowsRuntime]
    $asTask = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
        $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]
    $asStream = [System.IO.WindowsRuntimeStreamExtensions].GetMethod('AsStreamForRead', [Type[]]@($inputType))

    function Await($operation, $type) {
        $task = $asTask.MakeGenericMethod($type).Invoke($null, @($operation))
        if (-not $task.Wait(4000)) { throw 'Windows did not answer' }
        return $task.Result
    }

    $manager = Await ($managerType::RequestAsync()) $managerType
} catch {
    Send @{ type = 'error'; text = "$($_.Exception.Message)" }
    exit 1
}

# Brave first, then the Spotify app, then other browsers. What is playing right now counts more.
function Find-Session {
    $best = $null; $bestScore = -1
    foreach ($s in $manager.GetSessions()) {
        $id = "$($s.SourceAppUserModelId)".ToLower()
        $score = if ($id -match 'brave') { 10 } elseif ($id -match 'spotify') { 8 } elseif ($id -match 'chrome|msedge|firefox|opera|vivaldi') { 5 } else { 1 }
        try { if ("$($s.GetPlaybackInfo().PlaybackStatus)" -eq 'Playing') { $score += 6 } } catch { }
        if ($score -gt $bestScore) { $best = $s; $bestScore = $score }
    }
    return $best
}

function Invoke-Command2($session, $line) {
    if ($null -eq $session) { return }
    $word, $value = $line.Trim().Split(' ', 2)
    $operation = switch ($word) {
        'toggle' { $session.TryTogglePlayPauseAsync() }
        'pause' { $session.TryPauseAsync() }
        'next' { $session.TrySkipNextAsync() }
        'back' { $session.TrySkipPreviousAsync() }
        'seek' { $session.TryChangePlaybackPositionAsync([long]$value * 10000) }
        'shuffle' { $session.TryChangeShuffleActiveAsync($session.GetPlaybackInfo().IsShuffleActive -ne $true) }
        'repeat' {
            $now = "$($session.GetPlaybackInfo().AutoRepeatMode)"
            $next = if ($now -eq 'List') { 'Track' } elseif ($now -eq 'Track') { 'None' } else { 'List' }
            $session.TryChangeAutoRepeatModeAsync($repeatType::$next)
        }
    }
    if ($null -ne $operation) { [void](Await $operation ([bool])) }
}

$pending = $in.ReadLineAsync()
$song = ''; $songSince = [DateTime]::UtcNow; $coverTries = 0; $lastCover = ''
$nextLook = [DateTime]::MinValue
while ($true) {
    if ($pending.Wait(100)) {
        $line = $pending.Result
        if ($null -eq $line) { exit 0 } # Minecraft is closed
        $pending = $in.ReadLineAsync()
        try { Invoke-Command2 (Find-Session) $line } catch { Send @{ type = 'failed'; text = "$line" } }
        $nextLook = [DateTime]::UtcNow.AddMilliseconds(150)
        continue
    }
    if ([DateTime]::UtcNow -lt $nextLook) { continue }
    $nextLook = [DateTime]::UtcNow.AddMilliseconds(700)
    try {
        $session = Find-Session
        if ($null -eq $session) {
            $song = ''
            Send @{ type = 'nothing' }
            continue
        }
        $p = Await ($session.TryGetMediaPropertiesAsync()) $propertiesType
        $info = $session.GetPlaybackInfo()
        $time = $session.GetTimelineProperties()
        $playing = "$($info.PlaybackStatus)" -eq 'Playing'
        $position = $time.Position.TotalMilliseconds
        $age = ([DateTimeOffset]::UtcNow - $time.LastUpdatedTime).TotalMilliseconds
        if ($playing -and $age -gt 0 -and $age -lt 7200000) { $position += $age }
        $length = $time.EndTime.TotalMilliseconds
        if ($length -gt 0 -and $position -gt $length) { $position = $length }
        $key = "$($p.Title)|$($p.Artist)"
        if ($key -ne $song) { $song = $key; $songSince = [DateTime]::UtcNow; $coverTries = 0 }
        Send @{
            type = 'song'; title = "$($p.Title)"; artist = "$($p.Artist)"; album = "$($p.AlbumTitle)"; app = "$($session.SourceAppUserModelId)"
            playing = $playing; position = [long]$position; length = [long]$length
            canNext = [bool]$info.Controls.IsNextEnabled; canSeek = [bool]$info.Controls.IsPlaybackPositionEnabled; canShuffle = [bool]$info.Controls.IsShuffleEnabled; canRepeat = [bool]$info.Controls.IsRepeatEnabled
            shuffle = ($info.IsShuffleActive -eq $true); repeat = "$($info.AutoRepeatMode)"
        }
        # the picture sometimes comes a moment later than the name
        $wait = @(0, 1500, 4000)
        if ($coverTries -lt 3 -and ([DateTime]::UtcNow - $songSince).TotalMilliseconds -ge $wait[$coverTries]) {
            $coverTries++
            if ($null -ne $p.Thumbnail) {
                $source = Await ($p.Thumbnail.OpenReadAsync()) $streamType
                $reader = $asStream.Invoke($null, @($source))
                $memory = New-Object System.IO.MemoryStream
                $reader.CopyTo($memory)
                $reader.Dispose()
                if ($memory.Length -gt 0 -and $memory.Length -lt 5000000) {
                    $data = [Convert]::ToBase64String($memory.ToArray())
                    if ("$key$data" -ne $lastCover) {
                        $lastCover = "$key$data"
                        Send @{ type = 'cover'; song = $key; data = $data }
                    }
                }
            }
        }
    } catch {
        Send @{ type = 'failed'; text = "$($_.Exception.Message)" }
    }
}
