# 배포한 DataGate의 API 흐름을 처음부터 끝까지 한 번 시험한다 (NFR-09).
# 실행할 때마다 가짜 테넌트 2개(제공자·이용자)를 새로 만든다. 비밀번호는 무작위이고 화면에 출력하지 않는다.
# 사용: powershell -ExecutionPolicy Bypass -File scripts\smoke-test.ps1 -BaseUrl http://<공인IP>
param([Parameter(Mandatory = $true)][string]$BaseUrl)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http
$BaseUrl = $BaseUrl.TrimEnd('/')
$client = New-Object System.Net.Http.HttpClient
$client.Timeout = [TimeSpan]::FromSeconds(30)
$script:passed = 0
$script:failed = 0

function Invoke-Api([string]$Method, [string]$Path, $Body, [string]$Token, [string]$ApiKey, [string]$IdempotencyKey, $Content) {
    $req = New-Object System.Net.Http.HttpRequestMessage((New-Object System.Net.Http.HttpMethod($Method)), "$BaseUrl$Path")
    if ($Token) { [void]$req.Headers.TryAddWithoutValidation('Authorization', "Bearer $Token") }
    if ($ApiKey) { [void]$req.Headers.TryAddWithoutValidation('X-API-Key', $ApiKey) }
    if ($IdempotencyKey) { [void]$req.Headers.TryAddWithoutValidation('Idempotency-Key', $IdempotencyKey) }
    if ($Content) { $req.Content = $Content }
    elseif ($null -ne $Body) {
        $req.Content = New-Object System.Net.Http.StringContent(($Body | ConvertTo-Json -Compress), [Text.Encoding]::UTF8, 'application/json')
    }
    $res = $client.SendAsync($req).GetAwaiter().GetResult()
    $text = [Text.Encoding]::UTF8.GetString($res.Content.ReadAsByteArrayAsync().GetAwaiter().GetResult())
    $json = $null
    if ("$($res.Content.Headers.ContentType)" -like '*json*') { $json = $text | ConvertFrom-Json }
    $remaining = $null
    if ($res.Headers.Contains('X-RateLimit-Remaining')) { $remaining = @($res.Headers.GetValues('X-RateLimit-Remaining'))[0] }
    [pscustomobject]@{ Status = [int]$res.StatusCode; Json = $json; Text = $text; Remaining = $remaining }
}

# 결과를 기록한다. Required면 뒤 단계가 이 결과에 기대므로 실패할 때 멈춘다. 본문은 토큰·키가 섞일 수 있어 오류 code만 보여 준다
function Test-Step([string]$Name, [bool]$Ok, $Res, [switch]$Required) {
    if ($Ok) { $script:passed++; Write-Host "[성공] $Name" -ForegroundColor Green; return }
    $script:failed++
    $detail = ''
    if ($Res) { $detail = " (HTTP $($Res.Status) $($Res.Json.code))" }
    Write-Host "[실패] $Name$detail" -ForegroundColor Red
    if ($Required) { throw '앞 단계가 실패해서 멈춥니다.' }
}

function New-Password {
    $bytes = New-Object byte[] 24
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    $rng.GetBytes($bytes)
    $rng.Dispose()
    [Convert]::ToBase64String($bytes)
}

function New-Tenant([string]$Label, [string]$Code) {
    $email = "owner@$Code.example.com"
    $password = New-Password
    $r = Invoke-Api POST '/api/auth/signup' @{ tenantName = "smoke $Label"; tenantCode = $Code; email = $email; password = $password }
    Test-Step "회원가입: $Label ($Code)" ($r.Status -eq 201) $r -Required
    $r = Invoke-Api POST '/api/auth/login' @{ tenantCode = $Code; email = $email; password = $password }
    Test-Step "로그인: $Label" ($r.Status -eq 200 -and $r.Json.accessToken) $r -Required
    $r.Json.accessToken
}

try {
    $r = Invoke-Api GET '/actuator/health/readiness'
    Test-Step '앱 상태 UP' ($r.Status -eq 200 -and $r.Json.status -eq 'UP') $r -Required

    $run = Get-Date -Format 'MMddHHmmss'
    $provider = New-Tenant '제공자' "smoke-p-$run"
    $consumer = New-Tenant '이용자' "smoke-c-$run"

    $r = Invoke-Api GET '/api/datasets'
    Test-Step '토큰 없이 조회하면 401' ($r.Status -eq 401) $r

    # 데이터셋: 생성 → 업로드 → 공개
    $r = Invoke-Api POST '/api/datasets' @{ name = "smoke 역 목록 $run" } $provider
    Test-Step '데이터셋 생성' ($r.Status -eq 201) $r -Required
    $datasetId = $r.Json.datasetId

    $total = 250
    $lines = @('station_cd,station_nm,passenger')
    1..$total | ForEach-Object { $lines += ('S{0:d4},가짜역{0},{1}' -f $_, ($_ * 10)) }
    $form = New-Object System.Net.Http.MultipartFormDataContent
    $file = New-Object System.Net.Http.ByteArrayContent(, [Text.Encoding]::UTF8.GetBytes(($lines -join "`n") + "`n"))
    $file.Headers.ContentType = 'text/csv'
    $form.Add($file, 'file', 'stations.csv')
    $r = Invoke-Api POST "/api/datasets/$datasetId/upload" -Token $provider -Content $form
    Test-Step "CSV 업로드 ($total 행)" ($r.Status -eq 200 -and $r.Json.rowCount -eq $total) $r -Required

    $r = Invoke-Api GET "/api/datasets/$datasetId" -Token $consumer
    Test-Step '다른 테넌트가 관리 API로 보면 404 (테넌트 격리)' ($r.Status -eq 404) $r

    $r = Invoke-Api POST "/api/datasets/$datasetId/publish" -Token $provider
    Test-Step '데이터셋 공개' ($r.Status -eq 200 -and $r.Json.status -eq 'PUBLISHED') $r -Required

    # 신청 → 승인 → 키 발급
    $r = Invoke-Api POST "/api/catalog/datasets/$datasetId/applications" @{ reason = '배포 확인' } $consumer
    Test-Step '활용 신청' ($r.Status -eq 201) $r -Required
    $applicationId = $r.Json.applicationId

    $r = Invoke-Api POST "/api/applications/$applicationId/approve" -Token $consumer
    Test-Step '신청한 쪽이 스스로 승인하면 403' ($r.Status -eq 403) $r

    $r = Invoke-Api POST "/api/applications/$applicationId/approve" -Token $provider
    Test-Step '제공자가 승인' ($r.Status -eq 200 -and $r.Json.status -eq 'APPROVED') $r -Required

    $r = Invoke-Api POST "/api/applications/$applicationId/api-key" -Token $consumer
    Test-Step 'API 키 발급' ($r.Status -eq 201 -and $r.Json.apiKey) $r -Required
    $apiKey = $r.Json.apiKey

    # Open API 조회
    $rowsPath = "/open-api/v1/datasets/$datasetId/rows"
    $r = Invoke-Api GET $rowsPath
    Test-Step 'API 키 없이 조회하면 401' ($r.Status -eq 401) $r

    $seen = 0
    $pages = 0
    $cursor = $null
    $first = $null
    do {
        $path = "${rowsPath}?size=100"
        if ($cursor) { $path += '&cursor=' + [Uri]::EscapeDataString($cursor) }
        $r = Invoke-Api GET $path -ApiKey $apiKey
        if ($r.Status -ne 200) { break }
        if ($pages -eq 0) { $first = $r }
        $seen += @($r.Json.rows).Count
        $pages++
        $cursor = $r.Json.nextCursor
    } while ($r.Json.hasNext -and $pages -lt 10)
    Test-Step "행 조회와 커서 페이징 ($seen 행, $pages 페이지)" ($seen -eq $total -and $pages -eq 3) $r

    $r = Invoke-Api GET ("${rowsPath}?filter.station_nm=" + [Uri]::EscapeDataString('가짜역7')) -ApiKey $apiKey
    $rows = @($r.Json.rows)
    Test-Step '한글 값으로 필터 (1건)' ($r.Status -eq 200 -and $rows.Count -eq 1 -and $rows[0].values.station_cd -eq 'S0007') $r
    Test-Step "사용량 제한: 남은 횟수가 줄어듦 ($($first.Remaining) → $($r.Remaining))" `
        ($first.Remaining -and $r.Remaining -and [int]$r.Remaining -lt [int]$first.Remaining) $r

    # 비동기 다운로드
    $exportPath = "/open-api/v1/datasets/$datasetId/exports"
    $idem = [guid]::NewGuid().ToString()
    $r = Invoke-Api POST $exportPath @{ format = 'CSV' } -ApiKey $apiKey -IdempotencyKey $idem
    Test-Step '다운로드 요청 (202)' ($r.Status -eq 202) $r -Required
    $jobId = $r.Json.jobId

    $r = Invoke-Api POST $exportPath @{ format = 'CSV' } -ApiKey $apiKey -IdempotencyKey $idem
    Test-Step '같은 멱등키로 다시 요청하면 같은 작업' ($r.Json.jobId -eq $jobId) $r

    $deadline = (Get-Date).AddSeconds(60)
    do {
        Start-Sleep -Seconds 2
        $r = Invoke-Api GET "/open-api/v1/exports/$jobId" -ApiKey $apiKey
    } while ($r.Status -eq 200 -and $r.Json.status -notin 'COMPLETED', 'FAILED' -and (Get-Date) -lt $deadline)
    Test-Step "다운로드 파일 생성 ($($r.Json.status))" ($r.Json.status -eq 'COMPLETED') $r -Required

    $r = Invoke-Api GET "/open-api/v1/exports/$jobId/file" -ApiKey $apiKey
    $csvLines = @($r.Text -split "`r?`n" | Where-Object { $_ })
    Test-Step "파일 받기 (헤더 + $($csvLines.Count - 1) 행)" `
        ($r.Status -eq 200 -and $csvLines.Count -eq $total + 1 -and $r.Text.Contains('가짜역250')) $r

    # 정리: 키를 폐기하고 데이터셋을 내린다. 삭제 API가 없어 가짜 테넌트는 DB에 남는다
    $r = Invoke-Api POST "/api/applications/$applicationId/api-key/revoke" -Token $provider
    Test-Step 'API 키 폐기' ($r.Status -eq 200) $r
    $r = Invoke-Api GET $rowsPath -ApiKey $apiKey
    Test-Step '폐기한 키로 조회하면 401' ($r.Status -eq 401) $r
    $r = Invoke-Api POST "/api/datasets/$datasetId/deprecate" -Token $provider
    Test-Step '데이터셋 폐기 (카탈로그에서 내림)' ($r.Status -eq 200 -and $r.Json.status -eq 'DEPRECATED') $r
}
catch {
    if ($script:failed -eq 0) { $script:failed++ }
    Write-Host "중단: $($_.Exception.Message)" -ForegroundColor Red
}
finally {
    $client.Dispose()
}

Write-Host ''
Write-Host "결과: 성공 $script:passed, 실패 $script:failed"
if ($script:failed -gt 0) { exit 1 }
