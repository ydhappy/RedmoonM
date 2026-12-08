using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;

namespace RedmoonM.ClientSim;

/// <summary>
/// MVP 슬라이스 스모크 시나리오(docs/13 §4 확정 메시지).
/// 로그인 → 캐릭터 생성 → 입장 → 이동 → 스킬(effect) → NPC 상점(shopList·shopBuy·shopSell) →
/// 퀘스트(interact·questUpdate·questAccept). TCP 와 WebSocket 양쪽에서 같은 경로를 탄다.
/// </summary>
internal sealed partial class SimClient
{
    private async Task RunMvpScenarioAsync(CancellationToken ct)
    {
        var failures = 0;
        var step = 0;
        void Step(string name) => Log($"MVP[{++step}] {name}");
        void Check(bool condition, string what)
        {
            if (condition)
            {
                Log($"  ok  {what}");
                return;
            }

            Log($"  FAIL {what}");
            failures++;
        }

        // 0) 첫 스냅샷(위치·주변 엔티티)
        Step("snapshot");
        var snapshot = await WaitForSnapshotAsync(ct, TimeSpan.FromSeconds(5));
        Check(snapshot is not null, "world snapshot received");
        if (snapshot is null)
        {
            Success = false;
            Log($"MVP SCENARIO DONE failures={failures}");
            return;
        }

        Log($"  pos={snapshot.X},{snapshot.Y} entities={snapshot.Entities.Count} hp={snapshot.Hp}/{snapshot.MaxHp} lv={snapshot.Level}");
        var monsters = snapshot.Entities.Where(e => e.Kind == EntitySnapshot.KindMonster).ToList();
        var npcs = snapshot.Entities.Where(e => e.Kind == 2).ToList();
        // 2026-12-09: 이동 격자가 world.json(256×192) 대륙이 되어 좌표가 고정값이 아니다.
        // 상점 상인(7001)·촌장(7002)은 스냅샷의 NPC 이름으로 찾아 옆 칸으로 간다.
        var shopNpc = npcs.FirstOrDefault(n => n.Name == "상점 상인") ?? npcs.FirstOrDefault();
        var elderNpc = npcs.FirstOrDefault(n => n.Name == "촌장") ?? npcs.LastOrDefault();
        Check(monsters.Count > 0, $"monsters spawn (start village) = {monsters.Count}");
        Check(npcs.Count > 0, $"npcs in snapshot = {npcs.Count}");

        // 1) 스킬 — 가장 가까운 몬스터에게 강타(10001), 붙어 있지 않으면 회전 베기(10003)로 주변을 친다.
        Step("useSkill");
        var adjacent = snapshot.Entities
            .Where(e => e.Kind == EntitySnapshot.KindMonster && e.Hp > 0)
            .OrderBy(e => Math.Abs(e.X - snapshot.X) + Math.Abs(e.Y - snapshot.Y))
            .FirstOrDefault();
        var near = adjacent is not null && Math.Abs(adjacent.X - snapshot.X) + Math.Abs(adjacent.Y - snapshot.Y) <= 1;
        var skillId = near ? 10001 : 10003;
        var skillTarget = near ? adjacent!.EntityId : 0;
        Log($"  skill={skillId} target={skillTarget} (nearest={adjacent?.Name ?? "none"})");
        await SendAsync(Opcode.MvpUseSkill, new MvpUseSkillRequest(skillId, skillTarget).Encode(), ct);
        var effectFrame = await WaitForAsync(Opcode.MvpEffect, ct, TimeSpan.FromSeconds(5));
        Check(effectFrame is not null, "effect{skillId,x,y,targets[]} received");
        if (effectFrame is not null)
        {
            var effect = MvpEffectResponse.Parse(effectFrame.Value.Body);
            Log($"  effect skill={effect.SkillId} fx={effect.Code} at={effect.X},{effect.Y} targets={effect.Targets.Count} mp={effect.MpLeft} cd={effect.CooldownMs}");
            Check(effect.SkillId == skillId, $"skill id echoes {skillId}");
            Check(effect.Targets.Count > 0, "skill hit at least one monster");
        }

        // 2) 소지품
        Step("inventory");
        await SendAsync(Opcode.MvpInventory, Array.Empty<byte>(), ct);
        var invFrame = await WaitForAsync(Opcode.MvpInventoryResult, ct, TimeSpan.FromSeconds(5));
        Check(invFrame is not null, "inventory{items[],gold} received");
        long goldBefore = 0;
        if (invFrame is not null)
        {
            var inv = MvpInventoryResponse.Parse(invFrame.Value.Body);
            goldBefore = inv.Gold;
            Log($"  inventory items={inv.Items.Count} gold={inv.Gold}");
        }

        // 3) 상점 상인(7001)에게 이동 → interact → shopList
        Step("move to merchant + interact 7001");
        if (shopNpc is null)
        {
            Check(false, "shop npc visible in the snapshot");
            Success = false;
            return;
        }

        Check(await MoveToAsync(shopNpc.X, shopNpc.Y + 1, ct), $"moved next to the merchant ({shopNpc.X},{shopNpc.Y + 1})");
        await SendAsync(Opcode.MvpInteract, new MvpInteractRequest(7001).Encode(), ct);
        var dialogFrame = await WaitForAsync(Opcode.MvpNpcDialog, ct, TimeSpan.FromSeconds(5));
        Check(dialogFrame is not null, "npcDialog received");
        if (dialogFrame is not null)
        {
            var dialog = MvpNpcDialogResponse.Parse(dialogFrame.Value.Body);
            Log($"  npc {dialog.Name} kind={MvpNpcKinds.ToCode(dialog.Kind)} text=\"{dialog.Text}\" options={dialog.Options.Count}");
            Check(dialog.NpcId == 7001 && dialog.Kind == MvpNpcKinds.Shop, "shop npc dialog (kind=shop)");
        }

        var shopFrame = await WaitForAsync(Opcode.MvpShopList, ct, TimeSpan.FromSeconds(5));
        Check(shopFrame is not null, "shopList received");
        MvpShopItem? potion = null;
        if (shopFrame is not null)
        {
            var shop = MvpShopListResponse.Parse(shopFrame.Value.Body);
            potion = shop.Items.FirstOrDefault(i => i.ItemId == 2001) ?? shop.Items.FirstOrDefault();
            Log($"  shop {shop.Title} items={string.Join(",", shop.Items.Select(i => $"{i.Code}:{i.Price}/{i.SellPrice}"))}");
            Check(shop.Items.Count > 0, "merchant stock not empty");
        }

        // 4) 구매 → 판매 왕복
        if (potion is not null)
        {
            Step($"shopBuy {potion.ItemId} x1");
            var buyRequestId = $"sim-buy-{_account}-{Guid.NewGuid():N}"[..40];
            await SendAsync(Opcode.MvpShopBuy, new MvpShopBuyRequest(potion.ItemId, 1, buyRequestId).Encode(), ct);
            var buyFrame = await WaitForAsync(Opcode.MvpInventoryResult, ct, TimeSpan.FromSeconds(5));
            Check(buyFrame is not null, "inventory after shopBuy");
            int slot = 0;
            if (buyFrame is not null)
            {
                var inv = MvpInventoryResponse.Parse(buyFrame.Value.Body);
                var bought = inv.Items.FirstOrDefault(i => i.ItemId == potion.ItemId);
                slot = bought?.Slot ?? 0;
                Log($"  bought {potion.Code} slot={slot} qty={bought?.Quantity} gold={inv.Gold}");
                Check(bought is not null, "bought item is in the bag");
                Check(inv.Gold == goldBefore - potion.Price, $"gold -{potion.Price}");
            }

            if (slot > 0)
            {
                Step($"shopSell slot {slot} x1");
                var sellRequestId = $"sim-sell-{_account}-{Guid.NewGuid():N}"[..40];
                await SendAsync(Opcode.MvpShopSell, new MvpShopSellRequest(slot, 1, sellRequestId).Encode(), ct);
                var sellFrame = await WaitForAsync(Opcode.MvpInventoryResult, ct, TimeSpan.FromSeconds(5));
                Check(sellFrame is not null, "inventory after shopSell");
                if (sellFrame is not null)
                {
                    var inv = MvpInventoryResponse.Parse(sellFrame.Value.Body);
                    Log($"  sold slot={slot} gold={inv.Gold}");
                    Check(inv.Gold == goldBefore - potion.Price + potion.SellPrice, $"gold +{potion.SellPrice} back");
                }
            }
        }
        else
        {
            failures++;
        }

        // 5) 촌장(7002)에게 이동 → interact → questAccept
        Step("move to elder + interact 7002");
        if (elderNpc is null)
        {
            Check(false, "quest npc visible in the snapshot");
            Success = false;
            return;
        }

        Check(await MoveToAsync(elderNpc.X, elderNpc.Y + 1, ct), $"moved next to the elder ({elderNpc.X},{elderNpc.Y + 1})");
        await SendAsync(Opcode.MvpInteract, new MvpInteractRequest(7002).Encode(), ct);
        var elderFrame = await WaitForAsync(Opcode.MvpNpcDialog, ct, TimeSpan.FromSeconds(5));
        Check(elderFrame is not null, "elder npcDialog received");
        if (elderFrame is not null)
        {
            var dialog = MvpNpcDialogResponse.Parse(elderFrame.Value.Body);
            Log($"  npc {dialog.Name} kind={MvpNpcKinds.ToCode(dialog.Kind)} text=\"{dialog.Text}\"");
            Check(dialog.Kind == MvpNpcKinds.Quest, "quest npc dialog (kind=quest)");
        }

        Step("questAccept 9001");
        await SendAsync(Opcode.MvpQuestAccept, new MvpQuestAcceptRequest(9001).Encode(), ct);
        var questFrame = await WaitForAsync(Opcode.MvpQuestUpdate, ct, TimeSpan.FromSeconds(5));
        Check(questFrame is not null, "questUpdate received");
        if (questFrame is not null)
        {
            var quest = MvpQuestUpdate.Parse(questFrame.Value.Body);
            Log($"  quest {quest.QuestId} ({quest.Title}) {quest.Progress}/{quest.Goal} state={quest.State}");
            Check(quest.QuestId == 9001 && quest.Goal == 5, "quest 9001 accepted with goal 5");
            Check(quest.State is MvpQuestStates.Active or MvpQuestStates.Available, "quest state active");
        }

        Success = failures == 0;
        Log($"MVP SCENARIO DONE steps={step} failures={failures}");
    }

    private async Task<WorldSnapshot?> WaitForSnapshotAsync(CancellationToken ct, TimeSpan timeout)
    {
        var deadline = DateTime.UtcNow.Add(timeout);
        while (DateTime.UtcNow < deadline)
        {
            await DrainAsync(ct);
            if (_lastSnapshot is not null)
            {
                return _lastSnapshot;
            }

            await Task.Delay(50, ct);
        }

        return null;
    }

    /// <summary>이동 요청을 보내고 스냅샷이 목표 좌표를 확인할 때까지 기다린다(최대 8타일/요청).</summary>
    private async Task<bool> MoveToAsync(int x, int y, CancellationToken ct)
    {
        for (var attempt = 0; attempt < 4; attempt++)
        {
            var me = _lastSnapshot;
            if (me is null)
            {
                return false;
            }

            if (me.X == x && me.Y == y)
            {
                return true;
            }

            var stepX = me.X + Math.Clamp(x - me.X, -8, 8);
            var stepY = me.Y + Math.Clamp(y - me.Y, -8, 8);
            await SendAsync(Opcode.Move, new MoveRequest(stepX, stepY, ++_sequence).Encode(), ct);

            var until = DateTime.UtcNow.AddSeconds(2);
            while (DateTime.UtcNow < until)
            {
                await DrainAsync(ct);
                if (_lastSnapshot is { } latest && latest.X == stepX && latest.Y == stepY)
                {
                    break;
                }

                await Task.Delay(50, ct);
            }
        }

        return _lastSnapshot is { } final && final.X == x && final.Y == y;
    }
}
