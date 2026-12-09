using System.Collections.Concurrent;
using Microsoft.EntityFrameworkCore;
using Eldarn.Persistence;
using Eldarn.Persistence.Entities;
using Eldarn.Protocol;
using Eldarn.Protocol.Messages;
using Eldarn.Server.Catalogs;
using Eldarn.Server.Economy;

namespace Eldarn.Server;

/// <summary>Mail, 1:1 trade, NPC shops and NPC dialogue.</summary>
public sealed partial class GameCore
{
    private readonly ConcurrentDictionary<int, TradeSession> _trades = new();
    private readonly ConcurrentDictionary<long, TradeSession> _tradeByCharacter = new();
    private readonly ConcurrentDictionary<long, TradeInvite> _tradeInvites = new();
    private int _nextTradeId;

    // ---------------------------------------------------------------- mail

    public async Task<MailListResponse?> MailListAsync(GameSession session, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.MailList))
        {
            return null;
        }

        await using var db = new GameDbContext(_dbOptions);
        var characterId = session.Player!.CharacterId;
        var rows = await db.Mail
            .Where(m => m.CharacterId == characterId)
            .OrderByDescending(m => m.Id)
            .Take(_options.MaxMailbox)
            .Join(db.Items, m => m.ItemId, item => item.Id, (m, item) => new { m, item })
            .ToListAsync(ct);

        var now = DateTime.UtcNow;
        var unread = rows.Count(r => !r.m.IsRead);
        var mails = rows.Select(r =>
        {
            var expired = r.m.ExpiresAtUtc is not null && r.m.ExpiresAtUtc <= now;
            var seconds = r.m.ExpiresAtUtc is null ? -1 : (long)Math.Max(0, (r.m.ExpiresAtUtc.Value - now).TotalSeconds);
            return new MailSummary(r.m.Id, r.m.Subject, r.m.SentBy, r.m.Gold, r.item?.Code ?? string.Empty,
                r.item?.Name ?? string.Empty, r.m.ItemQuantity, r.m.IsRead, r.m.IsClaimed, expired, seconds);
        }).ToList();

        var response = new MailListResponse(ErrorCode.None, unread, _options.MaxMailbox, mails);
        Send(session, Opcode.MailListResult, response.Encode());
        return response;
    }

    public async Task<MailContent?> MailReadAsync(GameSession session, MailIdRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.MailRead))
        {
            return null;
        }

        await using var db = new GameDbContext(_dbOptions);
        var mail = await db.Mail.FirstOrDefaultAsync(
            m => m.Id == request.MailId && m.CharacterId == session.Player!.CharacterId, ct);
        if (mail is null)
        {
            SendError(session, ErrorCode.MailNotFound, Opcode.MailRead);
            return null;
        }

        mail.IsRead = true;
        await db.SaveChangesAsync(ct);

        var item = mail.ItemId is null ? null : await db.Items.FirstOrDefaultAsync(i => i.Id == mail.ItemId, ct);
        var attachments = item is null
            ? Array.Empty<MailAttachment>()
            : new[] { new MailAttachment(item.Code, item.Name, Math.Max(1, mail.ItemQuantity)) };
        var content = new MailContent(mail.Id, mail.Subject, mail.SentBy, ToUnixMs(mail.CreatedAtUtc), mail.Body,
            mail.Gold, attachments, mail.IsClaimed);
        Send(session, Opcode.MailResult, new MailResult(true, ErrorCode.None, mail.Subject, mail.Id, 0, string.Empty, 0).Encode());
        Send(session, Opcode.MailContent, content.Encode());
        return content;
    }

    /// <summary>SQLite hands the column back without a Kind; the value was written as UTC.</summary>
    private static long ToUnixMs(DateTime utc) =>
        new DateTimeOffset(DateTime.SpecifyKind(utc, DateTimeKind.Utc)).ToUnixTimeMilliseconds();

    public async Task<MailResult?> MailClaimAsync(GameSession session, MailIdRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.MailClaim))
        {
            return null;
        }

        await using var db = new GameDbContext(_dbOptions);
        var mail = await db.Mail.FirstOrDefaultAsync(
            m => m.Id == request.MailId && m.CharacterId == session.Player!.CharacterId, ct);
        if (mail is null)
        {
            return MailFail(session, ErrorCode.MailNotFound, "우편을 찾을 수 없습니다", request.MailId);
        }

        if (mail.IsClaimed)
        {
            return MailFail(session, ErrorCode.MailAlreadyClaimed, "이미 수령한 우편입니다", mail.Id);
        }

        if (mail.ExpiresAtUtc is not null && mail.ExpiresAtUtc <= DateTime.UtcNow)
        {
            return MailFail(session, ErrorCode.MailExpired, "만료된 우편입니다", mail.Id);
        }

        var itemCode = string.Empty;
        if (mail.Gold > 0)
        {
            session.Player!.Gold += mail.Gold;
        }

        if (mail.ItemId is not null)
        {
            var item = await db.Items.FirstAsync(i => i.Id == mail.ItemId, ct);
            var (ok, code, message, _) = await AddItemAsync(db, session.Player!.CharacterId, item.Code,
                Math.Max(1, mail.ItemQuantity), ct);
            if (!ok)
            {
                return MailFail(session, code, message, mail.Id);
            }

            itemCode = item.Code;
        }

        mail.IsClaimed = true;
        mail.IsRead = true;
        await db.SaveChangesAsync(ct);

        var result = new MailResult(true, ErrorCode.None, "우편을 수령했습니다", mail.Id, mail.Gold, itemCode, mail.ItemQuantity);
        Send(session, Opcode.MailResult, result.Encode());
        await SendInventoryUpdate(session, db, $"{mail.Subject} 수령", ct);
        return result;
    }

    public async Task<MailResult?> MailDeleteAsync(GameSession session, MailIdRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.MailDelete))
        {
            return null;
        }

        await using var db = new GameDbContext(_dbOptions);
        var mail = await db.Mail.FirstOrDefaultAsync(
            m => m.Id == request.MailId && m.CharacterId == session.Player!.CharacterId, ct);
        if (mail is null)
        {
            return MailFail(session, ErrorCode.MailNotFound, "우편을 찾을 수 없습니다", request.MailId);
        }

        if (!mail.IsClaimed && (mail.Gold > 0 || mail.ItemId is not null))
        {
            return MailFail(session, ErrorCode.BadRequest, "첨부를 먼저 수령해야 삭제할 수 있습니다", mail.Id);
        }

        db.Mail.Remove(mail);
        await db.SaveChangesAsync(ct);
        var result = new MailResult(true, ErrorCode.None, "우편을 삭제했습니다", mail.Id, 0, string.Empty, 0);
        Send(session, Opcode.MailResult, result.Encode());
        return result;
    }

    /// <summary>Player-to-player mail. The attachment leaves the sender's bag immediately.</summary>
    public async Task<MailResult?> MailSendAsync(GameSession session, MailSendRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.MailSend))
        {
            return null;
        }

        var toName = (request.ToName ?? string.Empty).Trim();
        var subject = (request.Subject ?? string.Empty).Trim();
        if (toName.Length == 0 || subject.Length == 0)
        {
            return MailFail(session, ErrorCode.BadRequest, "받는 사람과 제목을 입력하세요", 0);
        }

        if (subject.Length > 60)
        {
            subject = subject[..60];
        }

        if (request.Gold < 0)
        {
            return MailFail(session, ErrorCode.BadRequest, "골드 값이 올바르지 않습니다", 0);
        }

        await using var db = new GameDbContext(_dbOptions);
        var target = await db.Characters.FirstOrDefaultAsync(c => c.Name == toName && c.DeletedAtUtc == null, ct);
        if (target is null)
        {
            return MailFail(session, ErrorCode.CharacterNotFound, "받는 캐릭터를 찾을 수 없습니다", 0);
        }

        var mailbox = await db.Mail.CountAsync(m => m.CharacterId == target.Id, ct);
        if (mailbox >= _options.MaxMailbox)
        {
            return MailFail(session, ErrorCode.MailboxFull, "상대의 우편함이 가득 찼습니다", 0);
        }

        if (request.Gold > 0)
        {
            if (session.Player!.Gold < request.Gold)
            {
                return MailFail(session, ErrorCode.NotEnoughGold, "골드가 부족합니다", 0);
            }

            session.Player.Gold -= request.Gold;
        }

        long? itemId = null;
        var quantity = 0;
        if (!string.IsNullOrWhiteSpace(request.ItemCode))
        {
            var code = request.ItemCode.Trim();
            var item = await db.Items.FirstOrDefaultAsync(i => i.Code == code, ct);
            if (item is null)
            {
                return MailFail(session, ErrorCode.ItemNotFound, "아이템을 찾을 수 없습니다", 0);
            }

            quantity = Math.Clamp(request.Quantity <= 0 ? 1 : request.Quantity, 1, 999);
            var removed = await RemoveItemAsync(db, session.Player!.CharacterId, code, quantity, ct);
            if (!removed)
            {
                return MailFail(session, ErrorCode.NotEnoughItem, "아이템이 부족합니다", 0);
            }

            itemId = item.Id;
        }

        var mail = new Mail
        {
            CharacterId = target.Id,
            Subject = subject,
            Body = request.Body ?? string.Empty,
            ItemId = itemId,
            ItemQuantity = quantity,
            Gold = request.Gold,
            SentBy = session.Player!.Name,
            CreatedAtUtc = DateTime.UtcNow,
            ExpiresAtUtc = DateTime.UtcNow.AddDays(_options.MailExpiryDays),
        };

        db.Mail.Add(mail);
        await db.SaveChangesAsync(ct);

        var result = new MailResult(true, ErrorCode.None, $"{target.Name} 님에게 우편을 보냈습니다", mail.Id,
            request.Gold, request.ItemCode ?? string.Empty, quantity);
        Send(session, Opcode.MailResult, result.Encode());
        await SendInventoryUpdate(session, db, "우편 발송", ct);

        var receiver = FindSessionByCharacter(target.Id);
        receiver?.PendingEvents.Add($"[우편] {session.Player.Name}: {subject}");
        return result;
    }

    private MailResult MailFail(GameSession session, ErrorCode code, string message, long mailId)
    {
        SendError(session, code, Opcode.MailClaim, message);
        var result = new MailResult(false, code, message, mailId, 0, string.Empty, 0);
        Send(session, Opcode.MailResult, result.Encode());
        return result;
    }

    // ---------------------------------------------------------------- trade

    public async Task<TradeResult?> TradeRequestAsync(GameSession session, TradeRequestRequest request)
    {
        if (!RequireWorld(session, Opcode.TradeRequest))
        {
            return null;
        }

        if (session.Trade is not null)
        {
            return TradeFail(session, ErrorCode.TradeBusy, "이미 거래 중입니다");
        }

        var target = FindSessionByName((request.TargetName ?? string.Empty).Trim());
        if (target?.Player is null)
        {
            return TradeFail(session, ErrorCode.TargetNotFound, "대상을 찾을 수 없습니다");
        }

        if (target.Trade is not null)
        {
            return TradeFail(session, ErrorCode.TradeBusy, "상대가 이미 거래 중입니다");
        }

        _tradeInvites[target.Player.CharacterId] = new TradeInvite(session.Player!.CharacterId, target.Player.CharacterId);
        Send(target, Opcode.TradeInviteNotice, new TradeInviteNotice(session.Player.Name, TradeInvite.LifetimeSeconds).Encode());
        target.PendingEvents.Add($"{session.Player.Name} 님의 거래 요청");

        var result = new TradeResult(true, ErrorCode.None, $"{target.Player.Name} 님에게 거래를 요청했습니다");
        Send(session, Opcode.TradeResult, result.Encode());
        await Task.CompletedTask;
        return result;
    }

    public Task<TradeResult?> TradeRespondAsync(GameSession session, TradeRespondRequest request)
    {
        if (!RequireWorld(session, Opcode.TradeRespond))
        {
            return Task.FromResult<TradeResult?>(null);
        }

        if (!_tradeInvites.TryRemove(session.Player!.CharacterId, out var invite) || invite.IsExpired)
        {
            return Task.FromResult<TradeResult?>(TradeFail(session, ErrorCode.TradeNotOpen, "대기 중인 거래 요청이 없습니다"));
        }

        if (!request.Accept)
        {
            var requester = FindSessionByCharacter(invite.FromCharacterId);
            if (requester is not null)
            {
                Send(requester, Opcode.TradeResult, new TradeResult(true, ErrorCode.None,
                    $"{session.Player.Name} 님이 거래를 거절했습니다").Encode());
            }

            return Task.FromResult<TradeResult?>(new TradeResult(true, ErrorCode.None, "거래를 거절했습니다"));
        }

        var other = FindSessionByCharacter(invite.FromCharacterId);
        if (other?.Player is null || !other.InWorld)
        {
            return Task.FromResult<TradeResult?>(TradeFail(session, ErrorCode.TargetNotFound, "상대가 접속 중이 아닙니다"));
        }

        if (session.Trade is not null || other.Trade is not null)
        {
            return Task.FromResult<TradeResult?>(TradeFail(session, ErrorCode.TradeBusy, "이미 거래 중입니다"));
        }

        var trade = new TradeSession(Interlocked.Increment(ref _nextTradeId),
            other.Player.CharacterId, other.Entity!.Id, session.Player.CharacterId, session.Entity!.Id);
        _trades[trade.Id] = trade;
        _tradeByCharacter[other.Player.CharacterId] = trade;
        _tradeByCharacter[session.Player.CharacterId] = trade;
        other.Trade = trade;
        session.Trade = trade;

        SendTradeState(other, trade);
        SendTradeState(session, trade);

        var opened = new TradeResult(true, ErrorCode.None, "거래가 시작되었습니다");
        Send(session, Opcode.TradeResult, opened.Encode());
        return Task.FromResult<TradeResult?>(opened);
    }

    public async Task<TradeResult?> TradeOfferAsync(GameSession session, TradeOfferRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.TradeOfferRequest))
        {
            return null;
        }

        var trade = session.Trade;
        if (trade is null || trade.Completed)
        {
            return TradeFail(session, ErrorCode.TradeNotOpen, "진행 중인 거래가 없습니다");
        }

        await using var db = new GameDbContext(_dbOptions);
        var characterId = session.Player!.CharacterId;
        var stacks = new List<TradeStack>();

        foreach (var item in request.Items)
        {
            var entry = await FindEntryAsync(db, characterId, item.EntryId, ct);
            if (entry is null)
            {
                return TradeFail(session, ErrorCode.ItemNotFound, "거래할 아이템을 찾을 수 없습니다");
            }

            if (entry.EquipSlot.Length > 0)
            {
                return TradeFail(session, ErrorCode.BadRequest, "장착 중인 장비는 거래할 수 없습니다");
            }

            var row = await db.Items.FirstAsync(i => i.Id == entry.ItemId, ct);
            var quantity = Math.Clamp(item.Quantity <= 0 ? 1 : item.Quantity, 1, entry.Quantity);
            stacks.Add(new TradeStack(entry.Id, row.Code, row.Name, quantity, entry.EnhanceLevel));
        }

        if (request.Gold < 0 || request.Gold > session.Player.Gold)
        {
            return TradeFail(session, ErrorCode.NotEnoughGold, "보유 골드를 넘을 수 없습니다");
        }

        trade.SetOffer(characterId, request.Gold, stacks);
        SendTradeState(session, trade);
        var partner = FindSessionByCharacter(trade.Other(characterId));
        if (partner is not null)
        {
            SendTradeState(partner, trade);
            partner.PendingEvents.Add($"{session.Player.Name} 님이 거래 내용을 바꿨습니다");
        }

        var result = new TradeResult(true, ErrorCode.None, "거래 내용을 바꿨습니다. 양쪽 확인이 필요합니다");
        Send(session, Opcode.TradeResult, result.Encode());
        return result;
    }

    public async Task<TradeResult?> TradeConfirmAsync(GameSession session, TradeConfirmRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.TradeConfirm))
        {
            return null;
        }

        var trade = session.Trade;
        if (trade is null || trade.Completed)
        {
            return TradeFail(session, ErrorCode.TradeNotOpen, "진행 중인 거래가 없습니다");
        }

        var characterId = session.Player!.CharacterId;
        trade.Confirm(characterId, request.Confirm);
        SendTradeState(session, trade);
        var partner = FindSessionByCharacter(trade.Other(characterId));
        if (partner is not null)
        {
            SendTradeState(partner, trade);
        }

        if (!trade.BothConfirmed)
        {
            var waiting = new TradeResult(true, ErrorCode.None,
                request.Confirm ? "확인했습니다. 상대의 확인을 기다립니다" : "확인을 취소했습니다");
            Send(session, Opcode.TradeResult, waiting.Encode());
            return waiting;
        }

        return await CompleteTradeAsync(trade, ct);
    }

    public TradeResult? TradeCancel(GameSession session)
    {
        var trade = session.Trade;
        if (trade is null)
        {
            return TradeFail(session, ErrorCode.TradeNotOpen, "진행 중인 거래가 없습니다");
        }

        return CloseTrade(trade, "거래를 취소했습니다");
    }

    private async Task<TradeResult> CompleteTradeAsync(TradeSession trade, CancellationToken ct)
    {
        await using var db = new GameDbContext(_dbOptions);

        var a = FindSessionByCharacter(trade.ACharacterId);
        var b = FindSessionByCharacter(trade.BCharacterId);
        if (a?.Player is null || b?.Player is null)
        {
            return CloseTrade(trade, "상대가 접속을 종료해 거래가 취소되었습니다");
        }

        if (a.Player.Gold < trade.AGold || b.Player.Gold < trade.BGold)
        {
            return CloseTrade(trade, "골드가 부족해 거래가 취소되었습니다");
        }

        // Re-validate every offered stack: nothing may have moved since the offer.
        foreach (var (owner, stacks) in new[] { (a, trade.AItems), (b, trade.BItems) })
        {
            foreach (var stack in stacks)
            {
                var entry = await FindEntryAsync(db, owner.Player!.CharacterId, stack.EntryId, ct);
                if (entry is null || entry.Quantity < stack.Quantity || entry.EquipSlot.Length > 0)
                {
                    return CloseTrade(trade, "아이템 상태가 바뀌어 거래가 취소되었습니다");
                }
            }
        }

        // Move items: each offered stack leaves its owner and is added to the other side.
        foreach (var (from, to, stacks) in new[] { (a, b, trade.AItems), (b, a, trade.BItems) })
        {
            foreach (var stack in stacks)
            {
                var entry = await FindEntryAsync(db, from.Player!.CharacterId, stack.EntryId, ct);
                if (entry is null)
                {
                    continue;
                }

                entry.Quantity -= stack.Quantity;
                if (entry.Quantity <= 0)
                {
                    db.Inventory.Remove(entry);
                }

                var (ok, _, _, _) = await AddItemAsync(db, to.Player!.CharacterId, stack.ItemCode, stack.Quantity, ct);
                if (!ok)
                {
                    return CloseTrade(trade, "상대 소지품이 가득 차 거래가 취소되었습니다");
                }
            }
        }

        a.Player.Gold = a.Player.Gold - trade.AGold + trade.BGold;
        b.Player.Gold = b.Player.Gold - trade.BGold + trade.AGold;

        await db.SaveChangesAsync(ct);
        trade.MarkCompleted();
        _trades.TryRemove(trade.Id, out _);
        _tradeByCharacter.TryRemove(trade.ACharacterId, out _);
        _tradeByCharacter.TryRemove(trade.BCharacterId, out _);
        a.Trade = null;
        b.Trade = null;

        var done = new TradeResult(true, ErrorCode.None, "거래가 완료되었습니다");
        Send(a, Opcode.TradeResult, done.Encode());
        Send(b, Opcode.TradeResult, done.Encode());
        Send(a, Opcode.TradeState, new TradeStateResponse(false, 0, string.Empty, 0, 0, false, false,
            Array.Empty<TradeItem>(), Array.Empty<TradeItem>()).Encode());
        Send(b, Opcode.TradeState, new TradeStateResponse(false, 0, string.Empty, 0, 0, false, false,
            Array.Empty<TradeItem>(), Array.Empty<TradeItem>()).Encode());

        await SaveCharacterAsync(a, ct);
        await SaveCharacterAsync(b, ct);
        await SendInventoryUpdate(a, db, "거래 완료", ct);
        await SendInventoryUpdate(b, db, "거래 완료", ct);
        return done;
    }

    private TradeResult CloseTrade(TradeSession trade, string message)
    {
        trade.Cancel();
        _trades.TryRemove(trade.Id, out _);
        _tradeByCharacter.TryRemove(trade.ACharacterId, out _);
        _tradeByCharacter.TryRemove(trade.BCharacterId, out _);

        var a = FindSessionByCharacter(trade.ACharacterId);
        var b = FindSessionByCharacter(trade.BCharacterId);

        var result = new TradeResult(false, ErrorCode.TradeNotOpen, message);
        var inactive = new TradeStateResponse(false, 0, string.Empty, 0, 0, false, false,
            Array.Empty<TradeItem>(), Array.Empty<TradeItem>()).Encode();

        if (a is not null)
        {
            a.Trade = null;
            Send(a, Opcode.TradeResult, result.Encode());
            Send(a, Opcode.TradeState, inactive);
        }

        if (b is not null)
        {
            b.Trade = null;
            Send(b, Opcode.TradeResult, result.Encode());
            Send(b, Opcode.TradeState, inactive);
        }

        return result;
    }

    private void SendTradeState(GameSession session, TradeSession trade)
    {
        var characterId = session.Player!.CharacterId;
        var partnerId = trade.Other(characterId);
        var partner = FindSessionByCharacter(partnerId);
        var mine = characterId == trade.ACharacterId ? trade.AItems : trade.BItems;
        var theirs = characterId == trade.ACharacterId ? trade.BItems : trade.AItems;

        var state = new TradeStateResponse(true, trade.OtherEntity(characterId), partner?.Player?.Name ?? string.Empty,
            characterId == trade.ACharacterId ? trade.AGold : trade.BGold,
            characterId == trade.ACharacterId ? trade.BGold : trade.AGold,
            characterId == trade.ACharacterId ? trade.AConfirmed : trade.BConfirmed,
            characterId == trade.ACharacterId ? trade.BConfirmed : trade.AConfirmed,
            mine.Select(m => new TradeItem(m.EntryId, m.ItemCode, m.Name, m.Quantity, m.EnhanceLevel)).ToList(),
            theirs.Select(m => new TradeItem(m.EntryId, m.ItemCode, m.Name, m.Quantity, m.EnhanceLevel)).ToList());

        Send(session, Opcode.TradeState, state.Encode());
    }

    private TradeResult TradeFail(GameSession session, ErrorCode code, string message)
    {
        SendError(session, code, Opcode.TradeRequest, message);
        var result = new TradeResult(false, code, message);
        Send(session, Opcode.TradeResult, result.Encode());
        return result;
    }

    private void CancelTradeOnDisconnect(GameSession session)
    {
        if (session.Trade is not null)
        {
            CloseTrade(session.Trade, "상대가 접속을 종료했습니다");
        }
    }

    // ---------------------------------------------------------------- shop / npc

    public async Task<ShopListResponse?> ShopListAsync(GameSession session, ShopListRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.ShopList))
        {
            return null;
        }

        return await SendShopAsync(session, request.ShopId, ct);
    }

    public async Task<ShopListResponse?> SendShopAsync(GameSession session, int shopId, CancellationToken ct = default)
    {
        var shop = ShopCatalog.Find(shopId);
        var player = session.Player!;
        var classId = ClassCatalog.ById(player.Class).ClassId;
        var stock = ItemCatalog.ShopStock(classId, Math.Max(player.Level, 10))
            .Select(i => new ShopItem(i.Code, i.Name, i.Price, i.SellPrice, i.RequiredLevel))
            .ToList();

        var response = new ShopListResponse(shop is null ? ErrorCode.ShopNotFound : ErrorCode.None,
            shopId, shop?.Title ?? "상점", stock);
        Send(session, Opcode.ShopListResult, response.Encode());
        await Task.CompletedTask;
        return response;
    }

    public async Task<ShopResult?> ShopBuyAsync(GameSession session, ShopBuyRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.ShopBuy))
        {
            return null;
        }

        var definition = ItemCatalog.Find(request.ItemCode);
        if (definition is null || definition.Price <= 0)
        {
            return ShopFail(session, ErrorCode.ItemNotFound, "상점에서 판매하지 않는 아이템입니다");
        }

        var count = Math.Clamp(request.Count <= 0 ? 1 : request.Count, 1, definition.Stackable ? 99 : 1);
        var cost = (long)definition.Price * count;
        if (session.Player!.Level < definition.RequiredLevel)
        {
            return ShopFail(session, ErrorCode.RequirementNotMet, $"레벨 {definition.RequiredLevel} 이상 필요합니다");
        }

        var classId = ClassCatalog.ById(session.Player.Class).ClassId;
        if (!definition.UsableBy(classId))
        {
            return ShopFail(session, ErrorCode.RequirementNotMet, "이 직업은 구매할 수 없습니다");
        }

        if (session.Player.Gold < cost)
        {
            return ShopFail(session, ErrorCode.NotEnoughGold, $"골드가 부족합니다 (필요 {cost})");
        }

        await using var db = new GameDbContext(_dbOptions);
        var (ok, code, message, _) = await AddItemAsync(db, session.Player.CharacterId, definition.Code, count, ct);
        if (!ok)
        {
            return ShopFail(session, code, message);
        }

        session.Player.Gold -= cost;
        await db.SaveChangesAsync(ct);

        var result = new ShopResult(true, ErrorCode.None, $"{definition.Name} x{count} 구매", session.Player.Gold,
            definition.Code, count);
        Send(session, Opcode.ShopResult, result.Encode());
        await SendInventoryUpdate(session, db, result.Message, ct);
        return result;
    }

    public async Task<ShopResult?> ShopSellAsync(GameSession session, ShopSellRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.ShopSell))
        {
            return null;
        }

        await using var db = new GameDbContext(_dbOptions);
        var entry = await FindEntryAsync(db, session.Player!.CharacterId, request.EntryId, ct);
        if (entry is null)
        {
            return ShopFail(session, ErrorCode.ItemNotFound, "아이템을 찾을 수 없습니다");
        }

        if (entry.EquipSlot.Length > 0)
        {
            return ShopFail(session, ErrorCode.BadRequest, "장착 중인 장비는 판매할 수 없습니다");
        }

        var item = await db.Items.FirstAsync(i => i.Id == entry.ItemId, ct);
        var definition = ItemCatalog.Find(item.Code);
        if (definition is null || definition.Kind == ItemKinds.Quest)
        {
            return ShopFail(session, ErrorCode.CannotSell, "판매할 수 없는 아이템입니다");
        }

        var count = Math.Clamp(request.Count <= 0 ? entry.Quantity : request.Count, 1, entry.Quantity);
        var price = (long)definition.SellPrice * count;

        entry.Quantity -= count;
        if (entry.Quantity <= 0)
        {
            db.Inventory.Remove(entry);
        }

        session.Player.Gold += price;
        await db.SaveChangesAsync(ct);

        var result = new ShopResult(true, ErrorCode.None, $"{item.Name} x{count} 판매 · +{price} 골드",
            session.Player.Gold, item.Code, count);
        Send(session, Opcode.ShopResult, result.Encode());
        await SendInventoryUpdate(session, db, result.Message, ct);
        return result;
    }

    private ShopResult ShopFail(GameSession session, ErrorCode code, string message)
    {
        SendError(session, code, Opcode.ShopBuy, message);
        var result = new ShopResult(false, code, message, session.Player?.Gold ?? 0, string.Empty, 0);
        Send(session, Opcode.ShopResult, result.Encode());
        return result;
    }

    public NpcDialog? NpcTalk(GameSession session, NpcTalkRequest request)
    {
        if (!RequireWorld(session, Opcode.NpcTalk))
        {
            return null;
        }

        var npc = NpcCatalog.Find(request.NpcId);
        if (npc is null)
        {
            SendError(session, ErrorCode.TargetNotFound, Opcode.NpcTalk);
            return null;
        }

        var dialog = new NpcDialog(npc.Id, npc.Name, npc.Greeting, npc.ShopId, npc.QuestId, npc.Options);
        Send(session, Opcode.NpcDialog, dialog.Encode());
        return dialog;
    }
}

/// <summary>NPC definitions (own content): two shopkeepers and one quest giver.</summary>
public sealed record NpcDefinition(int Id, string Name, string Greeting, int ShopId, int QuestId, IReadOnlyList<string> Options);

public static class NpcCatalog
{
    public static readonly IReadOnlyList<NpcDefinition> All = new List<NpcDefinition>
    {
        new(1, "상인 미르", "필요한 것을 골라 보게.", 1, 0, new[] { "상점 열기", "대화" }),
        new(2, "대장장이 로한", "강화는 여기서. 실패하면 책임 못 지네.", 2, 0, new[] { "강화 안내", "대화" }),
        new(3, "의뢰관 세라", "도움이 필요한 일이 있네.", 0, 1, new[] { "의뢰 보기", "대화" }),
    };

    public static NpcDefinition? Find(int id) => All.FirstOrDefault(n => n.Id == id);
}
