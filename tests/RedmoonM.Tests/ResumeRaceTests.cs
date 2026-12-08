using Microsoft.Data.Sqlite;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server;
using Xunit;

namespace RedmoonM.Tests;

/// <summary>
/// 회귀: 소켓이 끊긴 직후(수 ms) resume 하면 LoginResult 는 "세션을 이어갑니다"로 성공인데,
/// 그 연결의 모든 요청이 ERROR SessionExpired 로 거부되던 결함(5-1).
///
/// 원인: close 처리(<see cref="GameCore.OnTransportClosed(GameSession, ISessionTransport?)"/>)가
/// transport 소유권을 확인한 뒤 DB 저장·월드 퇴장·<see cref="GameSession.Close"/> 를 이어서
/// 수행하는데, 그 사이 새 연결의 resume 이 같은 세션을 재부착해 성공을 돌려준다. 곧이어 진행된
/// close 처리가 방금 되살린 세션을 다시 닫고(_byAccount 에서도 제거) 버리므로, 클라이언트는
/// 성공 응답을 받고도 쓸 수 없는 세션을 들고 있게 된다. ClientLink.RequireSession 은
/// session.IsClosed 이면 SessionExpired 를 돌려준다(운영 로그의 "먼저 로그인해 주세요").
///
/// 그래서 여기서는 "성공 = 바로 쓸 수 있음"을 IsClosed 와 다음 요청(EnterWorld/Move) 수용으로
/// 검증한다.
/// </summary>
public class ResumeRaceTests
{
    private static async Task<(GameSession Session, long CharacterId)> EnterAsync(
        GameCore core, ISessionTransport transport, string account, string character)
    {
        var login = await core.LoginAsync(new LoginRequest(account, "password1", string.Empty), transport);
        Assert.True(login.Success, login.Message);
        var session = core.FindSessionByToken(login.SessionToken)!;

        var created = await core.CreateCharacterAsync(session, new CreateCharacterRequest(character, 0));
        var characterId = created.Characters.Single(c => c.Name == character).Id;
        var enter = await core.EnterWorldAsync(session, new EnterWorldRequest(characterId, 0));
        Assert.True(enter.Success, enter.Message);
        return (session, characterId);
    }

    /// <summary>
    /// resume 이 성공을 돌려줬다면 그 세션은 즉시 쓸 수 있어야 한다: 닫혀 있으면 안 되고,
    /// 클라이언트가 보내는 다음 요청(월드 진입이 필요하면 EnterWorld, 이어서 Move)이 수용되어야 한다.
    /// </summary>
    private static async Task AssertResumeGaveAUsableSessionAsync(GameCore core, GameSession session,
        long characterId, ISessionTransport transport, string label)
    {
        Assert.False(session.IsClosed, $"{label}: resume succeeded but the session is closed (SessionExpired for every request)");

        if (!session.InWorld)
        {
            var enter = await core.EnterWorldAsync(session, new EnterWorldRequest(characterId, 0));
            Assert.True(enter.Success, $"{label}: enter world after resume failed: {enter.Code} {enter.Message}");
        }

        Assert.True(session.InWorld, $"{label}: session is not in the world after a successful resume");

        var x = session.Entity!.X + 1;
        var y = session.Entity.Y;
        var moved = core.ValidateMove(session, new MoveRequest(x, y, 1));
        Assert.NotNull(moved);

        // OnTransportClosed 가 _byAccount/_byCharacter 에서 지운 세션이 다시 등록되어
        // 틱 루프가 스냅샷을 보낼 수 있어야 한다(지워진 채면 화면이 얼어붙는다).
        Assert.Same(session, core.FindSessionByAccount(session.AccountId));
        Assert.Same(session, core.FindSessionByCharacter(characterId));
    }

    /// <summary>
    /// 재현 경로 그대로: close 처리를 백그라운드에서 시작하고 곧바로(--resume-delay-ms 0) resume 한다.
    /// 수정 전에는 close 처리가 확인을 통과한 뒤 계속 진행되어 방금 재부착된 세션을 닫았다.
    /// </summary>
    [Fact]
    public async Task Resume_right_after_close_leaves_a_session_the_next_request_is_accepted_on()
    {
        using var fixture = new GameFixture();

        for (var round = 1; round <= 5; round++)
        {
            var account = $"racer{round:00}";
            var firstTransport = new FakeTransport();
            var (session, characterId) = await EnterAsync(fixture.Core, firstTransport, account, $"경합{round}");

            // 소켓이 끊긴 순간: close 처리는 DB 저장(수 ms)을 하느라 아직 끝나지 않았다.
            var closing = Task.Run(() => fixture.Core.OnTransportClosed(session, firstTransport));

            var secondTransport = new FakeTransport();
            var resumed = await fixture.Core.LoginAsync(
                new LoginRequest(account, string.Empty, session.Token), secondTransport);

            await closing;

            Assert.True(resumed.Success, $"round {round}: resume failed: {resumed.Code} {resumed.Message}");
            Assert.Equal(session.Token, resumed.SessionToken);
            await AssertResumeGaveAUsableSessionAsync(fixture.Core, session, characterId, secondTransport,
                $"round {round}");

            // 끊긴 소켓의 close 가 늦게 도착해도 재부착된 세션을 건드리면 안 된다(중복 방어).
            fixture.Core.OnTransportClosed(session, firstTransport);
            await AssertResumeGaveAUsableSessionAsync(fixture.Core, session, characterId, secondTransport,
                $"round {round} (late close)");
        }
    }

    /// <summary>
    /// 같은 경합을 결정론적으로: DB 쓰기 락을 잡아 close 처리의 PersistBeforeLeaving 을 세워 두고
    /// 그 사이 resume 한다. close 처리는 확인을 이미 통과한 상태로 계속 살아 있다.
    /// </summary>
    [Fact]
    public async Task Resume_while_the_close_is_persisting_still_gives_a_usable_session()
    {
        using var fixture = new GameFixture();
        var firstTransport = new FakeTransport();
        var (session, characterId) = await EnterAsync(fixture.Core, firstTransport, "racerwin", "저장경합");

        var writeLock = new SqliteConnectionStringBuilder
        {
            DataSource = fixture.DatabasePath,
            Cache = SqliteCacheMode.Shared,
            Pooling = false,
            DefaultTimeout = 10,
        }.ToString();

        await using var blocker = new SqliteConnection(writeLock);
        await blocker.OpenAsync();
        await using (var begin = blocker.CreateCommand())
        {
            begin.CommandText = "BEGIN IMMEDIATE;";
            await begin.ExecuteNonQueryAsync();
        }

        try
        {
            // close 처리는 전송 확인을 통과하고 DB 저장에서 멈춘다.
            var closingWatch = System.Diagnostics.Stopwatch.StartNew();
            var closing = Task.Run(() => fixture.Core.OnTransportClosed(session, firstTransport));
            await Task.Delay(300);

            var secondTransport = new FakeTransport();
            var resume = Task.Run(() => fixture.Core.LoginAsync(
                new LoginRequest("racerwin", string.Empty, session.Token), secondTransport));

            await Task.Delay(300);

            // 저장 락을 풀면 close 처리가 끝까지 진행된다(수정 전에는 이때 재부착된 세션을 닫았다).
            await using (var commit = blocker.CreateCommand())
            {
                commit.CommandText = "COMMIT;";
                await commit.ExecuteNonQueryAsync();
            }

            var resumed = await resume;
            await closing;

            // 이 시나리오가 실제로 "close 처리 도중 resume" 창을 만들었는지 확인한다(아니면
            // 이 테스트는 조용히 무의미해진다).
            Assert.True(closingWatch.Elapsed >= TimeSpan.FromMilliseconds(450),
                $"close 처리가 저장 락에 막히지 않았다: {closingWatch.ElapsedMilliseconds}ms");

            Assert.True(resumed.Success, $"{resumed.Code} {resumed.Message}");
            await AssertResumeGaveAUsableSessionAsync(fixture.Core, session, characterId, secondTransport,
                "while persisting");
        }
        finally
        {
            SqliteConnection.ClearAllPools();
        }
    }

    /// <summary>닫히는 즉시 close 를 알려 오는 전송(TCP 계열 구현이 이렇게 동작할 수 있다).</summary>
    private sealed class CallbackTransport : ISessionTransport
    {
        private readonly Action _onClose;

        public CallbackTransport(Action onClose) => _onClose = onClose;

        public string RemoteEndPoint => "test://callback";

        public bool Closed { get; private set; }

        public ValueTask SendFrameAsync(ReadOnlyMemory<byte> frame, CancellationToken cancellationToken = default) =>
            ValueTask.CompletedTask;

        public void Close(string reason)
        {
            if (Closed)
            {
                return;
            }

            Closed = true;
            _onClose();
        }
    }

    /// <summary>
    /// resume 이 예전 링크를 정리하는 도중(전송 교체 시점) 그 링크가 close 를 동기로 알려 와도
    /// 새 연결의 세션을 훔쳐 보지 못해야 한다. 교체 전에 정리를 부르면 close 처리가 "아직 내 전송"
    /// 으로 판단해 재부착 도중의 세션을 월드에서 빼 버린다.
    /// </summary>
    [Fact]
    public async Task Resume_that_retires_a_link_which_reports_its_close_synchronously_keeps_the_world_entry()
    {
        using var fixture = new GameFixture();
        var (session, characterId) = await EnterAsync(fixture.Core, new FakeTransport(), "racesync", "동기종료");

        CallbackTransport? oldTransport = null;
        oldTransport = new CallbackTransport(() => fixture.Core.OnTransportClosed(session, oldTransport));
        var linkId = Guid.NewGuid();
        fixture.Core.BindLink(session, linkId, oldTransport, () => oldTransport!.Close("세션 이전"));

        var newTransport = new FakeTransport();
        var resumed = await fixture.Core.LoginAsync(
            new LoginRequest("racesync", string.Empty, session.Token), newTransport);

        Assert.True(resumed.Success, $"{resumed.Code} {resumed.Message}");
        Assert.True(session.InWorld, "재부착 중 예전 링크의 close 가 월드 진입을 걷어냈다");
        await AssertResumeGaveAUsableSessionAsync(fixture.Core, session, characterId, newTransport, "sync close");
    }
}
