$ErrorActionPreference = "Stop"
$base = "http://localhost:8080"

function Post($path, $body, $token, $extra = @{}) {
    $h = @{} + $extra
    if ($token) { $h["Authorization"] = "Bearer $token" }
    Invoke-RestMethod -Method Post -Uri "$base$path" -Headers $h -ContentType "application/json" -Body ($body | ConvertTo-Json -Depth 5)
}

Write-Host "1. Creating test users"
$a = Post "/api/eval/actors" @{riders=2; restaurants=1; customers=1; near=@{lat=12.97; lng=77.59}; rider_capacity=2}
$customer = $a.customers[0]; $resto = $a.restaurants[0]

Write-Host "2. Sending rider locations"
foreach ($r in $a.riders) { Post "/api/riders/$($r.id)/location" @{lat=12.971; lng=77.59} $r.token | Out-Null }

Write-Host "3. Creating order"
$key = [guid]::NewGuid().ToString()
$body = @{restaurantId=$resto.id; items=@(@{name="Pizza"; qty=1; price=200}); lat=12.98; lng=77.60}
$order = Post "/api/orders" $body $customer.token @{"Idempotency-Key"=$key}
$again = Post "/api/orders" $body $customer.token @{"Idempotency-Key"=$key}
if ($order.id -ne $again.id) { throw "FAIL: duplicate order created" }
Write-Host "   Order $($order.id) created, duplicate blocked"

Write-Host "4. Marking paid (temporary, until payment webhook is built)"
docker compose exec -T db psql -U tomato -d tomato -c "UPDATE orders SET paid=true WHERE id=$($order.id)" | Out-Null

Write-Host "5. Restaurant: ACCEPTED, READY"
Post "/api/orders/$($order.id)/status" @{status="ACCEPTED"} $resto.token | Out-Null
Post "/api/orders/$($order.id)/status" @{status="READY"} $resto.token | Out-Null

Write-Host "6. Waiting for offer"
$rider = $null; $offer = $null
for ($i = 0; $i -lt 20 -and -not $offer; $i++) {
    Start-Sleep -Milliseconds 500
    foreach ($r in $a.riders) {
        $res = Invoke-RestMethod -Uri "$base/api/riders/$($r.id)/offers" -Headers @{Authorization="Bearer $($r.token)"}
        $match = @($res.offers) | Where-Object { $_.order_id -eq $order.id }
        if ($match) { $rider = $r; $offer = $match; break }
    }
}
if (-not $offer) { throw "FAIL: no offer received" }
Write-Host "   Rider $($rider.id) got offer $($offer.offer_id)"

Write-Host "7. Rider accepts, picks up, delivers"
Post "/api/riders/$($rider.id)/offers/$($offer.offer_id)/accept" @{} $rider.token | Out-Null
Post "/api/orders/$($order.id)/status" @{status="PICKED_UP"} $rider.token | Out-Null
$done = Post "/api/orders/$($order.id)/status" @{status="DELIVERED"} $rider.token

Write-Host "PASS: order $($done.id) is $($done.status), rider $($done.riderId)" -ForegroundColor Green
