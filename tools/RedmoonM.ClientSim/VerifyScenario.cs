using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;

namespace RedmoonM.ClientSim;

/// <summary>
/// 재시작 복원 검증 시나리오(SV-30/§13): 로그인 → 캐릭터 목록 → 입장 후
/// 서버가 돌려준 위치·재화·레벨·경험치를 한 줄로 출력하고 끝난다. 상태를 바꾸지 않는다.
/// </summary>
internal sealed partial class SimClient
{
    private async Task RunVerifyScenarioAsync(CancellationToken ct)
    {
        var list = await ListCharactersAsync(ct);
        if (list is null || list.Characters.Count == 0)
        {
            Log("VERIFY fail: character list empty");
            Success = false;
            return;
        }

        var character = list.Characters.First();
        Log($"VERIFY character name={character.Name} id={character.Id} class={character.Class} level={character.Level}");

        var enter = await EnterWorldAsync(character.Id, ct);
        if (enter is null || !enter.Success)
        {
            Log($"VERIFY enter failed: {enter?.Message} ({enter?.Code})");
            Success = false;
            return;
        }

        Log($"VERIFY enter ok entity={enter.EntityId} map={enter.MapId} pos={enter.X},{enter.Y} " +
            $"hp={enter.Hp}/{enter.MaxHp} mp={enter.Mp}/{enter.MaxMp} level={enter.Level} exp={enter.Exp} gold={enter.Gold}");

        await SendAsync(Opcode.MvpInventory, Array.Empty<byte>(), ct);
        var invFrame = await WaitForAsync(Opcode.MvpInventoryResult, ct, TimeSpan.FromSeconds(5));
        if (invFrame is not null)
        {
            var inv = MvpInventoryResponse.Parse(invFrame.Value.Body);
            Log($"VERIFY inventory items={inv.Items.Count} gold={inv.Gold} " +
                string.Join(",", inv.Items.Select(i => $"{i.Code}:{i.Quantity}")));
        }

        Success = true;
    }
}
