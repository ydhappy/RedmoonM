using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Logging;
using RedmoonM.Persistence;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;
using RedmoonM.Server.Catalogs;
using RedmoonM.Server.Economy;
using RedmoonM.Server.Mvp;
using RedmoonM.Server.Seeding;
using RedmoonM.Server.World;

namespace RedmoonM.Server;

/// <summary>MVP 상점·스킬·퀘스트 처리 결과(테스트가 그대로 검사한다).</summary>
public sealed record MvpTradeResult(bool Success, ErrorCode Code, string Message, long Gold, int ItemId, int Quantity);

public sealed record MvpSkillOutcome(bool Success, ErrorCode Code, string Message, int SkillId, int Damage, int Targets, bool Killed);

public sealed record MvpQuestResult(bool Success, ErrorCode Code, string Message, int QuestId, int Progress, int Goal, byte State);

/// <summary>
/// MVP 슬라이스(docs/13 §4, seed-mvp) 동작: interact·shopBuy·shopSell·inventory·useSkill·questAccept.
/// 기존 0.2.0 메시지/명령은 손대지 않고, 새 메시지에만 이 경로를 쓴다.
/// </summary>
public sealed partial class GameCore
{
    /// <summary>NPC 와 대화할 수 있는 거리(타일, manhattan).</summary>
    public const int MvpInteractRange = 2;

    private static MvpCatalog? MvpData => MvpProfile.Catalog;

    /// <summary>경제 명령(구매·판매) 직렬화용 캐릭터별 게이트(SV-09).</summary>
    private readonly System.Collections.Concurrent.ConcurrentDictionary<long, SemaphoreSlim> _economyGates = new();

    private MvpClassDef? ClassOf(PlayerState player) => MvpData?.Class(player.Class);

    // ---------------------------------------------------------------- interact

    public async Task<MvpNpcDialogResponse?> MvpInteractAsync(GameSession session, MvpInteractRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.MvpInteract))
        {
            return null;
        }

        var catalog = MvpData;
        var npc = catalog?.Npc(request.NpcId);
        if (catalog is null || npc is null)
        {
            SendError(session, ErrorCode.TargetNotFound, Opcode.MvpInteract,
                MvpErrorCodes.Format(ErrorCode.TargetNotFound, "NPC를 찾을 수 없습니다"));
            return null;
        }

        if (!InInteractRange(session, npc.Id))
        {
            SendError(session, ErrorCode.TargetNotFound, Opcode.MvpInteract,
                MvpErrorCodes.Format(ErrorCode.TargetNotFound, "NPC 가 너무 멉니다"));
            return null;
        }

        var kind = MvpNpcKinds.FromCode(npc.Kind);
        var options = new List<string>();
        var text = npc.Dialog;

        switch (kind)
        {
            case MvpNpcKinds.Shop:
                options.Add("상점 열기");
                options.Add("닫기");
                break;

            case MvpNpcKinds.Quest when npc.Quest is not null:
            {
                var progress = await LoadQuestProgressAsync(session.Player!.CharacterId, npc.Quest.Id, ct);
                var state = StateOf(progress, npc.Quest.Count);
                text = $"{npc.Dialog} ({MvpMonsterName(catalog, npc.Quest.TargetMonster)} {progress}/{npc.Quest.Count})";
                options.Add(StateOf(progress, npc.Quest.Count) == MvpQuestStates.Rewarded ? "완료됨" : "퀘스트 수락");
                options.Add("닫기");
                SendMvpQuestUpdate(session, npc.Quest, progress, state);
                break;
            }

            default:
                options.Add("닫기");
                break;
        }

        var dialog = new MvpNpcDialogResponse(npc.Id, kind, npc.Name, text, options);
        Send(session, Opcode.MvpNpcDialog, dialog.Encode());

        // 상점 NPC 는 대화와 함께 판매 목록을 보낸다(클라이언트가 바로 상점을 그린다).
        if (kind == MvpNpcKinds.Shop)
        {
            SendMvpShopList(session, npc);
        }

        return dialog;
    }

    private bool InInteractRange(GameSession session, int npcId)
    {
        lock (_worldGate)
        {
            var entity = session.Entity;
            if (entity is null)
            {
                return false;
            }

            var npcEntity = World.Entities.FirstOrDefault(e => e.Kind == EntityKind.Npc && e.NpcId == npcId);
            return npcEntity is not null && npcEntity.MapId == entity.MapId && entity.DistanceTo(npcEntity) <= MvpInteractRange;
        }
    }

    private void SendMvpShopList(GameSession session, MvpNpcDef npc)
    {
        var catalog = MvpData!;
        var items = catalog.ShopStock(npc)
            .Select(row => new MvpShopItem(row.Item.Id, row.Item.Code, row.Item.Name, row.Price, row.SellPrice,
                Math.Max(1, row.Item.Stack)))
            .ToList();

        Send(session, Opcode.MvpShopList, new MvpShopListResponse(ErrorCode.None, npc.Id, npc.Name, items).Encode());
    }

    // ---------------------------------------------------------------- shop

    public async Task<MvpTradeResult?> MvpShopBuyAsync(GameSession session, MvpShopBuyRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.MvpShopBuy))
        {
            return null;
        }

        var catalog = MvpData!;
        var player = session.Player!;
        var requestId = NormalizeRequestId(request.RequestId);
        if (requestId is null)
        {
            return MvpTradeFail(session, Opcode.MvpShopBuy, ErrorCode.BadRequest,
                "requestId(멱등성 키)가 필요합니다", request.ItemId);
        }

        var gate = EconomyGate(player.CharacterId);
        await gate.WaitAsync(ct);
        try
        {
            await using var db = new GameDbContext(_dbOptions);
            if (await EconomyLedger.FindAsync(db, player.CharacterId, requestId, ct) is { } receipt)
            {
                return await ReplayTradeAsync(session, db, Opcode.MvpShopBuy, receipt, ct);
            }

            var item = catalog.Item(request.ItemId);
            if (item is null || !catalog.IsShopItem(item.Id) || item.Price <= 0)
            {
                return MvpTradeFail(session, Opcode.MvpShopBuy, ErrorCode.ItemNotFound, "상점에서 판매하지 않는 아이템입니다", request.ItemId);
            }

            var count = Math.Clamp(request.Count <= 0 ? 1 : request.Count, 1, Math.Max(1, item.Stack));
            if (!catalog.CanUseItem(item.Id, player.Class))
            {
                return MvpTradeFail(session, Opcode.MvpShopBuy, ErrorCode.ClassMismatch,
                    MvpErrorCodes.Format(ErrorCode.ClassMismatch, $"{item.Name} 은(는) 다른 직업 전용입니다"), item.Id);
            }

            var cost = (long)item.Price * count;
            if (player.Gold < cost)
            {
                return MvpTradeFail(session, Opcode.MvpShopBuy, ErrorCode.NotEnoughGold,
                    MvpErrorCodes.Format(ErrorCode.NotEnoughGold, $"골드가 부족합니다 (필요 {cost})"), item.Id);
            }

            var goldBefore = player.Gold;
            var (ok, code, message, _) = await AddItemAsync(db, player.CharacterId, item.Code, count, ct);
            if (!ok)
            {
                return MvpTradeFail(session, Opcode.MvpShopBuy, code, MvpErrorCodes.Format(code, message), item.Id);
            }

            var goldAfter = goldBefore - cost;
            var result = new MvpTradeResult(true, ErrorCode.None, $"{item.Name} x{count} 구매", goldAfter, item.Id, count);

            // B1: 잔액 변경·소지품·원장 기록을 한 SaveChanges(한 트랜잭션)로 커밋한다.
            var commit = await CommitEconomyAsync(db, player.CharacterId, goldAfter, requestId,
                EconomyLedger.KindShopBuy, EconomyLedger.DirectionDebit, -cost, result, ct);
            if (!commit.Success)
            {
                // B2/B3: 커밋되지 않았으니 메모리 잔액을 되돌리고, 같은 키의 첫 결과가 있으면 그걸 돌려준다.
                player.Gold = goldBefore;
                return commit.Canonical is not null
                    ? await ReplayTradeAsync(session, db, Opcode.MvpShopBuy, commit.Canonical, ct)
                    : MvpTradeFail(session, Opcode.MvpShopBuy, ErrorCode.InternalError,
                        "구매를 저장하지 못했습니다. 잠시 후 다시 시도해 주세요", item.Id);
            }

            player.Gold = goldAfter;
            session.LastPersistedGold = goldAfter;
            session.PendingEvents.Add($"상점 구매: {item.Name} x{count} (-{cost} 골드)");
            await SendMvpInventoryAsync(session, db, ct);
            return result;
        }
        finally
        {
            gate.Release();
        }
    }

    public async Task<MvpTradeResult?> MvpShopSellAsync(GameSession session, MvpShopSellRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.MvpShopSell))
        {
            return null;
        }

        var catalog = MvpData!;
        var player = session.Player!;
        var requestId = NormalizeRequestId(request.RequestId);
        if (requestId is null)
        {
            return MvpTradeFail(session, Opcode.MvpShopSell, ErrorCode.BadRequest, "requestId(멱등성 키)가 필요합니다", 0);
        }

        var gate = EconomyGate(player.CharacterId);
        await gate.WaitAsync(ct);
        try
        {
            await using var db = new GameDbContext(_dbOptions);
            if (await EconomyLedger.FindAsync(db, player.CharacterId, requestId, ct) is { } receipt)
            {
                return await ReplayTradeAsync(session, db, Opcode.MvpShopSell, receipt, ct);
            }

            var items = await LoadInventoryAsync(db, player.CharacterId, ct);
            var position = request.Slot;
            if (position < 1 || position > items.Count)
            {
                return MvpTradeFail(session, Opcode.MvpShopSell, ErrorCode.ItemNotFound, "해당 위치에 아이템이 없습니다", 0);
            }

            var entryInfo = items[position - 1];
            var entry = await FindEntryAsync(db, player.CharacterId, entryInfo.EntryId, ct);
            if (entry is null)
            {
                return MvpTradeFail(session, Opcode.MvpShopSell, ErrorCode.ItemNotFound, "아이템을 찾을 수 없습니다", 0);
            }

            if (entry.EquipSlot.Length > 0)
            {
                return MvpTradeFail(session, Opcode.MvpShopSell, ErrorCode.BadRequest, "장착 중인 장비는 판매할 수 없습니다", 0);
            }

            var definition = catalog.ItemByCode(entryInfo.ItemCode);
            if (definition is null)
            {
                return MvpTradeFail(session, Opcode.MvpShopSell, ErrorCode.CannotSell, "판매할 수 없는 아이템입니다", 0);
            }

            var count = Math.Clamp(request.Count <= 0 ? entry.Quantity : request.Count, 1, entry.Quantity);
            var unit = MvpCatalog.SellPrice(definition);
            var price = (long)unit * count;

            entry.Quantity -= count;
            if (entry.Quantity <= 0)
            {
                db.Inventory.Remove(entry);
            }

            var goldBefore = player.Gold;
            var goldAfter = goldBefore + price;
            var result = new MvpTradeResult(true, ErrorCode.None, $"{entryInfo.Name} x{count} 판매 · +{price} 골드",
                goldAfter, definition.Id, count);

            // B1: 소지품 감소·잔액 증가·원장 기록을 한 트랜잭션으로 커밋한다.
            var commit = await CommitEconomyAsync(db, player.CharacterId, goldAfter, requestId,
                EconomyLedger.KindShopSell, EconomyLedger.DirectionCredit, price, result, ct);
            if (!commit.Success)
            {
                player.Gold = goldBefore;
                return commit.Canonical is not null
                    ? await ReplayTradeAsync(session, db, Opcode.MvpShopSell, commit.Canonical, ct)
                    : MvpTradeFail(session, Opcode.MvpShopSell, ErrorCode.InternalError,
                        "판매를 저장하지 못했습니다. 잠시 후 다시 시도해 주세요", 0);
            }

            player.Gold = goldAfter;
            session.LastPersistedGold = goldAfter;
            session.PendingEvents.Add($"상점 판매: {entryInfo.Name} x{count} (+{price} 골드)");
            await SendMvpInventoryAsync(session, db, ct);
            return result;
        }
        finally
        {
            gate.Release();
        }
    }

    private static string? NormalizeRequestId(string? raw)
    {
        var value = (raw ?? string.Empty).Trim();
        return value.Length is > 0 and <= 64 ? value : null;
    }

    /// <summary>캐릭터별 경제 명령 직렬화(동시에 두 요청이 골드를 동시에 바꾸지 못하게 한다).</summary>
    private SemaphoreSlim EconomyGate(long characterId) =>
        _economyGates.GetOrAdd(characterId, _ => new SemaphoreSlim(1, 1));

    /// <summary>경제 커밋 결과: 성공 여부와, 실패했지만 같은 키의 첫 결과가 있으면 그 영수증.</summary>
    private sealed record EconomyCommit(bool Success, EconomyReceipt? Canonical);

    /// <summary>
    /// 테스트 전용 실패 주입구(내부). 경제 커밋 직전에 호출되며, 예외를 던지면 실패 경로(롤백·잔액 복구·
    /// 응답 실패)를 검사한다. 운영 코드는 설정하지 않는다.
    /// </summary>
    internal Func<GameDbContext, Task>? EconomyCommitFault { get; set; }

    /// <summary>
    /// B1/B2: 잔액(캐릭터 행)과 원장 행(그리고 호출자가 같은 컨텍스트에 넣은 소지품 변경)을
    /// <b>한 SaveChanges</b> 로 커밋한다. 저장이 실패하면 아무 것도 커밋되지 않으므로 호출자가
    /// 메모리 상태를 되돌리면 되고, 같은 키의 첫 결과가 이미 있으면 그 결과를 정본으로 돌려준다(B3).
    /// </summary>
    private async Task<EconomyCommit> CommitEconomyAsync(GameDbContext db, long characterId, long goldAfter,
        string requestKey, string kind, string direction, long goldDelta, object result, CancellationToken ct)
    {
        var character = await db.Characters.FirstOrDefaultAsync(c => c.Id == characterId, ct);
        if (character is null)
        {
            db.ChangeTracker.Clear();
            Metrics.Error();
            return new EconomyCommit(false, null);
        }

        character.Gold = goldAfter;
        db.EconomyIdempotency.Add(EconomyLedger.CreateRow(characterId, requestKey, kind, direction, goldDelta, result));

        try
        {
            if (EconomyCommitFault is not null)
            {
                await EconomyCommitFault(db);
            }

            await db.SaveChangesAsync(ct);
            return new EconomyCommit(true, null);
        }
        catch (DbUpdateException ex)
        {
            // 저장 실패(유니크 키 충돌·SQL 오류). 이 컨텍스트의 변경은 트랜잭션 롤백으로 사라졌다.
            db.ChangeTracker.Clear();
            _logger?.LogWarning(ex, "economy commit failed character={Character} key={Key}", characterId, requestKey);
            Metrics.Error();
            var canonical = await EconomyLedger.FindAsync(db, characterId, requestKey, ct);
            return new EconomyCommit(false, canonical);
        }
    }

    /// <summary>이미 처리한 키: 저장된 결과를 그대로 보낸다(잔액은 다시 바뀌지 않는다).</summary>
    private async Task<MvpTradeResult> ReplayTradeAsync(GameSession session, GameDbContext db, Opcode opcode, EconomyReceipt receipt, CancellationToken ct)
    {
        var stored = EconomyLedger.Deserialize<MvpTradeResult>(receipt);
        if (stored is null)
        {
            SendError(session, ErrorCode.InternalError, opcode, "이전 처리 결과를 읽지 못했습니다");
            return new MvpTradeResult(false, ErrorCode.InternalError, "이전 처리 결과를 읽지 못했습니다", session.Player?.Gold ?? 0, 0, 0);
        }

        await SendMvpInventoryAsync(session, db, ct);
        return stored;
    }

    private MvpTradeResult MvpTradeFail(GameSession session, Opcode opcode, ErrorCode code, string message, int itemId)
    {
        SendError(session, code, opcode, message);
        return new MvpTradeResult(false, code, message, session.Player?.Gold ?? 0, itemId, 0);
    }

    // ---------------------------------------------------------------- inventory

    public async Task<MvpInventoryResponse?> MvpInventoryAsync(GameSession session, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.MvpInventory))
        {
            return null;
        }

        await using var db = new GameDbContext(_dbOptions);
        return await SendMvpInventoryAsync(session, db, ct);
    }

    internal async Task<MvpInventoryResponse> SendMvpInventoryAsync(GameSession session, GameDbContext db, CancellationToken ct)
    {
        var catalog = MvpData;
        var rows = await LoadInventoryAsync(db, session.Player!.CharacterId, ct);
        var items = new List<MvpInventoryItem>(rows.Count);
        for (var i = 0; i < rows.Count; i++)
        {
            var row = rows[i];
            var definition = catalog?.ItemByCode(row.ItemCode);
            items.Add(new MvpInventoryItem(
                Slot: i + 1,
                ItemId: definition?.Id ?? 0,
                Code: row.ItemCode,
                Name: row.Name,
                Quantity: row.Quantity,
                Equipped: row.Equipped,
                EquipSlot: row.EquipSlot,
                SellPrice: definition is null ? 0 : MvpCatalog.SellPrice(definition)));
        }

        var response = new MvpInventoryResponse(ErrorCode.None, session.Player.Gold, items);
        Send(session, Opcode.MvpInventoryResult, response.Encode());
        return response;
    }

    // ---------------------------------------------------------------- skills

    public async Task<MvpSkillOutcome?> MvpUseSkillAsync(GameSession session, MvpUseSkillRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.MvpUseSkill))
        {
            return null;
        }

        var catalog = MvpData!;
        var player = session.Player!;
        var entity = session.Entity!;
        var nowMs = ServerMetrics.NowMs();

        var skill = catalog.Skill(request.SkillId);
        if (skill is null)
        {
            return MvpSkillFail(session, ErrorCode.ItemNotFound, "알 수 없는 스킬입니다", request.SkillId);
        }

        if (!catalog.CanUseSkill(skill.Id, player.Class))
        {
            return MvpSkillFail(session, ErrorCode.ClassMismatch,
                MvpErrorCodes.Format(ErrorCode.ClassMismatch, "다른 직업의 스킬입니다"), skill.Id);
        }

        if (session.Dead || !entity.IsAlive)
        {
            return MvpSkillFail(session, ErrorCode.Dead, "쓰러진 상태에서는 스킬을 쓸 수 없습니다", skill.Id);
        }

        if (session.Cooldowns.TryGetValue(skill.Id.ToString(), out var readyAt) && nowMs < readyAt)
        {
            var left = (int)(readyAt - nowMs);
            return MvpSkillFail(session, ErrorCode.OnCooldown,
                MvpErrorCodes.Format(ErrorCode.OnCooldown, $"재사용까지 {left / 1000.0:0.0}초"), skill.Id);
        }

        if (player.Mp < skill.Mp)
        {
            return MvpSkillFail(session, ErrorCode.NotEnoughMp,
                MvpErrorCodes.Format(ErrorCode.NotEnoughMp, $"마나가 부족합니다 (필요 {skill.Mp})"), skill.Id);
        }

        var cls = ClassOf(player);
        var agility = Math.Max(0, player.Dex);
        var criticalChance = MvpFormulas.CriticalChance(agility);
        var magic = skill.Type is "magic";

        List<Entity> targets = new();
        var focusX = entity.X;
        var focusY = entity.Y;

        lock (_worldGate)
        {
            if (skill.Type is "buff" or "heal")
            {
                targets.Add(entity);
            }
            else if (skill.Type == "aoe")
            {
                focusX = entity.X;
                focusY = entity.Y;
                targets = World.NearbyMonsters(focusX, focusY, Math.Max(1, (int)Math.Round(skill.Range)), 8, entity.MapId);
                if (targets.Count == 0)
                {
                    return MvpSkillFail(session, ErrorCode.TargetNotFound,
                        MvpErrorCodes.Format(ErrorCode.TargetNotFound, "범위 안에 대상이 없습니다"), skill.Id);
                }
            }
            else
            {
                var target = World.FindEntity(request.TargetId);
                if (target is null || !target.IsAlive || target.Kind is not (EntityKind.Monster or EntityKind.Player))
                {
                    return MvpSkillFail(session, ErrorCode.TargetNotFound,
                        MvpErrorCodes.Format(ErrorCode.TargetNotFound, "대상을 찾을 수 없습니다"), skill.Id);
                }

                if (target.Id == entity.Id)
                {
                    return MvpSkillFail(session, ErrorCode.BadRequest, "자신은 대상이 될 수 없습니다", skill.Id);
                }

                if (entity.DistanceTo(target) > Math.Max(1, (int)Math.Round(skill.Range)))
                {
                    return MvpSkillFail(session, ErrorCode.BadRequest, "스킬 사거리 밖입니다", skill.Id);
                }

                focusX = target.X;
                focusY = target.Y;
                targets.Add(target);
            }

            if (player.Mp < skill.Mp)
            {
                return MvpSkillFail(session, ErrorCode.NotEnoughMp, "마나가 부족합니다", skill.Id);
            }

            player.Mp -= skill.Mp;
            entity.Mp = player.Mp;
            session.Cooldowns[skill.Id.ToString()] = nowMs + skill.CooldownMs;
        }

        var effects = new List<MvpEffectTarget>();
        var totalDamage = 0;
        var killedNames = new List<string>();

        if (skill.Type == "heal")
        {
            // 회복량은 seed 의 power 를 그대로 쓴다(문서에 별도 공식이 없다).
            var before = entity.Hp;
            entity.Hp = Math.Min(player.MaxHp, entity.Hp + Math.Max(1, skill.Power));
            player.Hp = entity.Hp;
            effects.Add(new MvpEffectTarget(entity.Id, entity.Hp - before, entity.Hp, false, false));
        }
        else if (skill.Type == "buff")
        {
            ApplyMvpBuff(session, skill, nowMs);
            effects.Add(new MvpEffectTarget(entity.Id, 0, entity.Hp, false, false));
            SendEffects(session, nowMs);
        }
        else
        {
            foreach (var target in targets.Where(t => t.IsAlive && t.Id != entity.Id).ToList())
            {
                var roll = MvpFormulas.DamageRoll(_random.NextDouble());
                var critical = _random.NextDouble() < criticalChance;
                var damage = MvpFormulas.SkillDamage(magic, magic ? player.AttackMagic : player.AttackPhysical,
                    skill.Power, target.Defense, target.MagicDefense, roll, critical);

                lock (_worldGate)
                {
                    target.Hp = Math.Max(0, target.Hp - damage);
                }

                totalDamage += damage;
                effects.Add(new MvpEffectTarget(target.Id, damage, target.Hp, target.Hp <= 0, critical));

                if (target.Kind == EntityKind.Player && target.SessionId is { } targetSessionId)
                {
                    var victim = Sessions.FirstOrDefault(s => s.Id == targetSessionId);
                    if (victim is not null)
                    {
                        Send(victim, Opcode.CombatEvent, new CombatEvent(entity.Id, target.Id, damage, critical,
                            target.Hp <= 0, CombatEvent.KindMagic, skill.Id.ToString(), target.Hp).Encode());
                        if (target.Hp <= 0)
                        {
                            await OnPlayerKilledByPlayerAsync(session, victim, ct);
                        }
                    }
                }
                else if (target.Hp <= 0)
                {
                    killedNames.Add(target.Name);
                    await RewardMonsterKillAsync(session, target, ct);
                }
            }
        }

        await RecomputeStatsAsync(session, ct);

        var response = new MvpEffectResponse(skill.Id, skill.Fx, focusX, focusY, player.Mp, skill.CooldownMs, effects);
        Send(session, Opcode.MvpEffect, response.Encode());
        await SaveCharacterAsync(session, ct);

        var message = killedNames.Count > 0
            ? $"{skill.Name} · {totalDamage} 피해 · {killedNames[0]} 처치"
            : skill.Type == "heal"
                ? $"{skill.Name} · HP +{effects[0].Damage}"
                : $"{skill.Name} · {totalDamage} 피해";
        return new MvpSkillOutcome(true, ErrorCode.None, message, skill.Id, totalDamage, effects.Count, killedNames.Count > 0);
    }

    private void ApplyMvpBuff(GameSession session, MvpSkillDef skill, long nowMs)
    {
        var duration = skill.Effect.TryGetValue("dur", out var dur) ? (int)Math.Round(dur * 1000) : 5000;
        var defenseDelta = skill.Effect.TryGetValue("def", out var def) ? (int)Math.Round(def) : 0;
        var moveDelta = skill.Effect.TryGetValue("speed", out var speed) ? (int)Math.Round((speed - 1.0) * 100) : 0;

        session.Effects.RemoveAll(e => string.Equals(e.SkillId, skill.Id.ToString(), StringComparison.OrdinalIgnoreCase));
        session.Effects.Add(new Buffs.ActiveEffect(Interlocked.Increment(ref _mvpEffectIds), skill.Name, skill.Id.ToString(),
            false, nowMs, duration, 0, defenseDelta, 0, moveDelta));
        RecalculateEffectDeltas(session);
    }

    private static int _mvpEffectIds;

    private MvpSkillOutcome MvpSkillFail(GameSession session, ErrorCode code, string message, int skillId)
    {
        SendError(session, code, Opcode.MvpUseSkill, message);
        return new MvpSkillOutcome(false, code, message, skillId, 0, 0, false);
    }

    // ---------------------------------------------------------------- quest

    public async Task<MvpQuestResult?> MvpQuestAcceptAsync(GameSession session, MvpQuestAcceptRequest request, CancellationToken ct = default)
    {
        if (!RequireWorld(session, Opcode.MvpQuestAccept))
        {
            return null;
        }

        var catalog = MvpData!;
        var quest = catalog.Quest(request.QuestId);
        if (quest is null)
        {
            return MvpQuestFail(session, ErrorCode.QuestNotFound, "퀘스트를 찾을 수 없습니다", request.QuestId, 0, 0);
        }

        var characterId = session.Player!.CharacterId;
        await using var db = new GameDbContext(_dbOptions);
        var row = await db.QuestProgress.FirstOrDefaultAsync(q => q.CharacterId == characterId && q.QuestId == quest.Id, ct);

        if (row is not null && row.State is QuestStates.Active or QuestStates.Complete)
        {
            return MvpQuestFail(session, ErrorCode.QuestAlreadyActive, "이미 진행 중인 퀘스트입니다", quest.Id, row.Progress, quest.Count);
        }

        if (row is null)
        {
            db.QuestProgress.Add(new Persistence.Entities.QuestProgress
            {
                CharacterId = characterId,
                QuestId = quest.Id,
                Progress = 0,
                State = QuestStates.Active,
                UpdatedAtUtc = DateTime.UtcNow,
            });
        }
        else
        {
            row.Progress = 0;
            row.State = QuestStates.Active;
            row.UpdatedAtUtc = DateTime.UtcNow;
        }

        await db.SaveChangesAsync(ct);
        session.PendingEvents.Add($"퀘스트 수락: {QuestTitle(quest)}");
        SendMvpQuestUpdate(session, quest, 0, MvpQuestStates.Active);
        return new MvpQuestResult(true, ErrorCode.None, $"{QuestTitle(quest)} 수락", quest.Id, 0, quest.Count, MvpQuestStates.Active);
    }

    /// <summary>
    /// 처치 훅: 목표 몬스터를 잡을 때마다 진행도를 올리고, 목표를 채우면 그 자리에서 보상을 준다
    /// (MVP 확정 메시지에는 questComplete 가 없어 수락만으로 완결된다).
    /// </summary>
    internal async Task MvpAdvanceQuestsAsync(GameSession session, Entity monster, CancellationToken ct)
    {
        var catalog = MvpData;
        if (catalog is null)
        {
            return;
        }

        await using var db = new GameDbContext(_dbOptions);
        var characterId = session.Player!.CharacterId;
        var rows = await db.QuestProgress
            .Where(q => q.CharacterId == characterId && q.State == QuestStates.Active)
            .ToListAsync(ct);

        foreach (var row in rows)
        {
            var quest = catalog.Quest(row.QuestId);
            if (quest is null)
            {
                continue;
            }

            var template = World.Template(monster.TemplateId);
            var matches = monster.TemplateId == quest.TargetMonster
                          || (template is not null && string.Equals(template.Key, catalog.Monster(quest.TargetMonster)?.Code, StringComparison.OrdinalIgnoreCase));
            if (!matches)
            {
                continue;
            }

            row.Progress = Math.Min(quest.Count, row.Progress + 1);
            row.UpdatedAtUtc = DateTime.UtcNow;

            if (row.Progress >= quest.Count)
            {
                row.State = MvpQuestStates.Rewarded;
                session.Player.Exp += quest.RewardExp;
                session.Player.Gold += quest.RewardGold;
                ApplyLevelUps(session.Player);
                session.PendingEvents.Add($"퀘스트 완료: {QuestTitle(quest)} · +{quest.RewardExp} EXP · +{quest.RewardGold} 골드");
            }

            await db.SaveChangesAsync(ct);
            SendMvpQuestUpdate(session, quest, row.Progress, (byte)row.State);
        }

        if (rows.Count > 0)
        {
            await SaveCharacterAsync(session, ct);
        }
    }

    private async Task<int> LoadQuestProgressAsync(long characterId, int questId, CancellationToken ct)
    {
        await using var db = new GameDbContext(_dbOptions);
        var row = await db.QuestProgress.FirstOrDefaultAsync(q => q.CharacterId == characterId && q.QuestId == questId, ct);
        return row?.Progress ?? 0;
    }

    private static byte StateOf(int progress, int goal) =>
        progress >= goal ? MvpQuestStates.Complete : progress > 0 ? MvpQuestStates.Active : MvpQuestStates.Available;

    private void SendMvpQuestUpdate(GameSession session, MvpQuestDef quest, int progress, byte state)
    {
        Send(session, Opcode.MvpQuestUpdate, new MvpQuestUpdate(quest.Id, progress, quest.Count, state, QuestTitle(quest)).Encode());
    }

    private MvpQuestResult MvpQuestFail(GameSession session, ErrorCode code, string message, int questId, int progress, int goal)
    {
        SendError(session, code, Opcode.MvpQuestAccept, message);
        return new MvpQuestResult(false, code, message, questId, progress, goal, MvpQuestStates.Available);
    }

    private static string QuestTitle(MvpQuestDef quest) => $"의뢰 #{quest.Id}";

    private static string MvpMonsterName(MvpCatalog catalog, int monsterId) => catalog.Monster(monsterId)?.Name ?? $"몬스터 {monsterId}";

    // ---------------------------------------------------------------- 처치 보상(MVP 공식)

    /// <summary>
    /// MVP 처치 보상: exp 고정, gold = gold × rand(0.8,1.2), 아이템은 dropRate 판정 후 drop 후보 중 하나.
    /// 기존 <see cref="RewardMonsterKillAsync"/> 가 MVP 프로필일 때 이 계산을 쓴다.
    /// </summary>
    internal async Task<(int Exp, int Gold, string? DropItemCode)> RewardMonsterKillMvpAsync(GameSession killer, Entity monster, CancellationToken ct)
    {
        var catalog = MvpData!;
        var nowMs = ServerMetrics.NowMs();
        var rewardKey = KillRewardKey(killer.Player!.CharacterId, monster.Id, nowMs);
        if (await FindKillReceiptAsync(killer.Player.CharacterId, rewardKey, ct) is { } previous)
        {
            // 같은 처치가 두 번 들어온 경우: 보상을 다시 주지 않고 첫 결과만 돌려준다.
            return (previous.Exp, previous.Gold, previous.DropItemCode);
        }
        var definition = catalog.Monster(monster.TemplateId);
        var template = World.Template(monster.TemplateId);

        lock (_worldGate)
        {
            World.KillMonster(monster, ServerMetrics.NowMs());
        }

        // C2: 경험치는 expBase × 등급 배수(정상 1.0 · 정예 1.8 · 보스 4.0). 골드도 같은 등급 배수를 쓴다.
        var grade = definition?.GradeKind ?? MvpMonsterGrade.Normal;
        var exp = definition is not null ? definition.ExperienceReward : template?.ExpReward ?? 0;
        var gold = MvpFormulas.GoldReward(definition?.Gold ?? template?.GoldReward ?? 0,
            MvpFormulas.GoldRoll(_random.NextDouble()), grade);

        string? dropCode = null;
        var candidates = definition?.Drop.Count > 0
            ? definition.Drop.Select(id => catalog.Item(id)?.Code).Where(code => code is not null).Select(code => code!).ToList()
            : (template?.DropCodes ?? Array.Empty<string>()).ToList();

        if (candidates.Count > 0 && MvpFormulas.RollDrop(definition?.DropRate ?? template?.DropChance ?? 0, _random.NextDouble()))
        {
            dropCode = candidates[_random.Next(0, candidates.Count)];
        }

        var recipients = ResolveExpRecipients(killer, monster, exp);
        foreach (var (session, share) in recipients)
        {
            // B5: 경험치·골드·레벨을 DB에서 원자적으로 올린다(동시 처치 lost update 방지).
            var levels = await AwardProgressAsync(session, share,
                session.Player!.CharacterId == killer.Player!.CharacterId ? gold : 0, ct);
            if (levels > 0)
            {
                session.PendingEvents.Add($"레벨 업! Lv {session.Player.Level}");
            }
        }

        killer.PendingEvents.Add($"{monster.Name} 처치 · +{exp} EXP · +{gold} 골드");

        if (dropCode is not null)
        {
            await using var db = new GameDbContext(_dbOptions);
            var (ok, _, _, _) = await AddItemAsync(db, killer.Player.CharacterId, dropCode, 1, ct);
            if (ok)
            {
                await db.SaveChangesAsync(ct);
                killer.PendingEvents.Add($"전리품: {ItemCatalog.Find(dropCode)?.Name ?? dropCode}");
            }
            else
            {
                killer.PendingEvents.Add("소지품이 가득 차 전리품을 놓쳤습니다");
            }
        }

        await MvpAdvanceQuestsAsync(killer, monster, ct);
        // 보상은 AwardProgressAsync 가 원자적으로 커밋했다 — 전체 행 저장으로 덮어쓰지 않는다(B5).
        await StoreKillReceiptAsync(killer.Player.CharacterId, rewardKey, new KillRewardReceipt(exp, gold, dropCode), ct);
        return (exp, gold, dropCode);
    }
}
