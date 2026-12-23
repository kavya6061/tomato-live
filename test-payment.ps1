$ErrorActionPreference = "Stop"
$base = "http://localhost:8080"
$secret = "whsec_aiopen_r2_test"

function Post($path, $body, $headers) {
    Invoke-RestMethod -Method Post -Uri "$base$path" -Headers $headers -ContentType "application/json" -Body $body
}
function Sign($raw, $time, $key) {
    $h = New-Object System.Security.Cryptography.HMACSHA256
    $h.Key = [Text.Encoding]::UTF8.GetBytes($key)
    $hex = -join ($h.ComputeHash([Text.Encoding]::UTF8.GetBytes("$time.$raw")) | ForEach-Object { $_.ToString("x2") })
    "t=$time,v1=$hex"
}
function MustFail($name, $action) {
    $ok = $false
    try { & $action | Out-Null } catch { $ok = $true }
    if (-not $ok) { throw "FAIL: $name was accepted" }
    Write-Host "   $name rejected"
}

$a = Post "/api/eval/actors" '{"riders":0,"restaurants":1,"customers":1,"near":{"lat":12.97,"lng":77.59}}' @{}
$resto = @{Authorization="Bearer $($a.restaurants[0].token)"}
$cust = @{Authorization="Bearer $($a.customers[0].token)"; "Idempotency-Key"=[guid]::NewGuid().ToString()}
$order = Post "/api/orders" (@{restaurantId=$a.restaurants[0].id; items=@(@{name="Pizza"; qty=1; price=200}); lat=12.98; lng=77.6} | ConvertTo-Json -Depth 5) $cust
$status = "/api/orders/$($order.id)/status"
Write-Host "Order $($order.id) created"

MustFail "Accept before payment" { Post $status '{"status":"ACCEPTED"}' $resto }

$raw = "{`"id`":`"evt_$([guid]::NewGuid())`",`"type`":`"payment.succeeded`",`"data`":{`"order_id`":$($order.id),`"amount`":200}}"
$now = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
MustFail "Forged signature" { Post "/api/payments/webhook" $raw @{"X-Signature"=(Sign $raw $now "wrong")} }
MustFail "Old timestamp" { Post "/api/payments/webhook" $raw @{"X-Signature"=(Sign $raw ($now - 3600) $secret)} }

$good = @{"X-Signature"=(Sign $raw $now $secret)}
$first = Post "/api/payments/webhook" $raw $good
$second = Post "/api/payments/webhook" $raw $good
if ($first.status -ne "processed" -or $second.status -ne "duplicate") { throw "FAIL: replay handling" }
Write-Host "   Payment processed once, replay ignored"

Post $status '{"status":"ACCEPTED"}' $resto | Out-Null
Write-Host "PASS: payment webhook works" -ForegroundColor Green
