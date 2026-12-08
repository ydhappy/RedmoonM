using Microsoft.EntityFrameworkCore;
using RedmoonM.Persistence;

namespace RedmoonM.Server.Catalogs;

/// <summary>
/// 확장 계보 해금 조건. 기본 6계보는 즉시 생성 가능하고, 확장 3계보는
/// 계정에 레벨 25 이상 캐릭터가 있거나, 전직 시험 퀘스트(35·45)를 완료해야 한다.
/// </summary>
public static class ClassUnlockRule
{
    public static async Task<(bool Allowed, string Message)> CheckAsync(
        GameDbContext db, long accountId, ClassDefinition classDef, CancellationToken ct = default)
    {
        if (!classDef.IsExtension)
        {
            return (true, string.Empty);
        }

        if (classDef.MinLevel > 1)
        {
            var best = await db.Characters
                .Where(c => c.AccountId == accountId && c.DeletedAtUtc == null)
                .MaxAsync(c => (int?)c.Level, ct) ?? 0;
            if (best < classDef.MinLevel)
            {
                return (false,
                    $"{classDef.Name} 계보는 레벨 {classDef.MinLevel} 이상 캐릭터가 있어야 만들 수 있습니다 (현재 최고 Lv{best})");
            }
        }

        if (classDef.RequiredQuestId > 0)
        {
            var done = await db.QuestProgress
                .Join(db.Characters, q => q.CharacterId, c => c.Id, (q, c) => new { q, c })
                .AnyAsync(x => x.c.AccountId == accountId
                               && x.q.QuestId == classDef.RequiredQuestId
                               && x.q.State == 3, ct);
            if (!done)
            {
                return (false,
                    $"{classDef.Name} 계보는 전직 시험 퀘스트 {classDef.RequiredQuestId} 완료가 필요합니다");
            }
        }

        return (true, string.Empty);
    }
}
