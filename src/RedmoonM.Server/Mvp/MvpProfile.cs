using RedmoonM.Server.Catalogs;
using RedmoonM.Server.Seeding;

namespace RedmoonM.Server.Mvp;

/// <summary>
/// 현재 프로세스가 MVP 슬라이스 데이터(seed/mvp)로 동작하는지 알려 주는 창구.
/// 기동 시 <c>Game:SeedProfile=mvp</c> 이면 <see cref="Activate"/> 가 호출되어 기존 카탈로그
/// (아이템·스킬·직업·몬스터·맵·경험치·경제)를 MVP 데이터로 갈아 끼운다.
/// 기존 seed/*.json 경로는 그대로 남아 있고, <c>SeedProfile</c> 을 비우면 예전 동작이다.
/// </summary>
public static class MvpProfile
{
    private static MvpCatalog? _catalog;

    public static MvpCatalog? Catalog => _catalog;

    public static bool Active => _catalog is not null;

    public static string Directory { get; private set; } = string.Empty;

    /// <summary>seed/mvp 를 읽어 카탈로그를 교체한다. 로더가 실패하면 예외를 그대로 올린다.</summary>
    public static MvpCatalog Activate(string directory)
    {
        var bundle = MvpSeedLoader.Load(directory);
        return Activate(bundle);
    }

    public static MvpCatalog Activate(MvpSeedBundle bundle)
    {
        var catalog = new MvpCatalog(bundle);

        // 기존 시드 런타임 경로를 그대로 쓴다: 아이템·스킬·직업·강화·경험치·경제·몬스터·맵.
        SeedWorld.Apply(MvpSeedLoader.ToLegacyBundle(bundle));

        // 월드 템플릿은 드롭률·마방·이동속도까지 담은 MVP 전용 값을 쓴다.
        ItemCatalog.Replace(catalog.ToItemDefinitions());
        SkillCatalog.Replace(catalog.ToSkillDefinitions());
        ClassCatalog.Replace(catalog.ToClassDefinitions());

        _catalog = catalog;
        Directory = bundle.Directory;
        return catalog;
    }

    /// <summary>테스트·도구가 MVP 상태를 되돌릴 때 쓴다(레거시 시드를 다시 적용).</summary>
    public static void Deactivate(string? legacyDirectory = null)
    {
        _catalog = null;
        Directory = string.Empty;
        SeedWorld.Reset();

        var resolved = legacyDirectory ?? SeedLoader.FindDirectory();
        if (resolved is not null)
        {
            SeedWorld.ApplyFromDirectory(resolved);
        }
    }
}
