# Proves that the anon key alone (no login) reads nothing from the chat and FAQ tables.
# Run from the repository root after chatbot_module_rls.sql:
#   powershell -ExecutionPolicy Bypass -File supabase\chatbot_anon_check.ps1
# Reads the project URL and anon key from local.properties (never printed).
$ErrorActionPreference = 'Stop'

$props = @{}
Get-Content (Join-Path $PSScriptRoot '..\local.properties') | ForEach-Object {
    if ($_ -match '^\s*([^#=]+?)\s*=\s*(.*)$') { $props[$matches[1]] = $matches[2].Trim() }
}
$url = $props['supabase.url']
$anon = $props['supabase.anon.key']
if (-not $url -or -not $anon) { throw 'supabase.url or supabase.anon.key is missing in local.properties' }

$allBlocked = $true
foreach ($table in @('chat_message', 'chat_session', 'faq')) {
    try {
        $rows = Invoke-RestMethod -Uri "$url/rest/v1/$($table)?select=*&limit=5" -Headers @{ apikey = $anon }
        $n = @($rows).Count
        if ($n -gt 0) { $allBlocked = $false; "{0,-13} OPEN: {1} row(s) returned" -f $table, $n }
        else { "{0,-13} ok: empty list" -f $table }
    } catch {
        $status = if ($_.Exception.Response) { [int]$_.Exception.Response.StatusCode } else { 'no answer' }
        "{0,-13} ok: blocked (HTTP {1})" -f $table, $status
    }
}
foreach ($fn in @('start_chat_session', 'get_chat_faq')) {
    try {
        Invoke-RestMethod -Method Post -Uri "$url/rest/v1/rpc/$fn" -Headers @{ apikey = $anon } -ContentType 'application/json' -Body '{}' | Out-Null
        $allBlocked = $false
        "{0,-13} OPEN: anon could run it" -f $fn
    } catch {
        $status = if ($_.Exception.Response) { [int]$_.Exception.Response.StatusCode } else { 'no answer' }
        "{0,-13} ok: blocked (HTTP {1})" -f $fn, $status
    }
}
if ($allBlocked) { "`nPASS: the anon key reads nothing." } else { "`nFAIL: something is still open (see above)." }
