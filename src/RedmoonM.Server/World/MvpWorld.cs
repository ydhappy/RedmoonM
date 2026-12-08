using RedmoonM.Server.Seeding;

namespace RedmoonM.Server.World;

/// <summary>
/// seed-mvp <c>world.json</c> 의 런타임 지형·지역·포털 (docs/23 월드맵 설계 1차: 단일 존 + 지역 판정).
/// <list type="bullet">
/// <item>이동 판정: <c>walkable</c> 타일(모래·풀·숲·길·유적·다리)만 걸을 수 있다. 바다·강·산·절벽·성벽은 막힌다.</item>
/// <item>지역 판정: <see cref="RegionAt"/> 로 현재 지역(<c>dawn_plaza</c> 등)을 돌려준다.</item>
/// <item>포털: 출발 타일에서 <see cref="PortalFrom"/> 이 목적지 좌표를 준다(8개).</item>
/// <item>스폰: <see cref="SpawnFor"/> 가 마을 스폰 좌표를 준다(4곳).</item>
/// </list>
/// </summary>
public sealed class MvpWorld
{
    private readonly Dictionary<string, MvpWorldRegion> _regions;
    private readonly Dictionary<string, MvpWorldSpawn> _spawns;
    private readonly Dictionary<(int X, int Y), MvpWorldPortal> _portalsFrom;
    private readonly HashSet<int> _walkable;
    private readonly IReadOnlyList<IReadOnlyList<int>> _grid;

    public MvpWorld(MvpWorldDef def)
    {
        Def = def;
        _walkable = def.Walkable.ToHashSet();
        _grid = def.Grid;
        _regions = def.Regions.ToDictionary(r => r.Id, StringComparer.OrdinalIgnoreCase);
        _spawns = def.Spawns.ToDictionary(s => s.Region, StringComparer.OrdinalIgnoreCase);
        _portalsFrom = new Dictionary<(int X, int Y), MvpWorldPortal>();
        foreach (var portal in def.Portals)
        {
            _portalsFrom.TryAdd((portal.FromX, portal.FromY), portal);
        }
    }

    public MvpWorldDef Def { get; }

    public int Width => Def.Width;

    public int Height => Def.Height;

    public int TileSize => Def.TileSize;

    public IReadOnlyList<MvpWorldPortal> Portals => Def.Portals;

    public IReadOnlyList<MvpWorldRegion> Regions => Def.Regions;

    /// <summary>격자 값(범위 밖은 -1).</summary>
    public int TileAt(int x, int y) =>
        x < 0 || y < 0 || y >= _grid.Count || x >= _grid[y].Count ? -1 : _grid[y][x];

    /// <summary>걸을 수 있는 칸인가(격자 밖은 false).</summary>
    public bool IsWalkable(int x, int y) => _walkable.Contains(TileAt(x, y));

    public MvpWorldRegion? Region(string? id) =>
        id is not null && _regions.TryGetValue(id, out var region) ? region : null;

    /// <summary>좌표가 속한 지역. 지역 목록 순서에서 처음 맞는 사각형을 쓴다(마을이 바다·강보다 앞).</summary>
    public MvpWorldRegion? RegionAt(int x, int y)
    {
        foreach (var region in Def.Regions)
        {
            if (x >= region.X && x < region.X + region.W && y >= region.Y && y < region.Y + region.H)
            {
                return region;
            }
        }

        return null;
    }

    /// <summary>출발 타일의 포털(없으면 null).</summary>
    public MvpWorldPortal? PortalFrom(int x, int y) =>
        _portalsFrom.TryGetValue((x, y), out var portal) ? portal : null;

    /// <summary>지역의 마을 스폰 좌표(world.json spawns). 없으면 null.</summary>
    public (int X, int Y)? SpawnFor(string? regionId) =>
        regionId is not null && _spawns.TryGetValue(regionId, out var spawn) ? (spawn.X, spawn.Y) : null;

    /// <summary>
    /// 플라자 상세 배치(map-plaza 16×9)를 지역 사각형(dawn_plaza 40×30) 가운데에 얹을 때의 좌표 오프셋.
    /// 두 정본의 격자 크기가 달라(16×9 ↔ 256×192) 마을 배치를 지역 중앙에 놓는 규칙을 쓴다(docs/23 §5).
    /// </summary>
    public (int X, int Y) RegionOffset(string regionId, int localWidth, int localHeight)
    {
        var region = Region(regionId);
        if (region is null)
        {
            return (0, 0);
        }

        return (region.X + Math.Max(0, (region.W - localWidth) / 2), region.Y + Math.Max(0, (region.H - localHeight) / 2));
    }

    /// <summary>
    /// 가장 가까운 걸을 수 있는 칸으로 스냅한다(건설기와 같은 규칙). <paramref name="regionId"/> 가 있으면
    /// 그 지역 사각형 안에서만 찾는다. 반경 안에 없으면 원래 좌표를 돌려준다.
    /// </summary>
    public (int X, int Y) SnapToWalkable(int x, int y, string? regionId = null, int radius = 8)
    {
        if (IsWalkable(x, y))
        {
            return (x, y);
        }

        var region = Region(regionId);
        (int X, int Y)? best = null;
        var bestDistance = int.MaxValue;

        for (var dy = -radius; dy <= radius; dy++)
        {
            for (var dx = -radius; dx <= radius; dx++)
            {
                var nx = x + dx;
                var ny = y + dy;
                if (!IsWalkable(nx, ny))
                {
                    continue;
                }

                if (region is not null &&
                    (nx < region.X || nx >= region.X + region.W || ny < region.Y || ny >= region.Y + region.H))
                {
                    continue;
                }

                var distance = Math.Abs(dx) + Math.Abs(dy);
                if (distance < bestDistance)
                {
                    bestDistance = distance;
                    best = (nx, ny);
                }
            }
        }

        return best ?? (x, y);
    }

    /// <summary>
    /// 두 칸 사이의 직선 경로가 모두 걸을 수 있는가(서버 권위 이동 판정).
    /// 클라이언트는 최대 8칸을 한 번에 보내므로, 중간에 강·성벽을 가로지르는 요청을 막는다.
    /// </summary>
    public bool HasWalkablePath(int fromX, int fromY, int toX, int toY)
    {
        var steps = Math.Max(Math.Abs(toX - fromX), Math.Abs(toY - fromY));
        if (steps == 0)
        {
            return IsWalkable(toX, toY);
        }

        for (var i = 1; i <= steps; i++)
        {
            var x = fromX + (int)Math.Round((toX - fromX) * (double)i / steps, MidpointRounding.AwayFromZero);
            var y = fromY + (int)Math.Round((toY - fromY) * (double)i / steps, MidpointRounding.AwayFromZero);
            if (!IsWalkable(x, y))
            {
                return false;
            }
        }

        return true;
    }
}
