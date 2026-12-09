using System.Collections.Concurrent;
using Microsoft.EntityFrameworkCore;
using Eldarn.Persistence;
using Eldarn.Persistence.Entities;
using Eldarn.Protocol;
using Eldarn.Protocol.Messages;
using Eldarn.Server.Catalogs;
using Eldarn.Server.Social;

namespace Eldarn.Server;

/// <summary>Chat layers, block list, party and guild.</summary>
public sealed partial class GameCore
{
    private readonly ConcurrentDictionary<int, Party> _parties = new();
    private readonly ConcurrentDictionary<long, Party> _partyByCharacter = new();
    private readonly ConcurrentDictionary<long, PartyInvitation> _partyInvites = new();

    private readonly ConcurrentDictionary<long, GuildInvite> _guildInvites = new();

    private int _nextPartyId;

    // ---------------------------------------------------------------- chat

    public bool Chat(GameSession session, ChatRequestEx request)
    {
        if (!session.InWorld || session.Player is null)
        {
            SendError(session, ErrorCode.NotInWorld, Opcode.Chat);
            return false;
        }

        var nowMs = ServerMetrics.NowMs();
        if (session.ChatMutedUntilMs > nowMs)
        {
            SendError(session, ErrorCode.RateLimited, Opcode.Chat,
                $"도배 방지로 {(session.ChatMutedUntilMs - nowMs) / 1000.0:0}초 동안 채팅이 제한됩니다");
            return false;
        }

        if (!session.Limiter.TryAcquire("chat", _options.ChatPerSecond, _options.ChatPerSecond, nowMs))
        {
            SendError(session, ErrorCode.RateLimited, Opcode.Chat);
            return false;
        }

        var text = (request.Text ?? string.Empty).Trim();
        if (text.Length == 0)
        {
            return false;
        }

        if (text.StartsWith('/') && session.IsOperator)
        {
            _ = ExecuteGmCommandAsync(session, new GmCommandRequest(text));
            return true;
        }

        if (text.Length > 200)
        {
            text = text[..200];
        }

        // Spam guard: the same line three times within 10 seconds mutes chat for 15 seconds.
        if (string.Equals(text, session.LastChatText, StringComparison.Ordinal) && nowMs - session.LastChatAtMs < 10_000)
        {
            session.RepeatChatCount++;
        }
        else
        {
            session.RepeatChatCount = 1;
        }

        session.LastChatText = text;
        session.LastChatAtMs = nowMs;
        if (session.RepeatChatCount >= 3)
        {
            session.ChatMutedUntilMs = nowMs + 15_000;
            session.RepeatChatCount = 0;
            SendError(session, ErrorCode.RateLimited, Opcode.Chat, "같은 내용을 반복해 15초 채팅이 제한됩니다");
            return false;
        }

        var scope = request.Scope;
        var from = session.Player.Name;

        switch (scope)
        {
            case ChatScopes.Whisper:
            {
                var targetName = (request.Target ?? string.Empty).Trim();
                var target = FindSessionByName(targetName);
                if (target?.Player is null)
                {
                    Send(session, Opcode.ChatDelivered, new ChatDelivered(ChatScopes.System, "시스템", targetName,
                        $"'{targetName}' 님을 찾을 수 없습니다", nowMs).Encode());
                    return false;
                }

                if (target.BlockedNames.Contains(from))
                {
                    SendError(session, ErrorCode.TargetBlocked, Opcode.Chat, "상대가 귓속말을 받지 않습니다");
                    return false;
                }

                Send(session, Opcode.ChatDelivered, new ChatDelivered(ChatScopes.Whisper, from, target.Player.Name, text, nowMs).Encode());
                Send(target, Opcode.ChatDelivered, new ChatDelivered(ChatScopes.Whisper, from, target.Player.Name, text, nowMs).Encode());
                target.PendingEvents.Add($"[귓속말] {from}: {text}");
                return true;
            }

            case ChatScopes.Party:
            {
                var party = session.Party;
                if (party is null)
                {
                    SendError(session, ErrorCode.PartyNotFound, Opcode.Chat, "파티에 속해 있지 않습니다");
                    return false;
                }

                var payload = new ChatBroadcast(ChatScopes.Party, from, text, nowMs).Encode();
                foreach (var characterId in party.Members)
                {
                    var member = FindSessionByCharacter(characterId);
                    if (member is not null)
                    {
                        Send(member, Opcode.ChatBroadcast, payload);
                    }
                }

                return true;
            }

            case ChatScopes.Guild:
            {
                if (session.GuildId == 0)
                {
                    SendError(session, ErrorCode.NotInGuild, Opcode.Chat, "길드에 속해 있지 않습니다");
                    return false;
                }

                var payload = new ChatBroadcast(ChatScopes.Guild, from, text, nowMs).Encode();
                foreach (var member in _byAccount.Values.Where(s => s.InWorld && s.GuildId == session.GuildId))
                {
                    Send(member, Opcode.ChatBroadcast, payload);
                }

                return true;
            }

            case ChatScopes.Local:
            {
                BroadcastLocal(session, text, nowMs);
                return true;
            }

            default:
            {
                var broadcast = new ChatBroadcast(ChatScopes.Channel, from, text, nowMs);
                BroadcastToChannel(session.Player.Channel, broadcast);
                return true;
            }
        }
    }

    private void BroadcastLocal(GameSession session, string text, long nowMs)
    {
        var sender = session.Entity!;
        var payload = new ChatBroadcast(ChatScopes.Local, session.Player!.Name, text, nowMs).Encode();
        foreach (var other in _byAccount.Values)
        {
            if (!other.InWorld || other.Entity is null || other.Player?.Channel != session.Player.Channel)
            {
                continue;
            }

            if (other.Entity.DistanceTo(sender) > 20)
            {
                continue;
            }

            if (other.BlockedNames.Contains(session.Player.Name))
            {
                continue;
            }

            Send(other, Opcode.ChatBroadcast, payload);
        }
    }

    // ---------------------------------------------------------------- block list

    public async Task<BlockListResponse?> BlockListAsync(GameSession session, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.BlockList))
        {
            return null;
        }

        await using var db = new GameDbContext(_dbOptions);
        var names = await db.Blocks
            .Where(b => b.CharacterId == session.Player!.CharacterId)
            .OrderBy(b => b.BlockedName)
            .Select(b => b.BlockedName)
            .ToListAsync(ct);

        var response = new BlockListResponse(names);
        Send(session, Opcode.BlockListResult, response.Encode());
        return response;
    }

    public async Task<BlockListResponse?> BlockAddAsync(GameSession session, BlockRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.BlockAdd))
        {
            return null;
        }

        var name = (request.Name ?? string.Empty).Trim();
        if (name.Length == 0 || string.Equals(name, session.Player!.Name, StringComparison.Ordinal))
        {
            SendError(session, ErrorCode.BadRequest, Opcode.BlockAdd, "차단할 이름이 올바르지 않습니다");
            return null;
        }

        if (session.BlockedNames.Count >= 100)
        {
            SendError(session, ErrorCode.BadRequest, Opcode.BlockAdd, "차단 목록이 가득 찼습니다");
            return null;
        }

        await using var db = new GameDbContext(_dbOptions);
        var characterId = session.Player.CharacterId;
        if (!await db.Blocks.AnyAsync(b => b.CharacterId == characterId && b.BlockedName == name, ct))
        {
            db.Blocks.Add(new BlockEntry
            {
                CharacterId = characterId,
                BlockedName = name,
                CreatedAtUtc = DateTime.UtcNow,
            });
            await db.SaveChangesAsync(ct);
        }

        session.BlockedNames.Add(name);
        return await BlockListAsync(session, ct);
    }

    public async Task<BlockListResponse?> BlockRemoveAsync(GameSession session, BlockRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.BlockRemove))
        {
            return null;
        }

        var name = (request.Name ?? string.Empty).Trim();
        await using var db = new GameDbContext(_dbOptions);
        var row = await db.Blocks.FirstOrDefaultAsync(
            b => b.CharacterId == session.Player!.CharacterId && b.BlockedName == name, ct);
        if (row is not null)
        {
            db.Blocks.Remove(row);
            await db.SaveChangesAsync(ct);
        }

        session.BlockedNames.Remove(name);
        return await BlockListAsync(session, ct);
    }

    // ---------------------------------------------------------------- party

    public PartyResult? PartyCreate(GameSession session)
    {
        if (!RequireWorld(session, Opcode.PartyCreate))
        {
            return null;
        }

        if (session.Party is not null)
        {
            return PartyError(session, ErrorCode.BadRequest, "이미 파티에 속해 있습니다");
        }

        var party = new Party(Interlocked.Increment(ref _nextPartyId), session.Player!.CharacterId);
        party.SetSettings(LootRules.Sequential, _options.PartyShareRadius);
        _parties[party.Id] = party;
        _partyByCharacter[party.LeaderCharacterId] = party;
        session.Party = party;

        var info = BuildPartyInfo(party);
        Send(session, Opcode.PartyInfo, info.Encode());
        return new PartyResult(true, ErrorCode.None, "파티를 만들었습니다", info);
    }

    public PartyResult? PartyInvite(GameSession session, PartyInviteRequest request)
    {
        if (!RequireWorld(session, Opcode.PartyInvite))
        {
            return null;
        }

        var party = session.Party;
        if (party is null)
        {
            return PartyError(session, ErrorCode.PartyNotFound, "먼저 파티를 만들거나 초대받아야 합니다");
        }

        if (party.LeaderCharacterId != session.Player!.CharacterId)
        {
            return PartyError(session, ErrorCode.NotPartyLeader, "파티장만 초대할 수 있습니다");
        }

        if (party.IsFull)
        {
            return PartyError(session, ErrorCode.PartyFull, "파티 정원이 가득 찼습니다");
        }

        var targetName = (request.TargetName ?? string.Empty).Trim();
        var target = FindSessionByName(targetName);
        if (target?.Player is null)
        {
            return PartyError(session, ErrorCode.TargetNotFound, "대상을 찾을 수 없습니다");
        }

        if (target.Party is not null)
        {
            return PartyError(session, ErrorCode.BadRequest, "이미 파티에 속한 모험가입니다");
        }

        var invitation = new PartyInvitation(party.Id, session.Player.CharacterId, target.Player.CharacterId);
        _partyInvites[target.Player.CharacterId] = invitation;
        target.PendingPartyInvite = invitation;
        var notice = new PartyInviteNotice(party.Id, session.Player.Name, PartyInvitation.LifetimeSeconds);
        Send(target, Opcode.PartyInviteNotice, notice.Encode());
        target.PendingEvents.Add($"{session.Player.Name} 님의 파티 초대");

        return new PartyResult(true, ErrorCode.None, $"{target.Player.Name} 님에게 초대를 보냈습니다", BuildPartyInfo(party));
    }

    public PartyResult? PartyRespond(GameSession session, PartyRespondRequest request)
    {
        if (!RequireWorld(session, Opcode.PartyRespond))
        {
            return null;
        }

        if (!_partyInvites.TryRemove(session.Player!.CharacterId, out var invite) || invite.IsExpired)
        {
            return PartyError(session, ErrorCode.PartyNotFound, "대기 중인 초대가 없습니다");
        }

        if (!request.Accept)
        {
            var leader = FindSessionByCharacter(invite.FromCharacterId);
            if (leader is not null)
            {
                Send(leader, Opcode.ChatDelivered, new ChatDelivered(ChatScopes.System, "시스템", string.Empty,
                    $"{session.Player.Name} 님이 파티 초대를 거절했습니다", ServerMetrics.NowMs()).Encode());
            }

            return new PartyResult(true, ErrorCode.None, "초대를 거절했습니다", null);
        }

        if (!_parties.TryGetValue(invite.PartyId, out var party))
        {
            return PartyError(session, ErrorCode.PartyNotFound, "파티가 해체되었습니다");
        }

        if (!party.Add(session.Player.CharacterId))
        {
            return PartyError(session, ErrorCode.PartyFull, "파티 정원이 가득 찼습니다");
        }

        _partyByCharacter[session.Player.CharacterId] = party;
        session.Party = party;
        BroadcastPartyInfo(party);
        return new PartyResult(true, ErrorCode.None, "파티에 참가했습니다", BuildPartyInfo(party));
    }

    public PartyResult? PartyLeave(GameSession session)
    {
        if (!RequireWorld(session, Opcode.PartyLeave))
        {
            return null;
        }

        var party = session.Party;
        if (party is null)
        {
            return PartyError(session, ErrorCode.PartyNotFound, "파티에 속해 있지 않습니다");
        }

        RemoveFromParty(session, party, "탈퇴");
        return new PartyResult(true, ErrorCode.None, "파티에서 나왔습니다", null);
    }

    public PartyResult? PartyKick(GameSession session, PartyKickRequest request)
    {
        if (!RequireWorld(session, Opcode.PartyKick))
        {
            return null;
        }

        var party = session.Party;
        if (party is null)
        {
            return PartyError(session, ErrorCode.PartyNotFound, "파티에 속해 있지 않습니다");
        }

        if (party.LeaderCharacterId != session.Player!.CharacterId)
        {
            return PartyError(session, ErrorCode.NotPartyLeader, "파티장만 내보낼 수 있습니다");
        }

        var target = FindSessionByName(request.Name);
        if (target?.Player is null || !party.Contains(target.Player.CharacterId))
        {
            return PartyError(session, ErrorCode.TargetNotFound, "파티원을 찾을 수 없습니다");
        }

        RemoveFromParty(target, party, "파티장이 내보냈습니다");
        return new PartyResult(true, ErrorCode.None, $"{target.Player.Name} 님을 내보냈습니다", BuildPartyInfo(party));
    }

    public PartyResult? PartySettings(GameSession session, PartySettingsRequest request)
    {
        if (!RequireWorld(session, Opcode.PartySettings))
        {
            return null;
        }

        var party = session.Party;
        if (party is null)
        {
            return PartyError(session, ErrorCode.PartyNotFound, "파티에 속해 있지 않습니다");
        }

        if (party.LeaderCharacterId != session.Player!.CharacterId)
        {
            return PartyError(session, ErrorCode.NotPartyLeader, "파티장만 규칙을 바꿀 수 있습니다");
        }

        if (!LootRules.IsValid(request.LootRule))
        {
            return PartyError(session, ErrorCode.BadRequest, "아이템 규칙은 순차 또는 자유만 가능합니다");
        }

        party.SetSettings(request.LootRule, request.ShareRadius);
        var result = new PartyResult(true, ErrorCode.None,
            $"규칙 변경 · 아이템 {party.LootRule} · 분배 거리 {party.ShareRadius}", BuildPartyInfo(party));
        Send(session, Opcode.PartyResult, result.Encode());
        BroadcastPartyInfo(party);
        return result;
    }

    public void PartyInfo(GameSession session)
    {
        if (session.Party is null)
        {
            SendError(session, ErrorCode.PartyNotFound, Opcode.PartyCreate, "파티에 속해 있지 않습니다");
            return;
        }

        Send(session, Opcode.PartyInfo, BuildPartyInfo(session.Party).Encode());
    }

    private void RemoveFromParty(GameSession session, Party party, string reason)
    {
        party.Remove(session.Player!.CharacterId);
        _partyByCharacter.TryRemove(session.Player.CharacterId, out _);
        session.Party = null;

        Send(session, Opcode.PartyResult, new PartyResult(true, ErrorCode.None, $"파티 {reason}", null).Encode());

        if (party.Members.Count == 0)
        {
            _parties.TryRemove(party.Id, out _);
            return;
        }

        BroadcastPartyInfo(party);
        foreach (var characterId in party.Members)
        {
            var member = FindSessionByCharacter(characterId);
            if (member is not null)
            {
                member.PendingEvents.Add($"{session.Player.Name} 님이 파티 {reason}");
            }
        }
    }

    private PartyResult PartyError(GameSession session, ErrorCode code, string message)
    {
        SendError(session, code, Opcode.PartyCreate, message);
        var result = new PartyResult(false, code, message, null);
        Send(session, Opcode.PartyResult, result.Encode());
        return result;
    }

    internal PartyInfoResponse BuildPartyInfo(Party party)
    {
        var members = party.Members
            .Select(id => FindSessionByCharacter(id))
            .Where(s => s?.Player is not null)
            .Select(s => new PartyMemberInfo(s!.Entity?.Id ?? 0, s.Player!.CharacterId, s.Player.Name,
                s.Player.Level, s.Entity?.Hp ?? s.Player.Hp, s.Player.MaxHp))
            .ToList();

        var leaderEntity = FindSessionByCharacter(party.LeaderCharacterId)?.Entity?.Id ?? 0;
        return new PartyInfoResponse(party.Id, leaderEntity, party.LootRule, party.ShareRadius, members);
    }

    private void BroadcastPartyInfo(Party party)
    {
        var payload = BuildPartyInfo(party).Encode();
        foreach (var characterId in party.Members)
        {
            var member = FindSessionByCharacter(characterId);
            if (member is not null)
            {
                Send(member, Opcode.PartyInfo, payload);
            }
        }
    }

    private void LeavePartyOnDisconnect(GameSession session)
    {
        if (session.Party is null || session.Player is null)
        {
            return;
        }

        var party = session.Party;
        party.Remove(session.Player.CharacterId);
        _partyByCharacter.TryRemove(session.Player.CharacterId, out _);
        session.Party = null;

        if (party.Members.Count == 0)
        {
            _parties.TryRemove(party.Id, out _);
            return;
        }

        BroadcastPartyInfo(party);
    }

    // ---------------------------------------------------------------- guild

    public async Task<GuildResult?> GuildCreateAsync(GameSession session, GuildCreateRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.GuildCreate))
        {
            return null;
        }

        if (session.GuildId != 0)
        {
            return GuildError(session, ErrorCode.AlreadyInGuild, "이미 길드에 소속되어 있습니다", session.GuildId);
        }

        var name = (request.Name ?? string.Empty).Trim();
        if (name.Length < 2 || name.Length > 12)
        {
            return GuildError(session, ErrorCode.BadRequest, "길드 이름은 2~12자입니다", 0);
        }

        if (CharacterNameRules.ContainsBannedWord(name))
        {
            return GuildError(session, ErrorCode.BadRequest, "사용할 수 없는 단어가 포함되어 있습니다", 0);
        }

        var creationCost = _options.GuildCreationCost;
        if (session.Player!.Gold < creationCost)
        {
            return GuildError(session, ErrorCode.NotEnoughGold, $"길드 창설에 {creationCost} 골드가 필요합니다", 0);
        }

        await using var db = new GameDbContext(_dbOptions);
        if (await db.Guilds.AnyAsync(g => g.Name == name, ct))
        {
            return GuildError(session, ErrorCode.DuplicateGuildName, "이미 같은 이름의 길드가 있습니다", 0);
        }

        var guild = new Guild
        {
            Name = name,
            MasterCharacterId = session.Player.CharacterId,
            Level = 1,
            CreatedAtUtc = DateTime.UtcNow,
        };
        db.Guilds.Add(guild);
        await db.SaveChangesAsync(ct);

        db.GuildMembers.Add(new GuildMember
        {
            GuildId = guild.Id,
            CharacterId = session.Player.CharacterId,
            Rank = GuildRanks.Master,
            JoinedAtUtc = DateTime.UtcNow,
        });

        var character = await db.Characters.FirstAsync(c => c.Id == session.Player.CharacterId, ct);
        character.Guild = name;
        character.Gold -= creationCost;
        await db.SaveChangesAsync(ct);

        session.Player.Gold = character.Gold;
        session.GuildId = guild.Id;
        session.GuildName = guild.Name;
        session.GuildRank = GuildRanks.Master;

        await AuditAsync(session.AccountName, session.GmLevel, "guild_create", "guild", guild.Id.ToString(),
            guild.Name, "-", $"길드 창설 · 창설비 {creationCost}");

        var info = await BuildGuildInfoAsync(guild.Id, ct);
        if (info is not null)
        {
            Send(session, Opcode.GuildInfo, info.Encode());
        }

        var result = new GuildResult(true, ErrorCode.None, $"{name} 길드를 창설했습니다", guild.Id);
        Send(session, Opcode.GuildResult, result.Encode());
        return result;
    }

    public async Task<GuildResult?> GuildInviteAsync(GameSession session, GuildInviteRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.GuildInvite))
        {
            return null;
        }

        if (session.GuildId == 0)
        {
            return GuildError(session, ErrorCode.NotInGuild, "길드에 소속되어 있지 않습니다", 0);
        }

        if (session.GuildRank < GuildRanks.Officer)
        {
            return GuildError(session, ErrorCode.GuildPermissionDenied, "길드장·부길드장만 초대할 수 있습니다", session.GuildId);
        }

        var target = FindSessionByName((request.TargetName ?? string.Empty).Trim());
        if (target?.Player is null)
        {
            return GuildError(session, ErrorCode.TargetNotFound, "대상을 찾을 수 없습니다", session.GuildId);
        }

        if (target.GuildId != 0)
        {
            return GuildError(session, ErrorCode.AlreadyInGuild, "이미 길드에 소속된 모험가입니다", session.GuildId);
        }

        await using var db = new GameDbContext(_dbOptions);
        var members = await db.GuildMembers.CountAsync(m => m.GuildId == session.GuildId, ct);
        if (members >= _options.MaxGuildMembers)
        {
            return GuildError(session, ErrorCode.GuildFull, "길드 정원이 가득 찼습니다", session.GuildId);
        }

        _guildInvites[target.Player.CharacterId] = new GuildInvite(session.GuildId, session.GuildName, session.Player!.Name);
        Send(target, Opcode.GuildInviteNotice,
            new GuildInviteNotice(session.GuildName, session.Player.Name, GuildInvite.LifetimeSeconds).Encode());
        target.PendingGuildInviteId = session.GuildId;

        return new GuildResult(true, ErrorCode.None, $"{target.Player.Name} 님에게 길드 초대를 보냈습니다", session.GuildId);
    }

    public async Task<GuildResult?> GuildRespondAsync(GameSession session, GuildRespondRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.GuildRespond))
        {
            return null;
        }

        if (!_guildInvites.TryRemove(session.Player!.CharacterId, out var invite) || invite.IsExpired)
        {
            return GuildError(session, ErrorCode.GuildNotFound, "대기 중인 길드 초대가 없습니다", 0);
        }

        if (!request.Accept)
        {
            return new GuildResult(true, ErrorCode.None, "길드 초대를 거절했습니다", invite.GuildId);
        }

        await using var db = new GameDbContext(_dbOptions);
        var guild = await db.Guilds.FirstOrDefaultAsync(g => g.Id == invite.GuildId, ct);
        if (guild is null)
        {
            return GuildError(session, ErrorCode.GuildNotFound, "길드가 해체되었습니다", 0);
        }

        var members = await db.GuildMembers.CountAsync(m => m.GuildId == guild.Id, ct);
        if (members >= _options.MaxGuildMembers)
        {
            return GuildError(session, ErrorCode.GuildFull, "길드 정원이 가득 찼습니다", guild.Id);
        }

        db.GuildMembers.Add(new GuildMember
        {
            GuildId = guild.Id,
            CharacterId = session.Player.CharacterId,
            Rank = GuildRanks.Member,
            JoinedAtUtc = DateTime.UtcNow,
        });

        var character = await db.Characters.FirstAsync(c => c.Id == session.Player.CharacterId, ct);
        character.Guild = guild.Name;
        await db.SaveChangesAsync(ct);

        session.GuildId = guild.Id;
        session.GuildName = guild.Name;
        session.GuildRank = GuildRanks.Member;

        BroadcastGuildMessage(guild.Id, $"{session.Player.Name} 님이 길드에 가입했습니다");
        var info = await BuildGuildInfoAsync(guild.Id, ct);
        if (info is not null)
        {
            Send(session, Opcode.GuildInfo, info.Encode());
        }

        var result = new GuildResult(true, ErrorCode.None, $"{guild.Name} 길드에 가입했습니다", guild.Id);
        Send(session, Opcode.GuildResult, result.Encode());
        return result;
    }

    public async Task<GuildInfoResponse?> GuildInfoAsync(GameSession session, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.GuildInfoRequest))
        {
            return null;
        }

        if (session.GuildId == 0)
        {
            SendError(session, ErrorCode.NotInGuild, Opcode.GuildInfoRequest, "길드에 소속되어 있지 않습니다");
            return null;
        }

        var info = await BuildGuildInfoAsync(session.GuildId, ct);
        if (info is null)
        {
            return null;
        }

        Send(session, Opcode.GuildInfo, info.Encode());
        return info;
    }

    public async Task<GuildResult?> GuildLeaveAsync(GameSession session, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.GuildLeave))
        {
            return null;
        }

        if (session.GuildId == 0)
        {
            return GuildError(session, ErrorCode.NotInGuild, "길드에 소속되어 있지 않습니다", 0);
        }

        if (session.GuildRank == GuildRanks.Master)
        {
            return GuildError(session, ErrorCode.NotGuildMaster,
                "길드장은 탈퇴할 수 없습니다. 부길드장에게 위임하거나 길드를 해체하세요", session.GuildId);
        }

        await using var db = new GameDbContext(_dbOptions);
        var membership = await db.GuildMembers.FirstOrDefaultAsync(
            m => m.CharacterId == session.Player!.CharacterId, ct);
        if (membership is not null)
        {
            db.GuildMembers.Remove(membership);
        }

        var character = await db.Characters.FirstAsync(c => c.Id == session.Player!.CharacterId, ct);
        character.Guild = string.Empty;
        await db.SaveChangesAsync(ct);

        var guildId = session.GuildId;
        session.GuildId = 0;
        session.GuildName = string.Empty;
        session.GuildRank = 0;

        BroadcastGuildMessage(guildId, $"{session.Player!.Name} 님이 길드를 떠났습니다");
        var result = new GuildResult(true, ErrorCode.None, "길드에서 탈퇴했습니다", guildId);
        Send(session, Opcode.GuildResult, result.Encode());
        return result;
    }

    public async Task<GuildResult?> GuildKickAsync(GameSession session, GuildKickRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.GuildKick))
        {
            return null;
        }

        if (session.GuildId == 0)
        {
            return GuildError(session, ErrorCode.NotInGuild, "길드에 소속되어 있지 않습니다", 0);
        }

        if (session.GuildRank < GuildRanks.Officer)
        {
            return GuildError(session, ErrorCode.GuildPermissionDenied, "길드장·부길드장만 내보낼 수 있습니다", session.GuildId);
        }

        await using var db = new GameDbContext(_dbOptions);
        var target = await db.Characters.FirstOrDefaultAsync(c => c.Name == request.Name, ct);
        if (target is null)
        {
            return GuildError(session, ErrorCode.CharacterNotFound, "캐릭터를 찾을 수 없습니다", session.GuildId);
        }

        var membership = await db.GuildMembers.FirstOrDefaultAsync(
            m => m.CharacterId == target.Id && m.GuildId == session.GuildId, ct);
        if (membership is null)
        {
            return GuildError(session, ErrorCode.CharacterNotFound, "같은 길드원이 아닙니다", session.GuildId);
        }

        if (membership.Rank >= session.GuildRank && membership.Rank == GuildRanks.Master)
        {
            return GuildError(session, ErrorCode.GuildPermissionDenied, "길드장은 내보낼 수 없습니다", session.GuildId);
        }

        db.GuildMembers.Remove(membership);
        target.Guild = string.Empty;
        await db.SaveChangesAsync(ct);

        var kicked = FindSessionByCharacter(target.Id);
        if (kicked is not null)
        {
            kicked.GuildId = 0;
            kicked.GuildName = string.Empty;
            kicked.GuildRank = 0;
            Send(kicked, Opcode.GuildResult, new GuildResult(false, ErrorCode.GuildPermissionDenied,
                "길드에서 내보내졌습니다", session.GuildId).Encode());
        }

        BroadcastGuildMessage(session.GuildId, $"{target.Name} 님이 길드에서 내보내졌습니다");
        return new GuildResult(true, ErrorCode.None, $"{target.Name} 님을 내보냈습니다", session.GuildId);
    }

    public async Task<GuildResult?> GuildSetRankAsync(GameSession session, GuildSetRankRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.GuildSetRank))
        {
            return null;
        }

        if (session.GuildRank != GuildRanks.Master)
        {
            return GuildError(session, ErrorCode.NotGuildMaster, "길드장만 직위를 바꿀 수 있습니다", session.GuildId);
        }

        if (request.Rank > GuildRanks.Master)
        {
            return GuildError(session, ErrorCode.BadRequest, "알 수 없는 직위입니다", session.GuildId);
        }

        await using var db = new GameDbContext(_dbOptions);
        var target = await db.Characters.FirstOrDefaultAsync(c => c.Name == request.Name, ct);
        if (target is null)
        {
            return GuildError(session, ErrorCode.CharacterNotFound, "캐릭터를 찾을 수 없습니다", session.GuildId);
        }

        var membership = await db.GuildMembers.FirstOrDefaultAsync(
            m => m.CharacterId == target.Id && m.GuildId == session.GuildId, ct);
        if (membership is null)
        {
            return GuildError(session, ErrorCode.CharacterNotFound, "같은 길드원이 아닙니다", session.GuildId);
        }

        membership.Rank = request.Rank;
        var promotedSession = FindSessionByCharacter(target.Id);
        if (promotedSession is not null)
        {
            promotedSession.GuildRank = request.Rank;
        }

        if (request.Rank == GuildRanks.Master)
        {
            var master = await db.Guilds.FirstAsync(g => g.Id == session.GuildId, ct);
            master.MasterCharacterId = target.Id;
            var current = await db.GuildMembers.FirstOrDefaultAsync(
                m => m.CharacterId == session.Player!.CharacterId, ct);
            if (current is not null)
            {
                current.Rank = GuildRanks.Officer;
            }

            session.GuildRank = GuildRanks.Officer;
            var promoted = FindSessionByCharacter(target.Id);
            if (promoted is not null)
            {
                promoted.GuildRank = GuildRanks.Master;
            }
        }

        await db.SaveChangesAsync(ct);

        var info = await BuildGuildInfoAsync(session.GuildId, ct);
        if (info is not null)
        {
            foreach (var member in _byAccount.Values.Where(s => s.InWorld && s.GuildId == session.GuildId))
            {
                Send(member, Opcode.GuildInfo, info.Encode());
            }
        }

        return new GuildResult(true, ErrorCode.None,
            $"{target.Name} 님의 직위를 {GuildRanks.Name(request.Rank)}(으)로 바꿨습니다", session.GuildId);
    }

    public async Task<GuildResult?> GuildDepositAsync(GameSession session, GuildVaultRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.GuildDeposit))
        {
            return null;
        }

        if (session.GuildId == 0)
        {
            return GuildError(session, ErrorCode.NotInGuild, "길드에 소속되어 있지 않습니다", 0);
        }

        await using var db = new GameDbContext(_dbOptions);
        var guild = await db.Guilds.FirstAsync(g => g.Id == session.GuildId, ct);
        var details = new List<string>();

        if (request.Gold > 0)
        {
            if (session.Player!.Gold < request.Gold)
            {
                return GuildError(session, ErrorCode.NotEnoughGold, "골드가 부족합니다", session.GuildId);
            }

            session.Player.Gold -= request.Gold;
            guild.VaultGold += request.Gold;
            details.Add($"골드 +{request.Gold}");
        }

        if (request.EntryId > 0)
        {
            var entry = await FindEntryAsync(db, session.Player!.CharacterId, request.EntryId, ct);
            if (entry is null)
            {
                return GuildError(session, ErrorCode.ItemNotFound, "아이템을 찾을 수 없습니다", session.GuildId);
            }

            if (entry.EquipSlot.Length > 0)
            {
                return GuildError(session, ErrorCode.BadRequest, "장착 중인 장비는 맡길 수 없습니다", session.GuildId);
            }

            var count = Math.Clamp(request.Count <= 0 ? entry.Quantity : request.Count, 1, entry.Quantity);
            var item = await db.Items.FirstAsync(i => i.Id == entry.ItemId, ct);
            var stored = await db.GuildVault.FirstOrDefaultAsync(v => v.GuildId == guild.Id && v.ItemId == entry.ItemId, ct);
            if (stored is null)
            {
                db.GuildVault.Add(new GuildVaultEntry
                {
                    GuildId = guild.Id,
                    ItemId = entry.ItemId,
                    Quantity = count,
                    EnhanceLevel = entry.EnhanceLevel,
                    StoredAtUtc = DateTime.UtcNow,
                });
            }
            else
            {
                stored.Quantity += count;
            }

            entry.Quantity -= count;
            if (entry.Quantity <= 0)
            {
                db.Inventory.Remove(entry);
            }

            details.Add($"{item.Name} x{count}");
        }

        if (details.Count == 0)
        {
            return GuildError(session, ErrorCode.BadRequest, "맡길 골드나 아이템을 지정하세요", session.GuildId);
        }

        await db.SaveChangesAsync(ct);
        await AuditAsync(session.AccountName, session.GmLevel, "guild_deposit", "guild",
            guild.Id.ToString(), guild.Name, "-", string.Join(", ", details));
        BroadcastGuildMessage(guild.Id, $"{session.Player!.Name} 님이 길드 금고에 {string.Join(", ", details)} 을(를) 맡겼습니다");

        return new GuildResult(true, ErrorCode.None, $"길드 금고에 {string.Join(", ", details)} 맡김", guild.Id);
    }

    public async Task<GuildResult?> GuildWithdrawAsync(GameSession session, GuildVaultRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.GuildWithdraw))
        {
            return null;
        }

        if (session.GuildId == 0)
        {
            return GuildError(session, ErrorCode.NotInGuild, "길드에 소속되어 있지 않습니다", 0);
        }

        if (session.GuildRank < GuildRanks.Officer)
        {
            return GuildError(session, ErrorCode.GuildPermissionDenied, "길드 금고 출금은 길드장·부길드장만 가능합니다", session.GuildId);
        }

        await using var db = new GameDbContext(_dbOptions);
        var guild = await db.Guilds.FirstAsync(g => g.Id == session.GuildId, ct);
        var details = new List<string>();

        if (request.Gold > 0)
        {
            if (guild.VaultGold < request.Gold)
            {
                return GuildError(session, ErrorCode.NotEnoughGold, "길드 금고에 골드가 부족합니다", session.GuildId);
            }

            guild.VaultGold -= request.Gold;
            session.Player!.Gold += request.Gold;
            details.Add($"골드 +{request.Gold}");
        }

        if (request.EntryId > 0)
        {
            var stored = await db.GuildVault.FirstOrDefaultAsync(
                v => v.GuildId == guild.Id && v.Id == request.EntryId, ct);
            if (stored is null)
            {
                return GuildError(session, ErrorCode.ItemNotFound, "길드 금고에서 아이템을 찾을 수 없습니다", session.GuildId);
            }

            var item = await db.Items.FirstAsync(i => i.Id == stored.ItemId, ct);
            var count = Math.Clamp(request.Count <= 0 ? stored.Quantity : request.Count, 1, stored.Quantity);
            var (ok, code, message, _) = await AddItemAsync(db, session.Player!.CharacterId, item.Code, count, ct);
            if (!ok)
            {
                return GuildError(session, code, message, session.GuildId);
            }

            stored.Quantity -= count;
            if (stored.Quantity <= 0)
            {
                db.GuildVault.Remove(stored);
            }

            details.Add($"{item.Name} x{count}");
        }

        if (details.Count == 0)
        {
            return GuildError(session, ErrorCode.BadRequest, "찾을 골드나 아이템을 지정하세요", session.GuildId);
        }

        await db.SaveChangesAsync(ct);
        await AuditAsync(session.AccountName, session.GmLevel, "guild_withdraw", "guild",
            guild.Id.ToString(), guild.Name, "-", string.Join(", ", details));
        BroadcastGuildMessage(guild.Id, $"{session.Player!.Name} 님이 길드 금고에서 {string.Join(", ", details)} 을(를) 꺼냈습니다");

        return new GuildResult(true, ErrorCode.None, $"길드 금고에서 {string.Join(", ", details)} 꺼냄", guild.Id);
    }

    private async Task<GuildInfoResponse?> BuildGuildInfoAsync(long guildId, CancellationToken ct)
    {
        await using var db = new GameDbContext(_dbOptions);
        var guild = await db.Guilds.FirstOrDefaultAsync(g => g.Id == guildId, ct);
        if (guild is null)
        {
            return null;
        }

        var rows = await db.GuildMembers
            .Where(m => m.GuildId == guildId)
            .Join(db.Characters, m => m.CharacterId, c => c.Id, (m, c) => new { m, c })
            .OrderByDescending(x => x.m.Rank)
            .ThenBy(x => x.c.Name)
            .ToListAsync(ct);

        var members = rows.Select(r => new GuildMemberInfo(r.c.Id, r.c.Name, r.c.Level, r.m.Rank,
            FindSessionByCharacter(r.c.Id) is not null)).ToList();
        var masterName = rows.FirstOrDefault(r => r.c.Id == guild.MasterCharacterId)?.c.Name ?? string.Empty;

        return new GuildInfoResponse(ErrorCode.None, guild.Id, guild.Name, masterName, guild.Level,
            guild.VaultGold, guild.Mark, guild.Notice, members);
    }

    private void BroadcastGuildMessage(long guildId, string text)
    {
        var nowMs = ServerMetrics.NowMs();
        var payload = new ChatBroadcast(ChatScopes.Guild, "길드", text, nowMs).Encode();
        foreach (var member in _byAccount.Values.Where(s => s.InWorld && s.GuildId == guildId))
        {
            Send(member, Opcode.ChatBroadcast, payload);
        }
    }

    private GuildResult GuildError(GameSession session, ErrorCode code, string message, long guildId)
    {
        SendError(session, code, Opcode.GuildInfoRequest, message);
        var result = new GuildResult(false, code, message, guildId);
        Send(session, Opcode.GuildResult, result.Encode());
        return result;
    }
}

/// <summary>An outstanding guild invitation.</summary>
public sealed class GuildInvite
{
    public const int LifetimeSeconds = 30;

    public GuildInvite(long guildId, string guildName, string fromName)
    {
        GuildId = guildId;
        GuildName = guildName;
        FromName = fromName;
        ExpiresAt = DateTimeOffset.UtcNow.AddSeconds(LifetimeSeconds);
    }

    public long GuildId { get; }
    public string GuildName { get; }
    public string FromName { get; }
    public DateTimeOffset ExpiresAt { get; }

    public bool IsExpired => DateTimeOffset.UtcNow > ExpiresAt;
}
