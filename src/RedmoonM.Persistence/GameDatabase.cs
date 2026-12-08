using Microsoft.Data.Sqlite;
using Microsoft.EntityFrameworkCore;
using RedmoonM.Persistence.Entities;

namespace RedmoonM.Persistence;

public sealed record OperatorSeed(string Name, string Password, string Role);

/// <summary>Creates the schema, applies pragmas and seeds reference data.</summary>
public static class GameDatabase
{
    public static DbContextOptions<GameDbContext> BuildOptions(string databasePath)
    {
        var builder = new SqliteConnectionStringBuilder
        {
            DataSource = databasePath,
            Cache = SqliteCacheMode.Shared,
            Pooling = true,
            DefaultTimeout = 15,
        };

        return new DbContextOptionsBuilder<GameDbContext>()
            .UseSqlite(builder.ToString())
            .Options;
    }

    /// <summary>Creates tables when missing, switches the file to WAL and seeds items/operators.</summary>
    public static void Initialize(
        DbContextOptions<GameDbContext> options,
        IEnumerable<OperatorSeed>? operators = null,
        bool seedItems = true)
    {
        using var db = new GameDbContext(options);
        db.Database.EnsureCreated();
        ApplyPragmas(db);

        if (seedItems && !db.Items.Any())
        {
            db.Items.AddRange(DefaultItems());
            db.SaveChanges();
        }

        if (operators is not null)
        {
            foreach (var seed in operators)
            {
                var existing = db.Operators.FirstOrDefault(o => o.Name == seed.Name);
                if (existing is null)
                {
                    db.Operators.Add(new Operator
                    {
                        Name = seed.Name,
                        PasswordHash = PasswordHasher.Hash(seed.Password),
                        Role = seed.Role,
                        CreatedAtUtc = DateTime.UtcNow,
                    });
                }
            }

            db.SaveChanges();
        }
    }

    public static void ApplyPragmas(GameDbContext db)
    {
        var connection = db.Database.GetDbConnection();
        var opened = connection.State != System.Data.ConnectionState.Open;
        if (opened)
        {
            connection.Open();
        }

        try
        {
            using var command = connection.CreateCommand();
            command.CommandText = "PRAGMA journal_mode=WAL; PRAGMA busy_timeout=5000; PRAGMA synchronous=NORMAL;";
            command.ExecuteNonQuery();
        }
        finally
        {
            if (opened)
            {
                connection.Close();
            }
        }
    }

    /// <summary>Catalog shipped with a fresh database. Placeholder, self-authored content only.</summary>
    public static IReadOnlyList<Item> DefaultItems() => new List<Item>
    {
        new() { Code = "gold_pouch", Name = "금화 주머니", Kind = 0, SellPrice = 0, Description = "운영 지급용 묶음 아이템." },
        new() { Code = "wooden_sword", Name = "목검", Kind = 1, Attack = 5, SellPrice = 30, Description = "초보 모험가의 첫 무기." },
        new() { Code = "iron_sword", Name = "철검", Kind = 1, Attack = 12, SellPrice = 120, Description = "표준적인 한손 검." },
        new() { Code = "leather_armor", Name = "가죽 갑옷", Kind = 2, Defense = 4, SellPrice = 80, Description = "가볍고 값싼 방어구." },
        new() { Code = "field_ration", Name = "비상 식량", Kind = 3, MaxStack = 20, SellPrice = 10, Description = "HP를 30 회복한다." },
        new() { Code = "moon_shard", Name = "달빛 조각", Kind = 0, SellPrice = 25, Description = "몬스터가 떨어뜨리는 재료." },
        new() { Code = "spirit_stone", Name = "영혼석", Kind = 4, SellPrice = 0, Description = "퀘스트 전용 아이템." },
    };
}
