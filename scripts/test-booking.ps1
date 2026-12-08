[CmdletBinding()]
param(
    [string]$ParkingUrl = $(if ($env:PARKING_SERVICE_URL) {$env:PARKING_SERVICE_URL} else {'http://localhost:8081'}),
    [string]$BookingUrl = $(if ($env:BOOKING_SERVICE_URL) {$env:BOOKING_SERVICE_URL} else {'http://localhost:8082'}),
    [string]$FirstToken = $env:SMART_PARKING_TOKEN_A,
    [string]$SecondToken = $env:SMART_PARKING_TOKEN_B,
    [string]$AuthUrl = $(if ($env:AUTH_SERVICE_URL) {$env:AUTH_SERVICE_URL} else {'http://localhost:8083'}),
    [string]$PaymentUrl = $(if ($env:PAYMENT_SERVICE_URL) {$env:PAYMENT_SERVICE_URL} else {'http://localhost:8086'}),
    [switch]$CheckExpiry
)

$ErrorActionPreference = 'Stop'
if (-not $FirstToken -or -not $SecondToken) { throw 'Supply two current Auth Service tokens in SMART_PARKING_TOKEN_A and SMART_PARKING_TOKEN_B.' }
Add-Type -AssemblyName System.Net.Http
$client = New-Object Net.Http.HttpClient

function Start-Request($method, $url, $token, $body) {
    $message = [Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::new($method), $url)
    $message.Headers.Authorization = [Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer',$token)
    if ($null -ne $body) {
        $message.Content = [Net.Http.StringContent]::new(($body | ConvertTo-Json -Compress),[Text.Encoding]::UTF8,'application/json')
    }
    [pscustomobject]@{Request=$message; Task=$client.SendAsync($message)}
}

function Receive-Reply($pending) {
    try {
        $reply = $pending.Task.GetAwaiter().GetResult()
        $raw = $reply.Content.ReadAsStringAsync().GetAwaiter().GetResult()
        $data = if ($raw) { ConvertFrom-Json $raw }
        [pscustomobject]@{Code=[int]$reply.StatusCode; Data=$data}
    } finally {
        if ($reply) {$reply.Dispose()}
        $pending.Request.Dispose()
    }
}

function Call-Api($method, $url, $token, $body, $expected) {
    $reply = Receive-Reply (Start-Request $method $url $token $body)
    if ($reply.Code -ne $expected) {throw "Expected $expected for $method $url, got $($reply.Code)"}
    $reply.Data
}

function Draft($offset) {
    $from = $start.AddMinutes($offset)
    @{spaceId=$space.id; startAt=$from.ToString('o'); endAt=$from.AddMinutes(30).ToString('o')}
}

function Check-State($booking, $wanted) {
    if ($booking.status -ne $wanted -or $booking.amountCents -ne 200) {
        throw "Booking $($booking.id) expected $wanted at 200 cents, got $($booking.status) at $($booking.amountCents)"
    }
}

try {
    $first = Call-Api GET "$AuthUrl/api/auth/introspect" $FirstToken $null 200
    $second = Call-Api GET "$AuthUrl/api/auth/introspect" $SecondToken $null 200
    if (-not $first.active -or -not $second.active -or $first.userId -eq $second.userId) {throw 'Two distinct active accounts are required.'}
    $lots = Invoke-RestMethod "$ParkingUrl/api/parkings?q=Syntagma"
    $lot = $lots | Where-Object name -eq 'Syntagma' | Select-Object -First 1
    if (-not $lot.id) { throw 'Missing Syntagma in the catalog' }
    $spaces = Invoke-RestMethod "$ParkingUrl/api/parkings/$($lot.id)/spaces"
    $space = $spaces | Where-Object label -eq 'A-01' | Select-Object -First 1
    if (-not $space.id) { throw 'Missing A-01 in Syntagma' }
    $start = [DateTimeOffset]::UtcNow.AddMinutes((Get-Random -Minimum 10080 -Maximum 525600))
    $bookings = "$BookingUrl/api/bookings"
    $payments = "$PaymentUrl/api/payments"

    $a = Start-Request POST $bookings $FirstToken (Draft 0)
    $b = Start-Request POST $bookings $SecondToken (Draft 0)
    $ra = Receive-Reply $a
    $rb = Receive-Reply $b
    if ((@($ra.Code,$rb.Code | Sort-Object) -join ',') -ne '201,409') {throw "Concurrent hold responses: $($ra.Code), $($rb.Code)"}
    if ($ra.Code -eq 201) { $held=$ra.Data; $owner=$FirstToken; $other=$SecondToken }
    else { $held=$rb.Data; $owner=$SecondToken; $other=$FirstToken }
    Check-State $held 'PENDING_PAYMENT'
    $id = $held.id
    $null = Call-Api POST "$bookings/$id/pay" $other @{outcome='SUCCEEDED'} 404
    $null = Call-Api POST $payments $other @{bookingId=$id;outcome='SUCCEEDED'} 404
    Write-Output "201/409 | concurrent overlapping holds | $($lot.name) $($space.label) | booking $id"

    $a = Start-Request POST "$bookings/$id/pay" $owner @{outcome='SUCCEEDED'}
    $b = Start-Request POST "$bookings/$id/pay" $owner @{outcome='SUCCEEDED'}
    foreach ($pending in $a,$b) {
        $reply = Receive-Reply $pending
        if ($reply.Code -ne 200 -or $reply.Data.id -ne $id) {throw "Concurrent payment returned $($reply.Code)"}
        Check-State $reply.Data 'CONFIRMED'
    }
    $receipt = Call-Api GET "$payments/booking/$id" $owner $null 200
    $repeat = Call-Api POST $payments $owner @{bookingId=$id;outcome='FAILED'} 200
    if ($receipt.id -le 0 -or $repeat.id -ne $receipt.id -or $repeat.amountCents -ne 200 -or $repeat.outcome -ne 'SUCCEEDED') {throw 'Receipt changed on retry'}
    $null = Call-Api GET "$payments/$($receipt.id)" $other $null 404
    $null = Call-Api GET "$payments/booking/$id" $other $null 404
    Write-Output "CONFIRMED | two concurrent payments, one receipt $($receipt.id) | 200 EUR cents"

    $declined = Call-Api POST $bookings $other (Draft 30) 201
    Check-State (Call-Api POST "$bookings/$($declined.id)/pay" $other @{outcome='FAILED'} 200) 'REJECTED'
    $failed = Call-Api GET "$payments/booking/$($declined.id)" $other $null 200
    if ($failed.outcome -ne 'FAILED') {throw 'Missing failed receipt'}
    $cancelled = Call-Api POST $bookings $owner (Draft 30) 201
    Check-State (Call-Api POST "$bookings/$($cancelled.id)/cancel" $owner $null 200) 'CANCELLED'
    $replacement = Call-Api POST $bookings $other (Draft 30) 201
    Check-State (Call-Api POST "$bookings/$($replacement.id)/pay" $other @{outcome='SUCCEEDED'} 200) 'CONFIRMED'
    $mine = @(Call-Api GET $bookings $owner $null 200)
    $theirs = @(Call-Api GET $bookings $other $null 200)
    if ($mine.id -notcontains $id -or $mine.id -contains $replacement.id -or $theirs.id -contains $id -or $theirs.id -notcontains $replacement.id) {throw 'Booking ownership mismatch'}
    Write-Output 'REJECTED and CANCELLED | same interval reused and confirmed | private histories'

    if ($CheckExpiry) {
        $unpaid = Call-Api POST $bookings $owner (Draft 90) 201
        $late = Call-Api POST $bookings $owner (Draft 120) 201
        $record = Call-Api POST $payments $owner @{bookingId=$late.id;outcome='SUCCEEDED'} 201
        $deadline = [DateTimeOffset]::Parse($late.expiresAt)
        $ms = [int][Math]::Max(0,($deadline - [DateTimeOffset]::UtcNow).TotalMilliseconds + 200)
        Start-Sleep -Milliseconds $ms
        foreach ($hold in $unpaid,$late) {
            Check-State (Call-Api POST "$bookings/$($hold.id)/pay" $owner @{outcome='SUCCEEDED'} 200) 'EXPIRED'
        }
        $null = Call-Api POST $payments $owner @{bookingId=$unpaid.id;outcome='SUCCEEDED'} 409
        $replay = Call-Api POST $payments $owner @{bookingId=$late.id;outcome='FAILED'} 200
        if ($replay.id -ne $record.id -or $replay.outcome -ne 'SUCCEEDED') {throw 'Late replay changed the receipt'}
        $available = Call-Api POST $bookings $other (Draft 120) 201
        Check-State (Call-Api POST "$bookings/$($available.id)/cancel" $other $null 200) 'CANCELLED'
        Write-Output 'EXPIRED | unpaid hold and late confirmation | stable original receipt | space released'
    }
} finally { $client.Dispose() }
