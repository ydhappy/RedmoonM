using System.Data;
using Microsoft.EntityFrameworkCore;

namespace RedmoonM.Persistence;

/// <summary>
/// Brings an existing 0.1.0 database up to the 0.2.0 schema without destroying data.
/// The project does not ship EF migrations, so every change here is additive:
/// missing tables are created and missing columns are added with a default value.
/// Nothing is dropped, renamed or rewritten, so an old database keeps working.
/// </summary>
public static class SchemaMigrator
{
    private static readonly string[] TableScripts =
    {
        """
        CREATE TABLE IF NOT EXISTS "warehouse" (
            "Id" INTEGER NOT NULL CONSTRAINT "PK_warehouse" PRIMARY KEY AUTOINCREMENT,
            "CharacterId" INTEGER NOT NULL,
            "ItemId" INTEGER NOT NULL,
            "Quantity" INTEGER NOT NULL,
            "EnhanceLevel" INTEGER NOT NULL DEFAULT 0,
            "StoredAtUtc" TEXT NOT NULL
        );
        """,
        """
        CREATE TABLE IF NOT EXISTS "character_skills" (
            "Id" INTEGER NOT NULL CONSTRAINT "PK_character_skills" PRIMARY KEY AUTOINCREMENT,
            "CharacterId" INTEGER NOT NULL,
            "SkillId" TEXT NOT NULL,
            "SkillLevel" INTEGER NOT NULL DEFAULT 1,
            "LearnedAtUtc" TEXT NOT NULL
        );
        """,
        """
        CREATE TABLE IF NOT EXISTS "guilds" (
            "Id" INTEGER NOT NULL CONSTRAINT "PK_guilds" PRIMARY KEY AUTOINCREMENT,
            "Name" TEXT NOT NULL,
            "MasterCharacterId" INTEGER NOT NULL,
            "Level" INTEGER NOT NULL DEFAULT 1,
            "VaultGold" INTEGER NOT NULL DEFAULT 0,
            "Mark" INTEGER NOT NULL DEFAULT 0,
            "Notice" TEXT NOT NULL DEFAULT '',
            "CreatedAtUtc" TEXT NOT NULL
        );
        """,
        """
        CREATE TABLE IF NOT EXISTS "guild_members" (
            "Id" INTEGER NOT NULL CONSTRAINT "PK_guild_members" PRIMARY KEY AUTOINCREMENT,
            "GuildId" INTEGER NOT NULL,
            "CharacterId" INTEGER NOT NULL,
            "Rank" INTEGER NOT NULL DEFAULT 0,
            "JoinedAtUtc" TEXT NOT NULL
        );
        """,
        """
        CREATE TABLE IF NOT EXISTS "guild_vault" (
            "Id" INTEGER NOT NULL CONSTRAINT "PK_guild_vault" PRIMARY KEY AUTOINCREMENT,
            "GuildId" INTEGER NOT NULL,
            "ItemId" INTEGER NOT NULL,
            "Quantity" INTEGER NOT NULL,
            "EnhanceLevel" INTEGER NOT NULL DEFAULT 0,
            "StoredAtUtc" TEXT NOT NULL
        );
        """,
        """
        CREATE TABLE IF NOT EXISTS "blocks" (
            "Id" INTEGER NOT NULL CONSTRAINT "PK_blocks" PRIMARY KEY AUTOINCREMENT,
            "CharacterId" INTEGER NOT NULL,
            "BlockedName" TEXT NOT NULL,
            "CreatedAtUtc" TEXT NOT NULL
        );
        """,
        """
        CREATE TABLE IF NOT EXISTS "attendance" (
            "Id" INTEGER NOT NULL CONSTRAINT "PK_attendance" PRIMARY KEY AUTOINCREMENT,
            "CharacterId" INTEGER NOT NULL,
            "Day" TEXT NOT NULL,
            "Streak" INTEGER NOT NULL DEFAULT 1,
            "Gold" INTEGER NOT NULL DEFAULT 0,
            "ClaimedAtUtc" TEXT NOT NULL
        );
        """,
        """
        CREATE TABLE IF NOT EXISTS "economy_idempotency" (
            "Id" INTEGER NOT NULL CONSTRAINT "PK_economy_idempotency" PRIMARY KEY AUTOINCREMENT,
            "CharacterId" INTEGER NOT NULL,
            "RequestKey" TEXT NOT NULL,
            "Kind" TEXT NOT NULL,
            "ResultJson" TEXT NOT NULL DEFAULT '',
            "ResultHash" TEXT NOT NULL DEFAULT '',
            "CreatedAtUtc" TEXT NOT NULL
        );
        """,
        """
        CREATE TABLE IF NOT EXISTS "quest_progress" (
            "Id" INTEGER NOT NULL CONSTRAINT "PK_quest_progress" PRIMARY KEY AUTOINCREMENT,
            "CharacterId" INTEGER NOT NULL,
            "QuestId" INTEGER NOT NULL,
            "Progress" INTEGER NOT NULL DEFAULT 0,
            "State" INTEGER NOT NULL DEFAULT 1,
            "UpdatedAtUtc" TEXT NOT NULL
        );
        """,
    };

    private static readonly string[] IndexScripts =
    {
        """CREATE UNIQUE INDEX IF NOT EXISTS "IX_warehouse_CharacterId_ItemId" ON "warehouse" ("CharacterId", "ItemId");""",
        """CREATE UNIQUE INDEX IF NOT EXISTS "IX_character_skills_CharacterId_SkillId" ON "character_skills" ("CharacterId", "SkillId");""",
        """CREATE UNIQUE INDEX IF NOT EXISTS "IX_guilds_Name" ON "guilds" ("Name");""",
        """CREATE UNIQUE INDEX IF NOT EXISTS "IX_guild_members_CharacterId" ON "guild_members" ("CharacterId");""",
        """CREATE INDEX IF NOT EXISTS "IX_guild_members_GuildId" ON "guild_members" ("GuildId");""",
        """CREATE UNIQUE INDEX IF NOT EXISTS "IX_guild_vault_GuildId_ItemId" ON "guild_vault" ("GuildId", "ItemId");""",
        """CREATE UNIQUE INDEX IF NOT EXISTS "IX_blocks_CharacterId_BlockedName" ON "blocks" ("CharacterId", "BlockedName");""",
        """CREATE UNIQUE INDEX IF NOT EXISTS "IX_attendance_CharacterId_Day" ON "attendance" ("CharacterId", "Day");""",
        """CREATE UNIQUE INDEX IF NOT EXISTS "IX_quest_progress_CharacterId_QuestId" ON "quest_progress" ("CharacterId", "QuestId");""",
        """CREATE UNIQUE INDEX IF NOT EXISTS "IX_economy_idempotency_CharacterId_RequestKey" ON "economy_idempotency" ("CharacterId", "RequestKey");""",
        """CREATE INDEX IF NOT EXISTS "IX_economy_idempotency_CreatedAtUtc" ON "economy_idempotency" ("CreatedAtUtc");""",
    };

    /// <summary>Columns added after 0.1.0: (table, column, column definition).</summary>
    private static readonly (string Table, string Column, string Definition)[] Columns =
    {
        ("accounts", "GmLevel", "\"GmLevel\" INTEGER NOT NULL DEFAULT 0"),
        ("accounts", "BanUntilUtc", "\"BanUntilUtc\" TEXT NULL"),
        ("characters", "Str", "\"Str\" INTEGER NOT NULL DEFAULT 10"),
        ("characters", "Spr", "\"Spr\" INTEGER NOT NULL DEFAULT 10"),
        ("characters", "Dex", "\"Dex\" INTEGER NOT NULL DEFAULT 10"),
        ("characters", "Pow", "\"Pow\" INTEGER NOT NULL DEFAULT 10"),
        ("characters", "StatPoints", "\"StatPoints\" INTEGER NOT NULL DEFAULT 0"),
        ("characters", "Honor", "\"Honor\" INTEGER NOT NULL DEFAULT 0"),
        ("characters", "PvpKills", "\"PvpKills\" INTEGER NOT NULL DEFAULT 0"),
        ("characters", "PvpDeaths", "\"PvpDeaths\" INTEGER NOT NULL DEFAULT 0"),
        ("characters", "DeletedAtUtc", "\"DeletedAtUtc\" TEXT NULL"),
        ("inventory", "EnhanceLevel", "\"EnhanceLevel\" INTEGER NOT NULL DEFAULT 0"),
        ("inventory", "EquipSlot", "\"EquipSlot\" TEXT NOT NULL DEFAULT ''"),
        ("mail", "ExpiresAtUtc", "\"ExpiresAtUtc\" TEXT NULL"),
        ("audit_logs", "PrevHash", "\"PrevHash\" TEXT NOT NULL DEFAULT ''"),
        ("audit_logs", "Hash", "\"Hash\" TEXT NOT NULL DEFAULT ''"),
        ("audit_logs", "IpAddress", "\"IpAddress\" TEXT NOT NULL DEFAULT ''"),
        ("audit_logs", "Result", "\"Result\" TEXT NOT NULL DEFAULT 'ok'"),
        ("operators", "LastLoginIp", "\"LastLoginIp\" TEXT NOT NULL DEFAULT ''"),
        // 2026-12-09: 재화 원장 종류 구분(지급·차감·보상)과 금액 집계
        ("economy_idempotency", "Direction", "\"Direction\" TEXT NOT NULL DEFAULT ''"),
        ("economy_idempotency", "GoldDelta", "\"GoldDelta\" INTEGER NOT NULL DEFAULT 0"),
    };

    /// <summary>
    /// Creates missing schema pieces. Returns the list of changes actually applied
    /// (empty when the database was already current), which the host logs at startup.
    /// </summary>
    public static IReadOnlyList<string> EnsureSchema(GameDbContext db)
    {
        var applied = new List<string>();

        // Fresh database: EnsureCreated builds the whole 0.2.0 schema at once.
        // The game host and the manager may boot together on an empty file, so losing that race
        // (the other process created the tables first) is not an error: fall through to the
        // idempotent additive pass below, which completes anything still missing.
        bool created;
        try
        {
            created = db.Database.EnsureCreated();
        }
        catch (Microsoft.Data.Sqlite.SqliteException)
        {
            created = false;
            applied.Add("schema created concurrently by another process");
        }

        if (created)
        {
            applied.Add("fresh schema created");
            return applied;
        }

        var connection = db.Database.GetDbConnection();
        var opened = connection.State != ConnectionState.Open;
        if (opened)
        {
            connection.Open();
        }

        try
        {
            foreach (var script in TableScripts)
            {
                var table = TableOf(script);
                if (!TableExists(connection, table))
                {
                    Execute(connection, script);
                    applied.Add($"table {table}");
                }
            }

            foreach (var script in IndexScripts)
            {
                Execute(connection, script);
            }

            foreach (var (table, column, definition) in Columns)
            {
                if (!HasColumn(connection, table, column))
                {
                    Execute(connection, $"ALTER TABLE \"{table}\" ADD COLUMN {definition};");
                    applied.Add($"{table}.{column}");
                }
            }
        }
        finally
        {
            if (opened)
            {
                connection.Close();
            }
        }

        return applied;
    }

    private static string TableOf(string createScript)
    {
        var start = createScript.IndexOf("EXISTS \"", StringComparison.Ordinal);
        if (start < 0)
        {
            return "?";
        }

        start += "EXISTS \"".Length;
        var end = createScript.IndexOf('"', start);
        return end < 0 ? "?" : createScript[start..end];
    }

    /// <summary>True when the table is present in sqlite_master.</summary>
    public static bool TableExists(System.Data.Common.DbConnection connection, string table)
    {
        using var command = connection.CreateCommand();
        command.CommandText = "SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name = $name;";
        var parameter = command.CreateParameter();
        parameter.ParameterName = "$name";
        parameter.Value = table;
        command.Parameters.Add(parameter);
        return Convert.ToInt64(command.ExecuteScalar() ?? 0L) > 0;
    }

    private static int Execute(System.Data.Common.DbConnection connection, string sql)
    {
        using var command = connection.CreateCommand();
        command.CommandText = sql;
        return command.ExecuteNonQuery();
    }

    /// <summary>True when the table exists and already has the column. A missing table counts as "has".</summary>
    public static bool HasColumn(System.Data.Common.DbConnection connection, string table, string column)
    {
        using var command = connection.CreateCommand();
        command.CommandText = $"PRAGMA table_info(\"{table}\");";
        using var reader = command.ExecuteReader();
        var found = false;
        var any = false;
        while (reader.Read())
        {
            any = true;
            if (string.Equals(reader.GetString(1), column, StringComparison.OrdinalIgnoreCase))
            {
                found = true;
            }
        }

        return !any || found;
    }

    public static bool HasColumn(GameDbContext db, string table, string column)
    {
        var connection = db.Database.GetDbConnection();
        var opened = connection.State != ConnectionState.Open;
        if (opened)
        {
            connection.Open();
        }

        try
        {
            return HasColumn(connection, table, column);
        }
        finally
        {
            if (opened)
            {
                connection.Close();
            }
        }
    }
}
