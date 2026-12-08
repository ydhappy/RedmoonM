using System.Diagnostics;
using System.Threading.Channels;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;

namespace RedmoonM.ClientSim;

/// <summary>
/// 두 클라이언트 동시접속 E2E(개발표준 v1.1 §13 필수 시험) — A·B 두 계정이 같은 월드에 들어가
/// 서로를 보고, 이동·공격·채팅이 상대 화면에 반영되며, B의 이탈(EntityLeave)과 resumeToken
/// 재접속(같은 좌표 복귀)이 A의 화면에 드러나는지 실측값과 함께 판정한다.
/// </summary>
internal static class TwoClientScenario
{
    private sealed record CheckResult(string Id, string Name, bool Pass, string Detail);

    public static async Task<int> RunAsync(SimOptions options, CancellationToken ct)
    {
        var checks = new List<CheckResult>();
        void Log(string message) => Console.WriteLine(message);

        var tag = (string.IsNullOrWhiteSpace(options.AccountPrefix) ? "two" : options.AccountPrefix.Trim()).ToLowerInvariant();
        if (tag.Length < 2)
        {
            tag = tag.PadRight(2, '0');
        }

        var aAccount = $"{tag}a";
        var bAccount = $"{tag}b";
        var aName = Fit($"{tag}chA", 12);
        var bName = Fit($"{tag}chB", 12);

        var endpoint = !string.IsNullOrWhiteSpace(options.Url)
            ? options.Url!
            : options.WebSocket
                ? $"ws://{options.Host}:{options.WsPort}/ws"
                : $"tcp://{options.Host}:{options.Port}";

        Log($"[TWO] ===== 두 클라이언트 동시접속 E2E =====");
        Log($"[TWO] endpoint={endpoint} transport={(options.WebSocket ? "websocket" : "tcp")} channel={options.Channel}");
        Log($"[TWO] A={aAccount}/{aName} B={bAccount}/{bName} startedAt={DateTimeOffset.Now:yyyy-MM-dd HH:mm:ss zzz}");

        var a = new TwoPeer(options, "A", aAccount, aName, Log);
        var b = new TwoPeer(options, "B", bAccount, bName, Log);

        void Add(string id, string name, bool pass, string detail)
        {
            checks.Add(new CheckResult(id, name, pass, detail));
            Log($"[TWO][CHECK {id}] {(pass ? "PASS" : "FAIL")} {name} :: {detail}");
        }

        try
        {
            // ---------------------------------------------------------- 1. 두 계정 진입
            var aSetup = false;
            var bSetup = false;

            async Task<bool> EnterPeerAsync(TwoPeer peer)
            {
                await peer.ConnectAsync(ct);
                var login = await peer.LoginAsync(resume: false, ct);
                if (login is null || !login.Success)
                {
                    Log($"[TWO] {peer.Label} LOGIN fail: {login?.Message ?? "no response"} ({login?.Code})");
                    return false;
                }

                peer.ResumeToken = login.SessionToken;
                Log($"[TWO] {peer.Label} LOGIN ok account={login.AccountName} " +
                    $"token={Peek(login.SessionToken)} chars={login.CharacterCount} created={login.AccountCreated}");
                if (!await peer.EnsureCharacterAsync(login, ct))
                {
                    return false;
                }

                var enter = await peer.EnterAsync(ct);
                if (enter is null || !enter.Success)
                {
                    Log($"[TWO] {peer.Label} ENTER_WORLD fail: {enter?.Message ?? "no response"} ({enter?.Code})");
                    return false;
                }

                Log($"[TWO] {peer.Label} ENTER_WORLD entity={enter.EntityId} character={enter.CharacterId} " +
                    $"map={enter.MapId} ch={enter.Channel} pos={enter.X},{enter.Y} hp={enter.Hp}/{enter.MaxHp}");
                return await peer.WaitUntilAsync(TimeSpan.FromSeconds(6), () => peer.Last is not null, ct);
            }

            aSetup = await EnterPeerAsync(a);
            if (aSetup)
            {
                bSetup = await EnterPeerAsync(b);
            }

            if (!aSetup || !bSetup)
            {
                Add("1", "A·B 로그인→캐릭터→월드 진입", false,
                    $"A={aSetup} B={bSetup} (이후 항목은 선행 실패로 미실행)");
                Log("[TWO] setup failed — 나머지 항목은 미실행");
                return Finish(checks, Log);
            }

            var aFirst = a.Last!;
            var bFirst = b.Last!;
            Add("1", "A·B 로그인→캐릭터→월드 진입", true,
                $"A entity={a.EntityId} pos={aFirst.X},{aFirst.Y} snapshots={a.SnapshotCount}; " +
                $"B entity={b.EntityId} pos={bFirst.X},{bFirst.Y} snapshots={b.SnapshotCount}; " +
                $"online(ch) A={aFirst.OnlineInChannel} B={bFirst.OnlineInChannel}");

            // ---------------------------------------------------------- 2. 상호 가시성
            // 진입 직후 각자의 첫 스냅샷은 상대가 들어오기 전 것일 수 있으므로, 델타가 도착할 때까지 짧게 기다린다.
            var approachNote = "none";
            await a.WaitUntilAsync(TimeSpan.FromSeconds(2), () => a.SeesEntity(b.EntityId), ct);
            await b.WaitUntilAsync(TimeSpan.FromSeconds(2), () => b.SeesEntity(a.EntityId), ct);
            if (!a.SeesEntity(b.EntityId) || !b.SeesEntity(a.EntityId))
            {
                approachNote = await MeetUpAsync(a, b, Log, ct);
                await a.WaitUntilAsync(TimeSpan.FromSeconds(2), () => a.SeesEntity(b.EntityId), ct);
                await b.WaitUntilAsync(TimeSpan.FromSeconds(2), () => b.SeesEntity(a.EntityId), ct);
            }

            var aSeesB = a.SnapshotEntity(b.EntityId);
            var bSeesA = b.SnapshotEntity(a.EntityId);
            var passiveOk = aSeesB is not null && bSeesA is not null;
            Add("2", "A 화면에 B, B 화면에 A (entityId·좌표)", passiveOk,
                $"A sees B: {(aSeesB is null ? "없음" : $"id={aSeesB.EntityId} kind={aSeesB.Kind} name={aSeesB.Name} pos={aSeesB.X},{aSeesB.Y} hp={aSeesB.Hp}/{aSeesB.MaxHp}")}; " +
                $"B sees A: {(bSeesA is null ? "없음" : $"id={bSeesA.EntityId} kind={bSeesA.Kind} name={bSeesA.Name} pos={bSeesA.X},{bSeesA.Y} hp={bSeesA.Hp}/{bSeesA.MaxHp}")}; " +
                $"approach={approachNote}; A엔티티수={a.Last!.Entities.Count} B엔티티수={b.Last!.Entities.Count} " +
                $"A_snapshotBytes={a.LastSnapshotBytes} B_snapshotBytes={b.LastSnapshotBytes}");

            // ---------------------------------------------------------- 3. 이동 전파
            var move = await MovePropagationAsync(a, b, Log, ct);
            Add("3", "A 이동 → B 스냅샷에서 A 좌표 변경", move.Ok, move.Detail);

            // ---------------------------------------------------------- 4. 전투(몬스터 HP)
            var combat = await CombatVisibilityAsync(a, b, Log, ct);
            Add("4", "A 공격 → B 화면에서 몬스터 HP 감소", combat.Ok, combat.Detail);

            // ---------------------------------------------------------- 5. 채팅
            var chat = await ChatPropagationAsync(a, b, Log, ct);
            Add("5", "A 채팅 → B 수신", chat.Ok, chat.Detail);

            // ---------------------------------------------------------- 6. 이탈
            // A가 그사이 죽어 부활하거나 움직이면 "B가 사라졌다"가 AOI 때문인지 이탈 때문인지 구분되지 않는다.
            // 그런 경우 B를 다시 붙여 최대 3회까지 재측정한다.
            var attemptNotes = new List<string>();
            var bLastPos = b.Last!;
            var oldBId = b.EntityId;
            var goneMs = -1.0;
            var leaveOffset = double.NaN;
            var distanceAtClose = -1;
            var stableValid = false;
            var seenBeforeClose = false;
            var aHadB = false;
            var disconnectAt = 0.0;

            for (var attempt = 1; attempt <= 4; attempt++)
            {
                await EnsureAliveAsync(a, ct);
                await EnsureAliveAsync(b, ct);
                if (a.Last is not { Hp: > 0 } || b.Last is not { Hp: > 0 })
                {
                    attemptNotes.Add($"#{attempt}: 부활 대기 실패(A hp={a.Last?.Hp}, B hp={b.Last?.Hp})");
                    await Task.Delay(1500, ct);
                    continue;
                }

                // A를 몬스터 지대로 끌고 가지 않고, B를 A 쪽으로 데려온다(A가 부활한 맵 중앙은 조용하다).
                var near = await EnsureNearAsync(b, a, Log, ct);
                seenBeforeClose = await a.WaitUntilAsync(TimeSpan.FromSeconds(3), () => a.SeesEntity(b.EntityId), ct);
                if (!seenBeforeClose)
                {
                    attemptNotes.Add($"#{attempt}: A 시야에 B 없음({near})");
                    continue;
                }

                // 끊기 직전 좌표는 B의 '새' 스냅샷에서 읽는다(사망·부활 직후 낡은 값을 읽으면 재접속 좌표 비교가 틀어진다).
                var snapshotBase = b.SnapshotCount;
                await b.WaitUntilAsync(TimeSpan.FromSeconds(1.5), () => b.SnapshotCount > snapshotBase, ct);
                if (a.Last is not { Hp: > 0 } || b.Last is not { Hp: > 0 })
                {
                    attemptNotes.Add($"#{attempt}: 끊기 직전 사망 상태(A hp={a.Last?.Hp}, B hp={b.Last?.Hp})");
                    await Task.Delay(800, ct);
                    continue;
                }

                bLastPos = b.Last!;
                oldBId = b.EntityId;
                aHadB = a.SeesEntity(oldBId);
                var aPosAtClose = (X: a.Last!.X, Y: a.Last!.Y, Hp: a.Last.Hp);
                distanceAtClose = Math.Abs(aPosAtClose.X - bLastPos.X) + Math.Abs(aPosAtClose.Y - bLastPos.Y);
                disconnectAt = NowMs();
                Log($"[TWO] disconnect #{attempt}: A({aPosAtClose.X},{aPosAtClose.Y}) hp={aPosAtClose.Hp} ~ B({bLastPos.X},{bLastPos.Y}) 거리={distanceAtClose}, A sees B={aHadB}");
                await b.CloseAsync();
                goneMs = await a.MeasureUntilAsync(TimeSpan.FromSeconds(8),
                    () => a.Last is { } s && s.Entities.All(e => e.EntityId != oldBId), ct);
                var end = a.Last!;
                var stable = goneMs >= 0 && end.X == aPosAtClose.X && end.Y == aPosAtClose.Y && end.Hp > 0 &&
                             aPosAtClose.Hp > 0 && distanceAtClose is > 0 and <= 12;
                var lp = a.Leaves.LastOrDefault(l => l.Id == oldBId && l.AtMs >= disconnectAt);
                leaveOffset = lp == default ? double.NaN : lp.AtMs - disconnectAt;
                attemptNotes.Add($"#{attempt}: 거리={distanceAtClose} 사라짐={(goneMs >= 0 ? $"{goneMs:0}ms" : "없음")} " +
                                 $"A안정={stable}(A {end.X},{end.Y} hp={end.Hp}) EntityLeave={(double.IsNaN(leaveOffset) ? "no" : $"+{leaveOffset:0}ms")}");
                Log($"[TWO] disconnect #{attempt}: {attemptNotes[^1]}");
                if (stable)
                {
                    stableValid = true;
                    break;
                }

                if (attempt < 4)
                {
                    Log("[TWO] 검증 무효 → B를 다시 붙여 재시도");
                    if (await ResumePeerAsync(b, ct, Log) is null)
                    {
                        attemptNotes.Add($"#{attempt}: 재시도용 B 재접속 실패");
                        break;
                    }

                    await Task.Delay(400, ct);
                }
            }

            // 서버가 마지막 close 를 실제로 처리할 시간을 준다(처리 전 resume 하면 미종료 세션이 걸린다).
            if (!b.Connected)
            {
                // 서버가 close 를 처리할 시간. --resume-delay-ms 0 이면 그 틈을 노린 즉시 재접속이 된다
                // (resume 세션이 닫힌 채로 이어지는 서버 결함 재현용).
                await Task.Delay(Math.Max(0, options.ResumeDelayMs), ct);
            }

            var leaveOk = stableValid;
            Add("6", "B 접속 끊김 → A 스냅샷에서 B 사라짐(EntityLeave)", leaveOk,
                $"시도 {attemptNotes.Count}회: {string.Join(" / ", attemptNotes)}; " +
                $"최종 A엔티티수={a.Last!.Entities.Count} A_snapshotBytes={a.LastSnapshotBytes}");

            // ---------------------------------------------------------- 7. 재접속(resume)
            var resumeDetail = "미실행";
            var resumeOk = false;
            try
            {
                var beforeEntityId = oldBId;
                var snapshotBase = b.SnapshotCount;
                await b.ConnectAsync(ct);
                var resumed = await b.LoginAsync(resume: true, ct);
                var resumeLoginOk = resumed is { Success: true };
                var needsEnter = resumeLoginOk && (resumed!.Message.Contains("다시 진입") || resumed.CharacterCount == 0);
                Log($"[TWO] B RESUME login ok={resumeLoginOk} message={resumed?.Message} " +
                    $"needsEnterWorld={needsEnter} token={Peek(resumed?.SessionToken ?? string.Empty)}");
                if (resumeLoginOk)
                {
                    // 직전 close 가 서버에서 아직 처리되지 않은 순간에 이어붙으면 세션이 닫힌 채로 복구된다
                    // (로그인 응답은 성공, 이후 모든 요청 SessionExpired). ping 으로 확인해 기록한다.
                    var resumeUsable = await b.PingAsync(TimeSpan.FromSeconds(2), ct);
                    if (!resumeUsable)
                    {
                        Log("[TWO] B resume 세션이 ping 에 응답하지 않음(SessionExpired 재현)");
                    }

                    EnterWorldResult? entered = needsEnter ? await b.EnterAsync(ct) : null;
                    var deathCountAtEnter = b.Deaths;

                    // B 자신의 새 연결 스냅샷으로 서버가 들고 있는 좌표를 확인한다.
                    var ownSnapshotOk = await b.WaitUntilAsync(TimeSpan.FromSeconds(6),
                        () => b.SnapshotCount > snapshotBase && b.Last is not null, ct);
                    var ownPos = b.Last is { } own ? $"{own.X},{own.Y}" : "없음";
                    var sameSpot = needsEnter
                        ? entered is { Success: true } && entered.X == bLastPos.X && entered.Y == bLastPos.Y
                        : ownSnapshotOk && b.Last!.X == bLastPos.X && b.Last!.Y == bLastPos.Y;

                    // 재접속 직후 몬스터에게 쓰러져 맵 중앙으로 부활하거나, A가 그사이 죽을 수 있다.
                    // 복귀 좌표 판정은 위에서 끝났고, 재가시는 두 사람이 살아서 같은 자리에 있는 상태로 잰다.
                    await EnsureAliveAsync(b, ct);
                    var seenImmediately = a.SnapshotEntity(b.EntityId) is not null;
                    var reposition = await EnsureNearAsync(b, a, Log, ct);
                    var bNow = b.Last;

                    var reappearMs = await a.MeasureUntilAsync(TimeSpan.FromSeconds(8),
                        () => b.Last is { } bs && a.SnapshotEntity(b.EntityId) is { } e &&
                              e.X == bs.X && e.Y == bs.Y, ct);

                    var seen = a.SnapshotEntity(b.EntityId);
                    resumeOk = resumeLoginOk && resumeUsable && sameSpot && ownSnapshotOk && reappearMs >= 0;
                    resumeDetail =
                        $"resume login={resumeLoginOk} ({resumed!.Message}); 세션 응답(ping)={resumeUsable}; 경로={(needsEnter ? "캐릭터 재진입" : "월드 유지(재진입 불필요)")}; " +
                        $"enter pos={(entered is null ? "-" : $"{entered.X},{entered.Y}")} 끊기 전 {bLastPos.X},{bLastPos.Y} 일치={sameSpot}; " +
                        $"B 새 연결 스냅샷={ownPos} 수신={ownSnapshotOk}; " +
                        $"entityId {beforeEntityId}→{b.EntityId} (변경={(beforeEntityId != b.EntityId)}); " +
                        $"재접속 뒤 B 사망={b.Deaths - deathCountAtEnter}회 (현재 pos={bNow?.X},{bNow?.Y} hp={bNow?.Hp}); " +
                        $"A 즉시 시야에 B={seenImmediately} (재배치 {reposition}); " +
                        $"A 재가시={(reappearMs >= 0 ? $"{reappearMs:0}ms" : "8s 내 없음")}; " +
                        $"A가 본 B={(seen is null ? "없음" : $"id={seen.EntityId} pos={seen.X},{seen.Y} hp={seen.Hp}")}; A pos={a.Last?.X},{a.Last?.Y}";
                }
                else
                {
                    resumeDetail = $"resume login 실패: {resumed?.Message ?? "no response"} ({resumed?.Code})";
                }
            }
            catch (Exception ex)
            {
                resumeDetail = $"resume 예외: {ex.GetType().Name}: {ex.Message}";
            }

            Add("7", "B resumeToken 재접속 → 같은 좌표 복귀·A에게 재가시", resumeOk, resumeDetail);

            Log($"[TWO] A: snapshots={a.SnapshotCount} bytes={a.SnapshotBytesTotal} errors={a.ErrorCount} deaths={a.Deaths}");
            Log($"[TWO] B: snapshots={b.SnapshotCount} bytes={b.SnapshotBytesTotal} errors={b.ErrorCount} deaths={b.Deaths} " +
                $"connects={b.ConnectCount}");
        }
        catch (OperationCanceledException)
        {
            Log("[TWO] 시간 예산 초과로 중단");
        }
        catch (Exception ex)
        {
            Log($"[TWO] FAILED {ex.GetType().Name}: {ex.Message}" +
                (ex.InnerException is null ? string.Empty : $" / 내부: {ex.InnerException.GetType().Name}: {ex.InnerException.Message}"));
        }
        finally
        {
            await a.DisposeAsync();
            await b.DisposeAsync();
        }

        return Finish(checks, Log);
    }

    private static int Finish(List<CheckResult> checks, Action<string> log)
    {
        log("[TWO] ----- 결과 요약 -----");
        foreach (var check in checks)
        {
            log($"[TWO] {check.Id} {(check.Pass ? "PASS" : "FAIL")} {check.Name}");
        }

        var pass = checks.Count(c => c.Pass);
        log($"[TWO] RESULT pass={pass}/{checks.Count} at {DateTimeOffset.Now:yyyy-MM-dd HH:mm:ss zzz}");
        return pass == checks.Count && checks.Count >= 7 ? 0 : 1;
    }

    /// <summary>A와 B가 AOI 밖이면 A를 B 옆으로 데려간다(시작 지점이 어긋난 경우의 보정).</summary>
    private static async Task<string> MeetUpAsync(TwoPeer a, TwoPeer b, Action<string> log, CancellationToken ct)
    {
        for (var attempt = 1; attempt <= 4; attempt++)
        {
            var me = a.Last;
            var other = b.Last;
            if (me is null || other is null)
            {
                return "스냅샷 없음";
            }

            var stepX = me.X + Math.Clamp(other.X - me.X, -8, 8);
            var stepY = me.Y + Math.Clamp(other.Y - me.Y, -8, 8);
            if (stepX == me.X && stepY == me.Y)
            {
                return "이미 같은 좌표";
            }

            log($"[TWO] approach #{attempt}: A {me.X},{me.Y} → {stepX},{stepY} (B {other.X},{other.Y})");
            await a.SendAsync(Opcode.Move, new MoveRequest(stepX, stepY, a.NextSequence()).Encode(), ct);
            await a.WaitUntilAsync(TimeSpan.FromSeconds(2), () => a.Last is { } s && s.X == stepX && s.Y == stepY, ct);
            if (a.SeesEntity(b.EntityId) && b.SeesEntity(a.EntityId))
            {
                return $"A를 {attempt}회 이동해 상호 가시 (A {stepX},{stepY})";
            }
        }

        return "4회 이동 후에도 상호 가시 실패";
    }

    private static async Task<(bool Ok, string Detail)> MovePropagationAsync(
        TwoPeer a, TwoPeer b, Action<string> log, CancellationToken ct)
    {
        await EnsureAliveAsync(a, ct);
        var moves = new (int Dx, int Dy)[] { (3, 0), (-3, 0), (0, 3), (0, -3), (2, 2), (-2, 2), (2, -2), (-2, -2) };
        var attempts = new List<string>();

        foreach (var (dx, dy) in moves)
        {
            var from = a.Last;
            if (from is null)
            {
                return (false, "A 스냅샷 없음");
            }

            var tx = from.X + dx;
            var ty = from.Y + dy;
            var sentAt = NowMs();
            await a.SendAsync(Opcode.Move, new MoveRequest(tx, ty, a.NextSequence()).Encode(), ct);

            // A와 B의 감지를 동시에 재서 둘 다 '보낸 시각' 기준 지연으로 기록한다.
            var seenByBTask = b.MeasureUntilAsync(TimeSpan.FromSeconds(3),
                () => b.Last is { } s && s.Entities.Any(e => e.EntityId == a.EntityId && e.X == tx && e.Y == ty), ct);

            // 서버가 이동을 받아들였는가(A 자신의 스냅샷으로 확인). 막힌 칸이면 다음 방향.
            var accepted = await a.MeasureUntilAsync(TimeSpan.FromSeconds(2),
                () => a.Last is { } s && s.X == tx && s.Y == ty, ct);
            if (accepted < 0)
            {
                attempts.Add($"{dx},{dy}:거절/미반영");
                await seenByBTask;
                continue;
            }

            var seenAtB = await seenByBTask;

            if (seenAtB < 0)
            {
                return (false,
                    $"A 이동 {from.X},{from.Y}→{tx},{ty} (서버 반영 {accepted:0}ms) 후 3초 내 B 스냅샷에 반영 없음; " +
                    $"B sees A={Describe(b.SnapshotEntity(a.EntityId))}");
            }

            var elapsed = NowMs() - sentAt;
            log($"[TWO] A move {from.X},{from.Y} → {tx},{ty} accepted in {accepted:0}ms, B sees in {seenAtB:0}ms (A_snapshotBytes={a.LastSnapshotBytes})");
            var latency = Math.Max(seenAtB, 0);
            return (true,
                $"A {from.X},{from.Y}→{tx},{ty}; A 자기 스냅샷 반영 {accepted:0}ms; " +
                $"B 스냅샷 반영 {latency:0}ms (보낸 뒤 총 {elapsed:0}ms, 스냅샷 10Hz 기준 예상 100~200ms); " +
                $"B가 본 A pos={Describe(b.SnapshotEntity(a.EntityId))}; B_snapshotBytes={b.LastSnapshotBytes}; " +
                $"시도={attempts.Count + 1}회{(attempts.Count > 0 ? $" (막힌 방향: {string.Join(",", attempts)})" : string.Empty)}");
        }

        return (false, $"8방향 모두 이동 거절/미반영: {string.Join(",", attempts)}");
    }

    private static async Task<(bool Ok, string Detail)> CombatVisibilityAsync(
        TwoPeer a, TwoPeer b, Action<string> log, CancellationToken ct)
    {
        for (var round = 1; round <= 16; round++)
        {
            await EnsureAliveAsync(a, ct);
            await EnsureAliveAsync(b, ct);

            var aSnap = a.Last;
            var bSnap = b.Last;
            if (aSnap is null || bSnap is null)
            {
                return (false, "스냅샷 없음");
            }

            // 두 화면에 모두 보이는 몬스터를 고른다(B가 HP 변화를 볼 수 있어야 한다).
            var candidates = aSnap.Entities
                .Where(e => e.Kind == EntitySnapshot.KindMonster && e.Hp > 0)
                .Where(e => bSnap.Entities.Any(x => x.EntityId == e.EntityId && x.Kind == EntitySnapshot.KindMonster))
                .OrderBy(e => Math.Abs(e.X - aSnap.X) + Math.Abs(e.Y - aSnap.Y))
                .ToList();

            if (candidates.Count == 0)
            {
                // 사망·부활로 몬스터가 없는 지점(맵 중앙)에 떨어진 경우: 최근에 본 몬스터 쪽으로 이동한다.
                var hint = a.LastMonsterHint ?? b.LastMonsterHint;
                if (hint is null)
                {
                    return (false, "A·B 공통 시야 몬스터 없음 (몬스터 위치 힌트도 없음)");
                }

                log($"[TWO] combat: 몬스터 없음 → A({aSnap.X},{aSnap.Y}) 몬스터 {hint.Value.Name}#{hint.Value.EntityId} at {hint.Value.X},{hint.Value.Y} 쪽으로 이동");
                var stepped = await StepTowardAsync(a, hint.Value.X, hint.Value.Y, log, ct);
                if (!stepped)
                {
                    log("[TWO] combat: A 이동 실패(모든 후보 막힘)");
                }

                // B도 A를 따라온다(둘 다 몬스터를 볼 수 있어야 HP 변화가 검증된다).
                if (a.Last is { } aNow)
                {
                    await StepTowardAsync(b, aNow.X, aNow.Y, log, ct);
                }

                continue;
            }

            var monster = candidates[0];
            var distance = Math.Abs(monster.X - aSnap.X) + Math.Abs(monster.Y - aSnap.Y);
            if (distance > 3)
            {
                // 사거리(3)까지 접근 — 막힌 칸을 피해 여러 후보를 시도한다.
                log($"[TWO] combat approach: A({aSnap.X},{aSnap.Y}) → 몬스터 {monster.Name}#{monster.EntityId} at {monster.X},{monster.Y} (dist={distance})");
                await StepTowardAsync(a, monster.X, monster.Y, log, ct, maxTiles: 4);
                continue;
            }

            var baselineHp = bSnap.Entities.First(x => x.EntityId == monster.EntityId).Hp;
            var attackAt = NowMs();
            log($"[TWO] A ATTACK {monster.Name}#{monster.EntityId} dist={distance} baselineHp(B)={baselineHp} A_hp={aSnap.Hp}");
            // B의 HP 감지는 공격을 보낸 시각부터 동시에 잰다(뒤에서 재면 이미 반영된 스냅샷 때문에 0ms 로 보인다).
            var bSawHpTask = b.MeasureUntilAsync(TimeSpan.FromSeconds(3),
                () => b.Last is { } s && s.Entities.Any(e => e.EntityId == monster.EntityId && e.Hp < baselineHp), ct);
            await a.SendAsync(Opcode.Attack, new AttackRequest(monster.EntityId, a.NextSequence()).Encode(), ct);

            var combatEvent = await a.WaitForCombatAsync(a.EntityId, monster.EntityId, attackAt, TimeSpan.FromSeconds(3), ct);
            if (combatEvent is null)
            {
                await bSawHpTask;
                log("[TWO] combat: A에 CombatEvent 없음 → 재시도");
                await Task.Delay(350, ct);
                continue;
            }

            var hpLeft = combatEvent.Value.HpLeft;
            var bSeenMs = await bSawHpTask;
            if (bSeenMs < 0)
            {
                var nowSeen = b.SnapshotEntity(monster.EntityId);
                return (false,
                    $"A 공격 dmg={combatEvent.Value.Damage} hp={baselineHp}→{hpLeft} 였으나 3초 내 B 스냅샷에서 HP 감소 없음 " +
                    $"(B가 본 몬스터={Describe(nowSeen)}, 기대 HP<{baselineHp}); A_snapshotBytes={a.LastSnapshotBytes}");
            }

            var seenByB = b.SnapshotEntity(monster.EntityId);
            return (true,
                $"monster={monster.Name}#{monster.EntityId} at {monster.X},{monster.Y}; A 공격 dmg={combatEvent.Value.Damage} " +
                $"crit={combatEvent.Value.Critical} hp {baselineHp}→{hpLeft} killed={combatEvent.Value.Killed} " +
                $"(A CombatEvent {combatEvent.Value.AtMs - attackAt:0}ms); " +
                $"B 스냅샷 HP {baselineHp}→{seenByB?.Hp} 감지 {bSeenMs:0}ms; B_snapshotBytes={b.LastSnapshotBytes}");
        }

        return (false, "16회 시도에도 두 화면 공통 몬스터 공격 실패");
    }

    private static async Task<(bool Ok, string Detail)> ChatPropagationAsync(
        TwoPeer a, TwoPeer b, Action<string> log, CancellationToken ct)
    {
        await EnsureAliveAsync(a, ct);
        var text = $"TWO-CHAT-{DateTime.Now:HHmmss}-A2B";
        var sentAt = NowMs();
        await a.SendAsync(Opcode.Chat, new ChatRequest(text, 1).Encode(), ct);
        log($"[TWO] A CHAT(channel) \"{text}\"");

        var received = await b.MeasureUntilAsync(TimeSpan.FromSeconds(5),
            () => b.Chats.Any(c => c.Text == text), ct);
        if (received < 0)
        {
            var lastChats = b.Chats.Count == 0 ? "없음" : string.Join(" | ", b.Chats.TakeLast(3).Select(c => $"{c.From}:{c.Text}"));
            return (false, $"B가 5초 내 A 채팅을 받지 못함 (B 수신 최근={lastChats})");
        }

        var chat = b.Chats.First(c => c.Text == text);
        var echoOk = string.Equals(chat.From, a.CharacterName, StringComparison.Ordinal);
        return (echoOk,
            $"B 수신 {chat.From}(scope={chat.Scope}):\"{chat.Text}\" {NowMs() - sentAt:0}ms; from==A({a.CharacterName})={echoOk}; " +
            $"A가 받은 자기 채널 채팅={a.Chats.Count}건");
    }

    /// <summary>AOI 반경(12) 안에 있게 A를 B 옆으로 데려간다. 사망·부활로 좌표가 틀어졌을 때 쓴다.</summary>
    private static async Task<string> EnsureNearAsync(TwoPeer a, TwoPeer b, Action<string> log, CancellationToken ct)
    {
        for (var attempt = 0; attempt < 6; attempt++)
        {
            await EnsureAliveAsync(a, ct);
            await EnsureAliveAsync(b, ct);
            await Task.Delay(150, ct);
            await a.WaitUntilAsync(TimeSpan.FromSeconds(1), () => a.Last is not null, ct);
            await b.WaitUntilAsync(TimeSpan.FromSeconds(1), () => b.Last is not null, ct);

            var me = a.Last;
            var other = b.Last;
            if (me is null || other is null)
            {
                return "스냅샷 없음";
            }

            var distance = Math.Abs(me.X - other.X) + Math.Abs(me.Y - other.Y);
            if (distance <= 8)
            {
                return $"A({me.X},{me.Y})~B({other.X},{other.Y}) 거리={distance}";
            }

            var stepX = me.X + Math.Clamp(other.X - me.X, -8, 8);
            var stepY = me.Y + Math.Clamp(other.Y - me.Y, -8, 8);
            log($"[TWO] reconnect 준비: A {me.X},{me.Y} → {stepX},{stepY} (B {other.X},{other.Y}, 거리={distance})");
            await StepTowardAsync(a, other.X, other.Y, log, ct);
            await Task.Delay(150, ct);
        }

        return $"A({a.Last?.X},{a.Last?.Y})~B({b.Last?.X},{b.Last?.Y}) 거리 조정 실패";
    }

    /// <summary>끊긴 피어를 resumeToken 으로 다시 붙인다. 서버가 재진입을 요구하면 EnterWorld 까지 한다.</summary>
    private static async Task<LoginResult?> ResumePeerAsync(TwoPeer peer, CancellationToken ct, Action<string> log)
    {
        await peer.ConnectAsync(ct);
        var result = await peer.LoginAsync(resume: true, ct);
        if (result is not { Success: true })
        {
            log($"[TWO] {peer.Label} 재접속 실패: {result?.Message ?? "no response"} ({result?.Code})");
            return null;
        }

        var needsEnter = result.Message.Contains("다시 진입") || result.CharacterCount == 0;
        if (needsEnter)
        {
            var enter = await peer.EnterAsync(ct);
            if (enter is not { Success: true })
            {
                log($"[TWO] {peer.Label} 재진입 실패: {enter?.Message ?? "no response"} ({enter?.Code})");
                return null;
            }
        }

        // resume 응답이 성공이어도, 직전 연결의 close 가 아직 서버에서 처리되지 않은 순간이면
        // 세션이 닫힌 채로 이어져 이후 모든 요청이 SessionExpired 로 거부된다. ping 으로 확인하고
        // 그런 경우 새 로그인으로 복구한다(서버 결함 자체는 고치지 않고 우회만 한다).
        if (!await peer.PingAsync(TimeSpan.FromSeconds(2), ct))
        {
            log($"[TWO] {peer.Label} resume 한 세션이 응답하지 않음(SessionExpired 추정) → 새 로그인으로 복구");
            await peer.CloseAsync();
            await Task.Delay(150, ct);
            await peer.ConnectAsync(ct);
            var fresh = await peer.LoginAsync(resume: false, ct);
            if (fresh is not { Success: true })
            {
                log($"[TWO] {peer.Label} 새 로그인도 실패: {fresh?.Message ?? "no response"}");
                return null;
            }

            if (!await peer.EnsureCharacterAsync(fresh, ct))
            {
                return null;
            }

            var reenter = await peer.EnterAsync(ct);
            if (reenter is not { Success: true })
            {
                log($"[TWO] {peer.Label} 새 로그인 후 진입 실패: {reenter?.Message ?? "no response"}");
                return null;
            }

            result = fresh;
        }

        log($"[TWO] {peer.Label} 재접속 OK entity={peer.EntityId} pos={peer.Last?.X},{peer.Last?.Y}");
        return result;
    }

    /// <summary>
    /// 목표 좌표 쪽으로 한 번에 최대 <paramref name="maxTiles"/> 칸 이동을 시도한다. 서버 TryMove 는
    /// 막힌 칸·8칸 초과를 조용히 거부하므로, 후보 타일을 여러 개 보내 첫 성공을 쓴다.
    /// </summary>
    private static async Task<bool> StepTowardAsync(TwoPeer peer, int targetX, int targetY, Action<string> log,
        CancellationToken ct, int maxTiles = 8)
    {
        var me = peer.Last;
        if (me is null)
        {
            return false;
        }

        var baseX = me.X + Math.Clamp(targetX - me.X, -maxTiles, maxTiles);
        var baseY = me.Y + Math.Clamp(targetY - me.Y, -maxTiles, maxTiles);
        var signX = Math.Sign(targetX - me.X);
        var signY = Math.Sign(targetY - me.Y);
        var candidates = new (int X, int Y)[]
        {
            (baseX, baseY),
            (baseX, me.Y),
            (me.X, baseY),
            (baseX, me.Y + (signY == 0 ? 0 : signY)),
            (me.X + (signX == 0 ? 0 : signX), baseY),
            (me.X + (signX == 0 ? 2 : signX * 2), me.Y),
            (me.X, me.Y + (signY == 0 ? 2 : signY * 2)),
            (me.X + (signX == 0 ? -2 : signX * 2), me.Y),
            (me.X, me.Y + (signY == 0 ? -2 : signY * 2)),
            (me.X + 1, me.Y), (me.X - 1, me.Y), (me.X, me.Y + 1), (me.X, me.Y - 1),
        };

        foreach (var (x, y) in candidates)
        {
            if (x == me.X && y == me.Y)
            {
                continue;
            }

            await peer.SendAsync(Opcode.Move, new MoveRequest(x, y, peer.NextSequence()).Encode(), ct);
            var accepted = await peer.WaitUntilAsync(TimeSpan.FromMilliseconds(500),
                () => peer.Last is { } s && s.X == x && s.Y == y, ct);
            if (accepted)
            {
                log($"[TWO] {peer.Label} move {me.X},{me.Y} → {x},{y}");
                return true;
            }

            if (peer.Last is { } latest)
            {
                me = latest;
            }
        }

        return false;
    }

    private static async Task EnsureAliveAsync(TwoPeer peer, CancellationToken ct)
    {
        if (!peer.Connected)
        {
            return;
        }

        if (peer.Last is { Hp: <= 0 })
        {
            await peer.SendAsync(Opcode.Respawn, Array.Empty<byte>(), ct);
            await peer.WaitUntilAsync(TimeSpan.FromSeconds(3), () => peer.Last is { Hp: > 0 }, ct);
        }
    }

    private static string Describe(EntitySnapshot? entity) =>
        entity is null ? "없음" : $"id={entity.EntityId} pos={entity.X},{entity.Y} hp={entity.Hp}";

    private static string Peek(string token) => token.Length <= 8 ? token : token[..8] + "…";

    private static string Fit(string value, int max) => value.Length <= max ? value : value[..max];

    private static double NowMs() => Stopwatch.GetTimestamp() * 1000.0 / Stopwatch.Frequency;
}

/// <summary>E2E 시나리오용 클라이언트 한 명. 연결 하나당 수신 루프 하나를 두고 상태를 모은다.</summary>
internal readonly record struct CombatHit(int Damage, int HpLeft, bool Critical, bool Killed, double AtMs);

internal sealed class TwoPeer : IAsyncDisposable
{
    private readonly SimOptions _options;
    private readonly Action<string> _log;
    private readonly Channel<FrameMessage> _inbox = Channel.CreateUnbounded<FrameMessage>(
        new UnboundedChannelOptions { SingleReader = true, SingleWriter = true });
    private readonly List<(double AtMs, string Text)> _events = new();

    private ISimConnection? _conn;
    private Task? _reader;
    private CancellationTokenSource? _readerCts;
    private bool _needRespawn;
    private ushort _sequence;

    public TwoPeer(SimOptions options, string label, string account, string characterName, Action<string> log)
    {
        _options = options;
        _log = log;
        Label = label;
        Account = account;
        CharacterName = characterName;
    }

    public string Label { get; }
    public string Account { get; }
    public string CharacterName { get; }
    public string? ResumeToken { get; set; }
    public long CharacterId { get; private set; }
    public int EntityId { get; private set; }
    public int ConnectCount { get; private set; }
    public WorldSnapshot? Last { get; private set; }
    public (int EntityId, string Name, int X, int Y, double AtMs)? LastMonsterHint { get; private set; }
    public int LastSnapshotBytes { get; private set; }
    public int SnapshotCount { get; private set; }
    public long SnapshotBytesTotal { get; private set; }
    public int ErrorCount { get; private set; }
    public int Deaths { get; private set; }
    public int Pongs { get; private set; }

    public readonly List<(int Id, double AtMs)> Leaves = new();
    public readonly List<(string From, string Text, byte Scope, double AtMs)> Chats = new();
    public readonly List<(int Attacker, int Target, int Dmg, int HpLeft, bool Critical, bool Killed, double AtMs)> Combats = new();

    public ushort NextSequence() => ++_sequence;

    public bool Connected => _conn is not null;

    /// <summary>세션이 실제로 살아 있는지 확인한다(재접속 직후 SessionExpired 로 죽은 세션을 걸러내는 용도).</summary>
    public async Task<bool> PingAsync(TimeSpan timeout, CancellationToken ct)
    {
        var before = Pongs;
        try
        {
            await SendAsync(Opcode.Ping, new PingRequest(DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()).Encode(), ct);
        }
        catch (Exception)
        {
            return false;
        }

        return await WaitUntilAsync(timeout, () => Pongs > before, ct);
    }

    public async Task ConnectAsync(CancellationToken ct)
    {
        _conn = _options.WebSocket || !string.IsNullOrWhiteSpace(_options.Url)
            ? new WebSocketSimConnection(_options.Host, _options.WsPort, _options.Url)
            : new TcpSimConnection(_options.Host, _options.Port);
        await _conn.ConnectAsync(ct);
        ConnectCount++;

        var uri = !string.IsNullOrWhiteSpace(_options.Url)
            ? _options.Url!
            : _options.WebSocket
                ? $"ws://{_options.Host}:{_options.WsPort}/ws"
                : $"tcp://{_options.Host}:{_options.Port}";
        _log($"[{Label}] CONNECT {uri}");

        _readerCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
        var token = _readerCts.Token;
        var connection = _conn;
        _reader = Task.Run(async () =>
        {
            try
            {
                while (!token.IsCancellationRequested)
                {
                    var frame = await connection.ReceiveAsync(token);
                    if (frame is null)
                    {
                        break;
                    }

                    await _inbox.Writer.WriteAsync(frame.Value, token);
                }
            }
            catch (OperationCanceledException)
            {
                // 정상 종료
            }
            catch (Exception ex)
            {
                _log($"[{Label}] receive ended: {ex.GetType().Name}");
            }
        }, CancellationToken.None);
    }

    public async Task SendAsync(Opcode opcode, byte[] body, CancellationToken ct)
    {
        if (_conn is null)
        {
            throw new InvalidOperationException($"{Label}: not connected");
        }

        await _conn.SendFrameAsync(FrameCodec.Encode(opcode, body), ct);
    }

    // ---------------------------------------------------------------- handshake

    public async Task<LoginResult?> LoginAsync(bool resume, CancellationToken ct)
    {
        var request = resume
            ? new LoginRequest(Account, string.Empty, ResumeToken ?? string.Empty)
            : new LoginRequest(Account, _options.Password, string.Empty);
        await SendAsync(Opcode.Login, request.Encode(), ct);
        var frame = await WaitForFrameAsync(Opcode.LoginResult, TimeSpan.FromSeconds(10), ct);
        if (frame is null)
        {
            return null;
        }

        var result = LoginResult.Parse(frame.Value.Body);
        if (result.Success && !string.IsNullOrWhiteSpace(result.SessionToken))
        {
            ResumeToken = result.SessionToken;
        }

        return result;
    }

    public async Task<bool> EnsureCharacterAsync(LoginResult login, CancellationToken ct)
    {
        FrameMessage? frame;
        if (login.CharacterCount == 0)
        {
            await SendAsync(Opcode.CreateCharacter, new CreateCharacterRequest(CharacterName, 0).Encode(), ct);
            frame = await WaitForFrameAsync(Opcode.CharacterList, TimeSpan.FromSeconds(10), ct);
            if (frame is null)
            {
                return false;
            }

            var created = CharacterListResponse.Parse(frame.Value.Body);
            var character = created.Characters.FirstOrDefault(c => c.Name == CharacterName)
                            ?? created.Characters.FirstOrDefault();
            if (character is null)
            {
                _log($"[{Label}] CHARACTER create rejected: {created.Notice} ({created.Code})");
                return false;
            }

            CharacterId = character.Id;
            _log($"[{Label}] CHARACTER created name={character.Name} id={character.Id} class={character.Class}");
            return true;
        }

        await SendAsync(Opcode.CreateCharacter, Array.Empty<byte>(), ct);
        frame = await WaitForFrameAsync(Opcode.CharacterList, TimeSpan.FromSeconds(10), ct);
        if (frame is null)
        {
            return false;
        }

        var list = CharacterListResponse.Parse(frame.Value.Body);
        var existing = list.Characters.FirstOrDefault();
        if (existing is null)
        {
            _log($"[{Label}] CHARACTER list empty ({list.Notice})");
            return false;
        }

        CharacterId = existing.Id;
        _log($"[{Label}] CHARACTER exists name={existing.Name} id={existing.Id} level={existing.Level}");
        return true;
    }

    public async Task<EnterWorldResult?> EnterAsync(CancellationToken ct)
    {
        await SendAsync(Opcode.EnterWorld, new EnterWorldRequest(CharacterId, _options.Channel).Encode(), ct);
        var frame = await WaitForFrameAsync(Opcode.EnterWorldResult, TimeSpan.FromSeconds(10), ct);
        if (frame is null)
        {
            return null;
        }

        var enter = EnterWorldResult.Parse(frame.Value.Body);
        if (enter.Success)
        {
            EntityId = enter.EntityId;
            CharacterId = enter.CharacterId;
        }

        return enter;
    }

    // ---------------------------------------------------------------- state

    public bool SeesEntity(int entityId) =>
        Last is { } snapshot && snapshot.Entities.Any(e => e.EntityId == entityId);

    public EntitySnapshot? SnapshotEntity(int entityId) =>
        Last?.Entities.FirstOrDefault(e => e.EntityId == entityId);

    public async Task<FrameMessage?> WaitForFrameAsync(Opcode opcode, TimeSpan timeout, CancellationToken ct)
    {
        var deadline = DateTime.UtcNow.Add(timeout);
        while (DateTime.UtcNow < deadline && !ct.IsCancellationRequested)
        {
            while (_inbox.Reader.TryRead(out var frame))
            {
                Observe(frame);
                if (frame.Opcode == opcode)
                {
                    return frame;
                }
            }

            await HandleRespawnAsync(ct);
            await Task.Delay(15, ct);
        }

        return null;
    }

    public async Task<CombatHit?> WaitForCombatAsync(int attackerId, int targetId, double sinceMs,
        TimeSpan timeout, CancellationToken ct)
    {
        var deadline = DateTime.UtcNow.Add(timeout);
        while (DateTime.UtcNow < deadline && !ct.IsCancellationRequested)
        {
            await DrainAsync(ct);
            var hit = Combats.LastOrDefault(c => c.Target == targetId && c.Attacker == attackerId && c.AtMs >= sinceMs);
            if (hit.AtMs >= sinceMs && hit.Target == targetId && hit.Attacker == attackerId)
            {
                return new CombatHit(hit.Dmg, hit.HpLeft, hit.Critical, hit.Killed, hit.AtMs);
            }

            await Task.Delay(15, ct);
        }

        return null;
    }

    public async Task<bool> WaitUntilAsync(TimeSpan timeout, Func<bool> condition, CancellationToken ct) =>
        await MeasureUntilAsync(timeout, condition, ct) >= 0;

    /// <summary>조건이 처음 참이 된 시각까지의 경과(ms)를 돌려준다. 시간 안에 참이 안 되면 -1.</summary>
    public async Task<double> MeasureUntilAsync(TimeSpan timeout, Func<bool> condition, CancellationToken ct)
    {
        var started = Stopwatch.GetTimestamp();
        while (true)
        {
            await DrainAsync(ct);
            if (condition())
            {
                return (Stopwatch.GetTimestamp() - started) * 1000.0 / Stopwatch.Frequency;
            }

            var elapsed = (Stopwatch.GetTimestamp() - started) * 1000.0 / Stopwatch.Frequency;
            if (elapsed >= timeout.TotalMilliseconds || ct.IsCancellationRequested)
            {
                return -1;
            }

            await Task.Delay(10, ct);
        }
    }

    private async Task DrainAsync(CancellationToken ct)
    {
        while (_inbox.Reader.TryRead(out var frame))
        {
            Observe(frame);
        }

        await HandleRespawnAsync(ct);
    }

    private async Task HandleRespawnAsync(CancellationToken ct)
    {
        if (!_needRespawn)
        {
            return;
        }

        _needRespawn = false;
        try
        {
            await SendAsync(Opcode.Respawn, Array.Empty<byte>(), ct);
            _log($"[{Label}] 사망 → 부활 요청");
        }
        catch (Exception)
        {
            // 연결이 끝난 뒤일 수 있다
        }
    }

    private void Observe(FrameMessage frame)
    {
        var at = NowMs();
        switch (frame.Opcode)
        {
            case Opcode.WorldSnapshot:
            {
                var snapshot = WorldSnapshot.Parse(frame.Body);
                Last = snapshot;
                LastSnapshotBytes = frame.Body.Length;
                SnapshotCount++;
                SnapshotBytesTotal += frame.Body.Length;
                var nearestMonster = snapshot.Entities
                    .Where(e => e.Kind == EntitySnapshot.KindMonster && e.Hp > 0)
                    .OrderBy(e => Math.Abs(e.X - snapshot.X) + Math.Abs(e.Y - snapshot.Y))
                    .FirstOrDefault();
                if (nearestMonster is not null)
                {
                    LastMonsterHint = (nearestMonster.EntityId, nearestMonster.Name, nearestMonster.X, nearestMonster.Y, at);
                }
                foreach (var evt in snapshot.Events)
                {
                    _events.Add((at, evt));
                }

                break;
            }

            case Opcode.EntityLeave:
            {
                var leave = EntityLeave.Parse(frame.Body);
                foreach (var id in leave.EntityIds)
                {
                    Leaves.Add((id, at));
                }

                _log($"[{Label}] ENTITY_LEAVE ids=[{string.Join(",", leave.EntityIds)}]");
                break;
            }

            case Opcode.EntityEnter:
            {
                var enter = EntityEnter.Parse(frame.Body);
                _log($"[{Label}] ENTITY_ENTER ids=[{string.Join(",", enter.Entities.Select(e => e.EntityId))}]");
                break;
            }

            case Opcode.ChatBroadcast:
            {
                var chat = ChatBroadcast.Parse(frame.Body);
                Chats.Add((chat.From, chat.Text, chat.Scope, at));
                _log($"[{Label}] CHAT({ChatScopes.Name(chat.Scope)}) {chat.From}: {chat.Text}");
                break;
            }

            case Opcode.ChatDelivered:
            {
                var chat = ChatDelivered.Parse(frame.Body);
                Chats.Add((chat.From, chat.Text, chat.Scope, at));
                _log($"[{Label}] CHAT_DELIVERED({ChatScopes.Name(chat.Scope)}) {chat.From}->{chat.To}: {chat.Text}");
                break;
            }

            case Opcode.CombatEvent:
            {
                var hit = CombatEvent.Parse(frame.Body);
                Combats.Add((hit.AttackerEntityId, hit.TargetEntityId, hit.Damage, hit.TargetHpLeft,
                    hit.Critical, hit.Killed, at));
                break;
            }

            case Opcode.DeathNotice:
            {
                Deaths++;
                _needRespawn = true;
                _log($"[{Label}] DEATH");
                break;
            }

            case Opcode.ErrorResult:
            {
                var error = ErrorResult.Parse(frame.Body);
                ErrorCount++;
                _log($"[{Label}] ERROR {error.Code} {error.Message} (related={error.RelatedOpcode})");
                break;
            }

            case Opcode.Pong:
                Pongs++;
                break;
        }
    }

    public async ValueTask DisposeAsync()
    {
        _readerCts?.Cancel();
        if (_conn is not null)
        {
            await _conn.DisposeAsync();
        }

        if (_reader is not null)
        {
            try
            {
                await _reader.WaitAsync(TimeSpan.FromSeconds(2));
            }
            catch (Exception)
            {
                // 이미 끝났거나 시간 초과
            }
        }
    }

    /// <summary>소켓만 닫는다(재접속 검증용). 로그인 토큰은 그대로 둔다.</summary>
    public async Task CloseAsync()
    {
        _readerCts?.Cancel();
        if (_conn is not null)
        {
            await _conn.DisposeAsync();
            _conn = null;
        }

        if (_reader is not null)
        {
            try
            {
                await _reader.WaitAsync(TimeSpan.FromSeconds(2));
            }
            catch (Exception)
            {
                // 이미 끝났거나 시간 초과
            }

            _reader = null;
        }

        _log($"[{Label}] CLOSE (소켓 종료)");
    }

    private static double NowMs() => Stopwatch.GetTimestamp() * 1000.0 / Stopwatch.Frequency;
}
