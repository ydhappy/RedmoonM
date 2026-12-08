using RedmoonM.Server.Buffs;
using RedmoonM.Server.Economy;
using RedmoonM.Server.Social;
using RedmoonM.Server.World;

namespace RedmoonM.Server;

/// <summary>Character values the session owns while the player is in the world.</summary>
public sealed class PlayerState
{
    public long CharacterId { get; init; }
    public string Name { get; init; } = string.Empty;
    public byte Class { get; init; }
    public int Level { get; set; } = 1;
    public int Exp { get; set; }
    public int Hp { get; set; }
    public int MaxHp { get; set; }
    public int Mp { get; set; }
    public int MaxMp { get; set; }
    public long Gold { get; set; }
    public int MapId { get; set; } = 1;
    public int Channel { get; set; }
    public int X { get; set; }
    public int Y { get; set; }

    // ---------------------------------------------------------------- 0.2.0
    public int Str { get; set; } = 10;
    public int Spr { get; set; } = 10;
    public int Dex { get; set; } = 10;
    public int Pow { get; set; } = 10;
    public int StatPoints { get; set; }
    public int Honor { get; set; }
    public int PvpKills { get; set; }
    public int PvpDeaths { get; set; }
    public int AttackPhysical { get; set; }
    public int AttackMagic { get; set; }
    public int Defense { get; set; }
    public int Accuracy { get; set; }
    public int Evasion { get; set; }

    /// <summary>레벨업당 최대 HP/MP 증가량(기존 설계 12/6, MVP 는 직업 growth.hp/mp).</summary>
    public int GrowthHp { get; set; } = 12;

    public int GrowthMp { get; set; } = 6;

    /// <summary>MVP: 치명타 확률 min(0.35, agi/400).</summary>
    public double CriticalChance { get; set; } = 0.15;

    /// <summary>MVP: attacksPerSec = baseAtkSpeed × 1.2.</summary>
    public double AttacksPerSecond { get; set; } = 1.2;

    public bool IsMagicUser =>
        Mvp.MvpProfile.Catalog?.Class(Class) is { } mvpClass
            ? mvpClass.Role is "magic" or "support"
            : Stats.StatFormulas.UsesMagic(Class);
}

/// <summary>One authenticated client connection and its world state.</summary>
public sealed class GameSession
{
    public Guid Id { get; } = Guid.NewGuid();

    /// <summary>Reconnect token handed to the client at login.</summary>
    public string Token { get; } = Guid.NewGuid().ToString("N");

    public long AccountId { get; init; }
    public string AccountName { get; init; } = string.Empty;

    public ISessionTransport Transport { get; set; } = null!;

    public DateTimeOffset ConnectedAt { get; } = DateTimeOffset.UtcNow;
    public DateTimeOffset LastSeen { get; set; } = DateTimeOffset.UtcNow;

    /// <summary>Id of the ClientLink that currently owns this session (one link at a time).</summary>
    public Guid LinkId { get; private set; }

    /// <summary>Closes the previous link when a resume rebinds the session to a new connection.</summary>
    public Action? LinkCleanup { get; private set; }

    public PlayerState? Player { get; set; }
    public Entity? Entity { get; set; }

    public RateLimiter Limiter { get; } = new();
    public List<string> PendingEvents { get; } = new();

    public bool InWorld => Entity is not null && Player is not null;

    public bool IsClosed { get; private set; }

    // ---------------------------------------------------------------- 0.2.0 state
    /// <summary>0 = player, 1 = GM, 2 = admin (accounts.GmLevel).</summary>
    public int GmLevel { get; set; }

    public bool IsOperator => GmLevel > 0;

    public HashSet<string> LearnedSkills { get; } = new(StringComparer.OrdinalIgnoreCase);

    /// <summary>Skill id → server time (ms) when it becomes castable again.</summary>
    public Dictionary<string, long> Cooldowns { get; } = new(StringComparer.OrdinalIgnoreCase);

    public List<ActiveEffect> Effects { get; } = new();

    public Party? Party { get; set; }

    public PartyInvitation? PendingPartyInvite { get; set; }

    public TradeSession? Trade { get; set; }

    public TradeInvite? PendingTradeInvite { get; set; }

    public long GuildId { get; set; }

    public string GuildName { get; set; } = string.Empty;

    public byte GuildRank { get; set; }

    public HashSet<string> BlockedNames { get; } = new(StringComparer.OrdinalIgnoreCase);

    public GuildInvite? PendingGuildInvite { get; set; }

    public long PendingGuildInviteId { get; set; }

    public bool Dead { get; set; }

    public long RespawnAtMs { get; set; }

    public string LastChatText { get; set; } = string.Empty;

    public long LastChatAtMs { get; set; }

    /// <summary>MVP: 마지막 기본 공격 시각(ms). 공격 속도 제한에 쓴다.</summary>
    public long LastAttackAtMs { get; set; }

    /// <summary>AOI: 이 세션이 마지막 스냅샷에서 알고 있던 엔티티 id 집합(진입/이탈 델타 계산용).</summary>
    public HashSet<int> AoiKnown { get; } = new();

    /// <summary>
    /// 이 세션이 마지막으로 DB에 쓴(또는 원자적 보상으로 읽어 온) 골드. 주기 저장이
    /// "관리자 콘솔이 바꿄 값인지"를 판단할 때 쓴다 — 사냥 보상이 저장에 덮어씌워지지 않게 한다(B5).
    /// </summary>
    public long LastPersistedGold { get; set; }

    /// <summary>
    /// AOI 세션 락(SV-05). 스냅샷 생성·관심영역 갱신·전송이 틱 루프와 입장/맵이동에서 동시에
    /// 일어나도 <see cref="AoiKnown"/>·<see cref="PendingEvents"/> 가 경쟁하지 않게 한다.
    /// </summary>
    public object AoiGate { get; } = new();

    /// <summary>
    /// 연결 수명 게이트(5-1). 전송 교체(<see cref="BindLink"/>)와 종료 처리
    /// (<see cref="GameCore.OnTransportClosed(GameSession, ISessionTransport?)"/>)가 같은 세션에서
    /// 겹치지 않게 한다.
    /// 소켓이 끊긴 직후의 resume 이 close 처리와 경합하면, 재부착에 성공한 세션을 뒤이어
    /// 진행된 close 처리가 다시 닫아 "성공 응답인데 모든 요청이 SessionExpired" 가 됐다.
    /// 잠금 순서: 이 게이트 → worldGate. worldGate 를 잡은 채 이 게이트를 잡는 경로는 없다.
    /// </summary>
    public object LifecycleGate { get; } = new();

    /// <summary>Set while the session is resumed but the character is not in the world yet.</summary>
    public bool NeedsReenterWorld { get; set; }

    public int RepeatChatCount { get; set; }

    public long ChatMutedUntilMs { get; set; }

    /// <summary>Buff/debuff modifiers folded into the derived stats (recomputed after any change).</summary>
    public int EffectAttackDelta { get; set; }

    public int EffectDefenseDelta { get; set; }

    public void Close() => IsClosed = true;

    /// <summary>
    /// Rebinds a dropped session to a new connection using its reconnect token. The old link (if it
    /// is still alive) is closed first so exactly one ClientLink stays attached to the session.
    /// </summary>
    public void Reattach(ISessionTransport transport) => BindLink(Guid.NewGuid(), transport, null);

    /// <summary>
    /// Binds the session to a link atomically: the previous link's cleanup runs before the new
    /// transport is installed, so two connections can never act on the same session at once.
    /// </summary>
    public void BindLink(Guid linkId, ISessionTransport transport, Action? cleanupOnReplace)
    {
        Action? previous;
        lock (LifecycleGate)
        {
            previous = LinkId != Guid.Empty && LinkId != linkId ? LinkCleanup : null;

            // 새 전송을 먼저 설치한다. 예전 링크 정리(소켓 닫기)를 먼저 부르면, 그 close 통지가
            // 동기로 돌아올 때 "아직 내 전송"으로 보여 이 세션을 월드에서 걷어낸다.
            LinkId = linkId;
            LinkCleanup = cleanupOnReplace;
            Transport = transport;
            LastSeen = DateTimeOffset.UtcNow;
            IsClosed = false;
        }

        previous?.Invoke();
    }

    /// <summary>Drops the link binding without touching the world state.</summary>
    public void UnbindLink(Guid linkId)
    {
        lock (LifecycleGate)
        {
            if (LinkId != linkId)
            {
                return;
            }

            LinkId = Guid.Empty;
            LinkCleanup = null;
        }
    }
}
