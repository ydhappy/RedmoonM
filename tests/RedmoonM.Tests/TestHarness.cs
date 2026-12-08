using Xunit;
using System.Collections.Concurrent;
using Microsoft.Data.Sqlite;
using RedmoonM.Persistence;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server;
using RedmoonM.Server.Catalogs;
using RedmoonM.Server.Seeding;
using RedmoonM.Server.World;

namespace RedmoonM.Tests;

/// <summary>Captures frames instead of writing to a socket.</summary>
internal sealed class FakeTransport : ISessionTransport
{
    private readonly ConcurrentQueue<FrameMessage> _frames = new();

    public string RemoteEndPoint => "test://local";

    public bool Closed { get; private set; }

    public string CloseReason { get; private set; } = string.Empty;

    public IReadOnlyList<FrameMessage> Frames => _frames.ToArray();

    public ValueTask SendFrameAsync(ReadOnlyMemory<byte> frame, CancellationToken cancellationToken = default)
    {
        if (FrameCodec.TryReadFrame(frame.Span, out var message, out _, out _))
        {
            _frames.Enqueue(message);
        }

        return ValueTask.CompletedTask;
    }

    public void Close(string reason)
    {
        Closed = true;
        CloseReason = reason;
    }

    public int Count(Opcode opcode) => _frames.Count(f => f.Opcode == opcode);

    /// <summary>Last frame with the opcode, or null. (LastOrDefault on a struct queue would lie.)</summary>
    public FrameMessage? Last(Opcode opcode)
    {
        var matches = _frames.Where(f => f.Opcode == opcode).ToList();
        return matches.Count == 0 ? null : matches[^1];
    }

    public void Clear()
    {
        while (_frames.TryDequeue(out _))
        {
        }
    }
}

/// <summary>A GameCore on a throwaway SQLite file.</summary>
internal sealed class GameFixture : IDisposable
{
    /// <summary>
    /// The tests run against the real seed data: items, skills, classes, monsters, maps, experience
    /// curve and economy all come from seed/. A missing seed fails loudly instead of silently
    /// falling back, so drift between seed and server shows up here.
    /// </summary>
    static GameFixture()
    {
        SeedTestData.EnsureLoaded();
    }

    public GameFixture(IRandom? random = null, IEnumerable<MonsterTemplate>? templates = null, Action<ServerOptions>? configure = null)
    {
        DatabasePath = Path.Combine(Path.GetTempPath(), $"redmoon-test-{Guid.NewGuid():N}.db");
        DbOptions = GameDatabase.BuildOptions(DatabasePath);
        GameDatabase.Initialize(DbOptions, itemCatalog: ItemCatalog.ToItemRows().Concat(GameDatabase.DefaultItems()).ToList());

        Options = new ServerOptions
        {
            AllowAutoRegistration = true,
            ReconnectGraceSeconds = 60,
            StartingHp = 120,
            StartingMp = 60,
            TickRate = 20,
        };
        configure?.Invoke(Options);

        Core = new GameCore(DbOptions, Options, random ?? SharedRandom.Instance, null, templates);
    }

    public string DatabasePath { get; }

    public Microsoft.EntityFrameworkCore.DbContextOptions<GameDbContext> DbOptions { get; }

    public ServerOptions Options { get; }

    public GameCore Core { get; }

    public GameDbContext NewDbContext() => new(DbOptions);

    public void Dispose()
    {
        SqliteConnection.ClearAllPools();
        foreach (var suffix in new[] { string.Empty, "-wal", "-shm" })
        {
            try
            {
                File.Delete(DatabasePath + suffix);
            }
            catch (IOException)
            {
                // best effort
            }
        }
    }
}

internal static class Flow
{
    public static async Task<GameSession> LoginAsync(GameCore core, FakeTransport transport, string account = "tester01", string password = "password1")
    {
        var result = await core.LoginAsync(new LoginRequest(account, password, string.Empty), transport);
        Assert.True(result.Success, $"login failed: {result.Code} {result.Message}");
        var session = core.FindSessionByToken(result.SessionToken);
        Assert.NotNull(session);
        return session!;
    }

    public static async Task<long> CreateCharacterAsync(GameCore core, GameSession session, string name = "Tester")
    {
        var result = await core.CreateCharacterAsync(session, new CreateCharacterRequest(name, 0));
        Assert.Equal(ErrorCode.None, result.Code);
        var character = result.Characters.FirstOrDefault(c => c.Name == name);
        Assert.NotNull(character);
        return character!.Id;
    }

    public static async Task<GameSession> JoinAsync(GameCore core, FakeTransport transport, string account = "tester01", string character = "Tester", int channel = 0)
    {
        var session = await LoginAsync(core, transport, account);
        var characterId = await CreateCharacterAsync(core, session, character);
        var enter = await core.EnterWorldAsync(session, new EnterWorldRequest(characterId, channel));
        Assert.True(enter.Success, $"enter world failed: {enter.Code} {enter.Message}");
        return session;
    }

    /// <summary>Joins the world and gives the session an access level (as a GM account would have).</summary>
    public static async Task<GameSession> JoinAsOperatorAsync(GameCore core, FakeTransport transport,
        string account = "gm01", string character = "운영자", byte level = 2, int channel = 0)
    {
        var session = await JoinAsync(core, transport, account, character, channel);
        session.GmLevel = level;
        return session;
    }

    public static Entity NearestMonster(GameCore core, Entity player)
    {
        var monster = core.World.Entities
            .Where(e => e.Kind == EntityKind.Monster && e.IsAlive)
            .OrderBy(e => e.DistanceTo(player))
            .FirstOrDefault();
        Assert.NotNull(monster);
        return monster!;
    }
}


/// <summary>시드 로딩을 테스트 프로세스당 한 번만 수행한다.</summary>
internal static class SeedTestData
{
    private static readonly object Gate = new();
    private static bool _loaded;

    private static string _directory = string.Empty;

    /// <summary>
    /// 시드 폴더. 읽는 순간 로딩을 보장한다 — SeedMatchTests 처럼 GameFixture 없이 카탈로그를
    /// 직접 읽는 테스트가 실행 순서에 따라 빈 경로를 보던 문제를 막는다.
    /// </summary>
    public static string Directory
    {
        get
        {
            EnsureLoaded();
            return _directory;
        }

        private set => _directory = value;
    }

    public static void EnsureLoaded()
    {
        lock (Gate)
        {
            if (_loaded)
            {
                return;
            }

            var directory = SeedLoader.FindDirectory();
            if (directory is null)
            {
                throw new InvalidOperationException("seed/ 를 찾을 수 없습니다. 시드 없이 테스트를 돌리면 매칭이 검증되지 않습니다.");
            }

            var runtime = SeedWorld.ApplyFromDirectory(directory);
            if (runtime is null)
            {
                throw new InvalidOperationException($"seed 를 읽지 못했습니다: {directory}");
            }

            Directory = directory;
            _loaded = true;
        }
    }
}
