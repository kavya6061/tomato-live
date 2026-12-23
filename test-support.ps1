param([string]$base = "https://tomato-live-0lck.onrender.com")
$ErrorActionPreference = "Stop"
function Post($path, $body, $token, $extra = @{}) {
    $h = @{} + $extra
    if ($token) { $h["Authorization"] = "Bearer $token" }
    Invoke-RestMethod -Method Post -Uri "$base$path" -Headers $h -ContentType "application/json" -Body ($body | ConvertTo-Json -Depth 5)
}
foreach ($u in @(@("cust","CUSTOMER"), @("resto","RESTAURANT"), @("rider","RIDER"))) {
    try { Post "/api/auth/signup" @{email="$($u[0])@test.com"; password="password123"; role=$u[1]} | Out-Null } catch {}
}
Write-Host "Test logins ready"

$a = Post "/api/eval/actors" @{riders=0; restaurants=1; customers=1; near=@{lat=12.97; lng=77.59}}
$cust = $a.customers[0].token
$order = Post "/api/orders" @{restaurantId=$a.restaurants[0].id; items=@(@{name="Pizza"; qty=1; price=200}); lat=12.98; lng=77.6} $cust @{"Idempotency-Key"=[guid]::NewGuid().ToString()}

$r1 = Post "/api/support/ask" @{orderId=$order.id; question="Where is my order?"} $cust
$r2 = Post "/api/support/ask" @{orderId=$order.id; question="Why is it late?"} $cust
foreach ($r in $r1, $r2) { Write-Host "  [$($r.router)] $($r.toolCalls): $($r.answer)" }
if ($r1.status -eq "PLACED" -and $r2.delayReason -eq "PAYMENT_PENDING") {
    Write-Host "PASS: AI support works on $base" -ForegroundColor Green
} else { throw "FAIL" }
