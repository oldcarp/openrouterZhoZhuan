[CmdletBinding()]
param(
    [string]$BaseUrl = "http://127.0.0.1:8080",
    [string]$ApiKey = $env:RELAY_SMOKE_API_KEY,
    [string]$Model = $env:RELAY_SMOKE_MODEL,
    [switch]$SkipRefresh,
    [int]$TimeoutSeconds = 300
)

$ErrorActionPreference = "Stop"
$base = $BaseUrl.TrimEnd("/")
if ([string]::IsNullOrWhiteSpace($ApiKey)) {
    throw "请通过 -ApiKey 或 RELAY_SMOKE_API_KEY 提供目标环境的 API Key。"
}

$headers = @{
    Authorization = "Bearer $ApiKey"
    Accept = "application/json"
}

function Invoke-JsonRequest {
    param(
        [string]$Method,
        [string]$Path,
        [object]$Body = $null,
        [hashtable]$ExtraHeaders = @{}
    )
    $requestHeaders = $headers.Clone()
    foreach ($key in $ExtraHeaders.Keys) { $requestHeaders[$key] = $ExtraHeaders[$key] }
    $arguments = @{
        Method = $Method
        Uri = $base + $Path
        Headers = $requestHeaders
        TimeoutSec = $TimeoutSeconds
        ErrorAction = "Stop"
    }
    if ($null -ne $Body) {
        $arguments.ContentType = "application/json"
        $arguments.Body = ($Body | ConvertTo-Json -Depth 8 -Compress)
    }
    return Invoke-RestMethod @arguments
}

$health = Invoke-RestMethod -Method Get -Uri ($base + "/healthz") -TimeoutSec 30
if ($health.status -ne "UP") { throw "健康检查失败: $($health | ConvertTo-Json -Compress)" }

$info = Invoke-RestMethod -Method Get -Uri ($base + "/actuator/info") -TimeoutSec 30
$version = [string]$info.build.version
if ([string]::IsNullOrWhiteSpace($version) -or $version.ToUpperInvariant().EndsWith("-SNAPSHOT")) {
    throw "运行版本不是可发布版本: $version"
}

if (-not $SkipRefresh) {
    $refresh = Invoke-JsonRequest -Method Post -Path "/v1/models/refresh"
    if ([int]$refresh.model_count -le 0) { throw "模型刷新返回空目录" }
}

$models = Invoke-JsonRequest -Method Get -Path "/v1/models/status"
$modelList = @($models)
if ($modelList.Count -eq 0) { throw "启用模型列表为空" }
$unavailable = @($modelList | Where-Object { -not $_.china_available })
if ($unavailable.Count -gt 0) {
    throw "启用列表仍包含中国区不可用模型: $((@($unavailable | ForEach-Object { $_.model_id })) -join ', ')"
}
# 默认使用 auto 走自动路由与失败切换链；也可通过 -Model / RELAY_SMOKE_MODEL 指定模型。
$selectedModel = if ([string]::IsNullOrWhiteSpace($Model)) { "auto" } else { $Model.Trim() }

$nonStreamBody = @{
    model = $selectedModel
    stream = $false
    max_tokens = 32
    messages = @(@{ role = "user"; content = "Reply with exactly OK." })
}
$nonStream = Invoke-JsonRequest -Method Post -Path "/v1/chat/completions" -Body $nonStreamBody
$content = [string]$nonStream.choices[0].message.content
if ([string]::IsNullOrWhiteSpace($content)) { throw "非流式聊天未返回正文" }
if ($null -eq $nonStream.x_relay -or $null -eq $nonStream.x_relay.quota_used -or $null -eq $nonStream.x_relay.quota_limit) {
    throw "非流式响应缺少 x_relay.quota_used/quota_limit"
}

$streamBody = @{
    model = $selectedModel
    stream = $true
    max_tokens = 32
    messages = @(@{ role = "user"; content = "Reply with exactly OK." })
}
Add-Type -AssemblyName System.Net.Http
$httpClient = New-Object System.Net.Http.HttpClient
$httpClient.Timeout = [TimeSpan]::FromSeconds($TimeoutSeconds)
try {
    $httpRequest = New-Object System.Net.Http.HttpRequestMessage(
        [System.Net.Http.HttpMethod]::Post, ($base + "/v1/chat/completions"))
    [void]$httpRequest.Headers.TryAddWithoutValidation("Authorization", "Bearer $ApiKey")
    [void]$httpRequest.Headers.TryAddWithoutValidation("Accept", "text/event-stream")
    $httpRequest.Content = New-Object System.Net.Http.StringContent(
        ($streamBody | ConvertTo-Json -Depth 8 -Compress))
    $httpRequest.Content.Headers.ContentType =
        [System.Net.Http.Headers.MediaTypeHeaderValue]::Parse("application/json")
    $httpResponse = $httpClient.SendAsync(
        $httpRequest, [System.Net.Http.HttpCompletionOption]::ResponseContentRead).GetAwaiter().GetResult()
    $streamText = $httpResponse.Content.ReadAsStringAsync().GetAwaiter().GetResult()
    if (-not $httpResponse.IsSuccessStatusCode) {
        throw "流式聊天失败: HTTP $([int]$httpResponse.StatusCode) $streamText"
    }
} finally {
    $httpClient.Dispose()
}
if ($streamText -notmatch "\[DONE\]") { throw "流式响应缺少 [DONE]" }
if ($streamText -notmatch "x_relay") { throw "流式响应缺少 x_relay" }
if ($streamText -notmatch '"delta"') { throw "流式响应缺少增量 delta" }
if ($streamText -notmatch "quota_used" -or $streamText -notmatch "quota_limit") {
    throw "流式响应缺少 quota_used/quota_limit"
}

[pscustomobject]@{
    smoke = "success"
    version = $version
    requested_model = $selectedModel
    model_used = [string]$nonStream.x_relay.model_used
    non_stream = "ok"
    stream = "ok"
    sse_done = $true
    x_relay_quota = $true
}
