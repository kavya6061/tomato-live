$ErrorActionPreference = "Stop"
$base = "http://localhost:8080"
function Post($path, $body, $token, $extra = @{}) {
    $h = @{} + $extra
    if ($token) { $h["Authorization"] = "Bearer $token" }
    Invoke-RestMethod -Method Post -Uri "$base$path" -Headers $h -ContentType "application/json" -Body ($body | ConvertTo-Json -Depth 5)
}

$a = Post "/api/eval/actors" @{riders=1; restaurants=1; customers=1; near=@{lat=13.10; lng=77.40}}
$rider = $a.riders[0]; $resto = $a.restaurants[0]; $cust = $a.customers[0]
Post "/api/riders/$($rider.id)/location" @{lat=13.11; lng=77.40} $rider.token | Out-Null
$order = Post "/api/orders" @{restaurantId=$resto.id; items=@(@{name="Pizza"; qty=1; price=200}); lat=13.12; lng=77.41} $cust.token @{"Idempotency-Key"=[guid]::NewGuid().ToString()}
$status = "/api/orders/$($order.id)/status"
docker compose exec -T db psql -U tomato -d tomato -c "UPDATE orders SET paid=true WHERE id=$($order.id)" | Out-Null
Post $status @{status="ACCEPTED"} $resto.token | Out-Null
Post $status @{status="READY"} $resto.token | Out-Null

Write-Host "Order $($order.id): subscribing to tracking"
$log = Join-Path $env:TEMP "track.txt"
$curl = Start-Process curl.exe -PassThru -NoNewWindow -RedirectStandardOutput $log -ArgumentList "-N -s --max-time 40 -H `"Authorization: Bearer $($cust.token)`" $base/api/orders/$($order.id)/track"

$offer = $null
for ($i = 0; $i -lt 20 -and -not $offer; $i++) {
    Start-Sleep -Milliseconds 500
    $res = Invoke-RestMethod -Uri "$base/api/riders/$($rider.id)/offers" -Headers @{Authorization="Bearer $($rider.token)"}
    $offer = @($res.offers) | Where-Object { $_.order_id -eq $order.id }
}
if (-not $offer) { throw "FAIL: no offer" }
Post "/api/riders/$($rider.id)/offers/$($offer.offer_id)/accept" @{} $rider.token | Out-Null
Start-Sleep 2
Post "/api/riders/$($rider.id)/location" @{lat=13.101; lng=77.40} $rider.token | Out-Null
Start-Sleep 2
Post $status @{status="PICKED_UP"} $rider.token | Out-Null
Post "/api/riders/$($rider.id)/location" @{lat=13.115; lng=77.405} $rider.token | Out-Null
Start-Sleep 2
Post $status @{status="DELIVERED"} $rider.token | Out-Null
$curl | Wait-Process -Timeout 45

$events = Get-Content $log | Where-Object { $_ -like "data:*" }
$events | ForEach-Object { Write-Host "   $_" }
if (($events -join "") -match "DELIVERED" -and ($events -join "") -match '"etaSeconds":\d') {
    Write-Host "PASS: live tracking works" -ForegroundColor Green
} else { throw "FAIL: expected ETA and DELIVERED events" }
