# Tries the deployed chat-intent Edge Function. Run from the repository root:
#   powershell -ExecutionPolicy Bypass -File supabase\functions\chat-intent\try-chat-intent.ps1
# Reads the project URL and anon key from local.properties (never printed).
# Asks for a TEST patient's email and password (typed hidden, never saved) to get a login token.
$ErrorActionPreference = 'Stop'

$props = @{}
Get-Content (Join-Path $PSScriptRoot '..\..\..\local.properties') | ForEach-Object {
    if ($_ -match '^\s*([^#=]+?)\s*=\s*(.*)$') { $props[$matches[1]] = $matches[2].Trim() }
}
$url = $props['supabase.url']
$anon = $props['supabase.anon.key']
if (-not $url -or -not $anon) { throw 'supabase.url or supabase.anon.key is missing in local.properties' }
$fn = "$url/functions/v1/chat-intent"

function Send-Chat($token, $text) {
    $body = @{ session_id = 1; text = $text } | ConvertTo-Json -Compress
    $shown = if ($text.Length -gt 34) { $text.Substring(0, 31) + '...' } else { $text }
    try {
        $r = Invoke-RestMethod -Method Post -Uri $fn -ContentType 'application/json' -Body $body `
            -Headers @{ apikey = $anon; Authorization = "Bearer $token" }
        $s = $r.slots
        '{0,-34} {1,-17} {2,5}  {3,-13} date={4} time={5} doctor={6} part={7} week={8} past={9}' -f `
            $shown, $r.intent, $r.confidence, $r.source, $s.date, $s.time, $s.doctor_name, $s.part_of_day, $s.week, $s.past_date
    } catch {
        $status = if ($_.Exception.Response) { [int]$_.Exception.Response.StatusCode } else { 'no answer' }
        '{0,-34} HTTP {1} {2}' -f $shown, $status, $_.ErrorDetails.Message
    }
}

Write-Host "`n1) No login, anon key only (must be HTTP 401):"
Send-Chat $anon 'hi'

Write-Host "`n2) Log in as a TEST patient"
$email = Read-Host 'Email'
$secure = Read-Host 'Password (hidden)' -AsSecureString
$bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
try { $plain = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr) } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
try {
    $login = Invoke-RestMethod -Method Post -Uri "$url/auth/v1/token?grant_type=password" -ContentType 'application/json' `
        -Headers @{ apikey = $anon } -Body (@{ email = $email; password = $plain } | ConvertTo-Json -Compress)
} catch {
    throw 'Login failed. Check the email and password.'
} finally {
    $plain = $null
}
$token = $login.access_token

Write-Host "`n3) Sample messages:"
foreach ($t in @(
        'hi', 'assalamualaikum', 'klinik buka pukul brp', 'macam mana nak check in',
        'nak cancel appt esok', 'book doctor lusa pukul 3 petang', 'bila appointment saya',
        'saya demam dan batuk', 'asdkjh qwe', 'isnin depan 10 pagi', 'sabtu depan 3pm', '1/12')) {
    Send-Chat $token $t
}

Write-Host "`n4) Empty and too long (must be HTTP 400):"
Send-Chat $token ' '
Send-Chat $token ('a' * 301)

Write-Host "`n5) Type your own messages (press Enter on an empty line to stop):"
while ($true) {
    $t = Read-Host '>'
    if (-not $t) { break }
    Send-Chat $token $t
}
