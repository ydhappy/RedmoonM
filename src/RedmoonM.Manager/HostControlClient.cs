using System.Net.Http.Json;

namespace RedmoonM.Manager;

public sealed record KickRequest(long AccountId, string? Reason);

public sealed record AnnounceRequest(string Text);

/// <summary>Calls the game host's internal control API (live state, kick, announcement).</summary>
public sealed class HostControlClient
{
    private readonly HttpClient _http;

    public HostControlClient(HttpClient http, IConfiguration configuration)
    {
        _http = http;
        var baseUrl = configuration["Game:HostBaseUrl"] ?? "http://127.0.0.1:5556";
        _http.BaseAddress = new Uri(baseUrl.TrimEnd('/') + "/");
        var key = configuration["Game:InternalKey"] ?? string.Empty;
        if (!string.IsNullOrEmpty(key))
        {
            _http.DefaultRequestHeaders.Remove("X-Internal-Key");
            _http.DefaultRequestHeaders.Add("X-Internal-Key", key);
        }

        _http.Timeout = TimeSpan.FromSeconds(3);
    }

    public string BaseUrl => _http.BaseAddress?.ToString() ?? string.Empty;

    public async Task<System.Text.Json.JsonElement?> GetStateAsync(CancellationToken ct = default)
    {
        try
        {
            using var response = await _http.GetAsync("internal/state", ct);
            if (!response.IsSuccessStatusCode)
            {
                return null;
            }

            return await response.Content.ReadFromJsonAsync<System.Text.Json.JsonElement>(ct);
        }
        catch (Exception)
        {
            return null;
        }
    }

    public async Task<(bool Ok, string Message)> KickAsync(long accountId, string reason, CancellationToken ct = default)
    {
        try
        {
            using var response = await _http.PostAsJsonAsync("internal/kick", new KickRequest(accountId, reason), ct);
            if (!response.IsSuccessStatusCode)
            {
                return (false, $"게임 서버 응답 {response.StatusCode}");
            }

            var payload = await response.Content.ReadFromJsonAsync<KickResponse>(ct);
            return payload is null ? (false, "응답을 읽을 수 없습니다") : (payload.Kicked, payload.Kicked ? "접속을 종료했습니다" : "접속 중인 세션이 없습니다");
        }
        catch (Exception ex)
        {
            return (false, $"게임 서버에 연결할 수 없습니다: {ex.Message}");
        }
    }

    public async Task<(bool Ok, string Message)> AnnounceAsync(string text, CancellationToken ct = default)
    {
        try
        {
            using var response = await _http.PostAsJsonAsync("internal/announce", new AnnounceRequest(text), ct);
            if (!response.IsSuccessStatusCode)
            {
                return (false, $"게임 서버 응답 {response.StatusCode}");
            }

            return (true, "공지를 방송했습니다");
        }
        catch (Exception ex)
        {
            return (false, $"게임 서버에 연결할 수 없습니다: {ex.Message}");
        }
    }

    public async Task<System.Text.Json.JsonElement?> GetOnlineAsync(CancellationToken ct = default) => await GetJsonAsync("internal/players", ct);

    public async Task<System.Text.Json.JsonElement?> GetSpawnsAsync(CancellationToken ct = default) => await GetJsonAsync("internal/spawns", ct);

    public async Task<System.Text.Json.JsonElement?> GetPhaseAsync(CancellationToken ct = default) => await GetJsonAsync("internal/phase", ct);

    private async Task<System.Text.Json.JsonElement?> GetJsonAsync(string path, CancellationToken ct)
    {
        try
        {
            using var response = await _http.GetAsync(path, ct);
            if (!response.IsSuccessStatusCode)
            {
                return null;
            }

            return await response.Content.ReadFromJsonAsync<System.Text.Json.JsonElement>(ct);
        }
        catch (Exception)
        {
            return null;
        }
    }

    private async Task<(bool Ok, string Message)> PostAsync<T>(string path, T body, CancellationToken ct)
    {
        try
        {
            using var response = await _http.PostAsJsonAsync(path, body, ct);
            var payload = await response.Content.ReadFromJsonAsync<ActionResponse>(ct);
            if (!response.IsSuccessStatusCode)
            {
                return (false, payload?.Message ?? $"게임 서버 응답 {response.StatusCode}");
            }

            return (payload?.Ok ?? false, payload?.Message ?? "완료");
        }
        catch (Exception ex)
        {
            return (false, $"게임 서버에 연결할 수 없습니다: {ex.Message}");
        }
    }

    public Task<(bool Ok, string Message)> TeleportAsync(string character, int x, int y, string actor, CancellationToken ct = default) =>
        PostAsync("internal/teleport", new { character, x, y, actor }, ct);

    public Task<(bool Ok, string Message)> SummonAsync(string character, string actor, CancellationToken ct = default) =>
        PostAsync("internal/summon", new { character, actor }, ct);

    public Task<(bool Ok, string Message)> WhisperAsync(string character, string text, string actor, CancellationToken ct = default) =>
        PostAsync("internal/whisper", new { character, text, actor }, ct);

    public Task<(bool Ok, string Message)> KickCharacterAsync(string character, string actor, string reason, CancellationToken ct = default) =>
        PostAsync("internal/kick-character", new { character, actor, reason }, ct);

    public Task<(bool Ok, string Message)> SpawnAsync(int templateId, int count, string actor, CancellationToken ct = default) =>
        PostAsync("internal/spawn", new { templateId, count, actor }, ct);

    public Task<(bool Ok, string Message)> ReloadAsync(string what, string actor, CancellationToken ct = default) =>
        PostAsync("internal/reload", new { what, actor }, ct);

    public Task<(bool Ok, string Message)> SetPhaseAsync(string phase, string actor, CancellationToken ct = default) =>
        PostAsync("internal/phase", new { phase, actor }, ct);

    private sealed record ActionResponse(bool Ok, string? Message);

    private sealed record KickResponse(bool Ok, long AccountId, bool Kicked);
}
