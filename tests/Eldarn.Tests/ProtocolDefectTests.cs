using Eldarn.Host;
using Eldarn.Persistence.Entities;
using Eldarn.Protocol;
using Eldarn.Protocol.Messages;
using Eldarn.Server;
using Eldarn.Server.Social;
using Microsoft.Extensions.Logging.Abstractions;
using Xunit;

namespace Eldarn.Tests;

/// <summary>
/// 실제 프레임을 <see cref="ClientLink"/> 에 밀어 넣는 클라이언트. 게임 코어를 직접 부르는
/// 다른 테스트와 달리, 오퍼코드 정의·프레임 해석·디스패치·전송까지 운영과 같은 경로를 지난다.
/// </summary>
internal sealed class WireClient
{
    private WireClient(FakeTransport transport, ClientLink link)
    {
        Transport = transport;
        Link = link;
    }

    public FakeTransport Transport { get; }

    public ClientLink Link { get; }

    public GameSession Session => Link.Session!;

    public static async Task<WireClient> ConnectAsync(GameCore core, string account, string character)
    {
        var transport = new FakeTransport();
        var client = new WireClient(transport, new ClientLink(core, transport, NullLogger.Instance));

        await client.SendAsync(Opcode.Login, new LoginRequest(account, "password1", string.Empty).Encode());
        var login = LoginResult.Parse(transport.Last(Opcode.LoginResult)!.Value.Body);
        Assert.True(login.Success, login.Message);

        await client.SendAsync(Opcode.CreateCharacter, new CreateCharacterRequest(character, 0).Encode());
        var list = CharacterListResponse.Parse(transport.Last(Opcode.CharacterList)!.Value.Body);
        var characterId = list.Characters.Single(c => c.Name == character).Id;

        await client.SendAsync(Opcode.EnterWorld, new EnterWorldRequest(characterId, 0).Encode());
        var enter = EnterWorldResult.Parse(transport.Last(Opcode.EnterWorldResult)!.Value.Body);
        Assert.True(enter.Success, enter.Message);

        transport.Clear();
        return client;
    }

    public Task SendAsync(Opcode opcode, byte[] body) =>
        Link.OnDataAsync(FrameCodec.Encode(opcode, body), CancellationToken.None);
}

/// <summary>
/// 프로토콜 결함 3건(docs/03-프로토콜-정본.md §11)의 회귀 테스트. 세 테스트 모두 수정 전에는
/// 실패했다(docs/evidence/protocol-defects-repro-before-20261209.log).
///   1. MailRead 가 본문을 보내지 않는다 → MailContent(155) 프레임으로 본문·보낸이·시각·첨부가 온다.
///   2. PartySettingsRequest 에 오퍼코드가 없다 → PartySettings(80) 으로 룻 규칙·공유 반경이 바뀐다.
///   3. ShopList 파서가 ShopBuyRequest 를 재사용한다 → shopId 4바이트만 보내도 상점 목록이 온다.
/// </summary>
public class ProtocolDefectTests
{
    [Fact]
    public async Task MailRead_sends_the_body_over_the_wire()
    {
        using var fixture = new GameFixture();
        var reader = await WireClient.ConnectAsync(fixture.Core, "wiremail", "우편읽는이");
        var sentAt = new DateTime(2026, 12, 1, 3, 4, 5, DateTimeKind.Utc);

        await using (var db = fixture.NewDbContext())
        {
            var item = db.Items.Single(i => i.Code == "field_ration");
            db.Mail.Add(new Mail
            {
                CharacterId = reader.Session.Player!.CharacterId,
                Subject = "선물입니다",
                Body = "본문 내용입니다",
                ItemId = item.Id,
                ItemQuantity = 2,
                Gold = 150,
                SentBy = "운영자",
                CreatedAtUtc = sentAt,
                ExpiresAtUtc = DateTime.UtcNow.AddDays(7),
            });
            await db.SaveChangesAsync();
        }

        var box = await fixture.Core.MailListAsync(reader.Session);
        var mailId = box!.Mails.Single().MailId;
        reader.Transport.Clear();

        await reader.SendAsync(Opcode.MailRead, new MailIdRequest(mailId).Encode());

        // 기존 응답은 그대로 남는다(이미 MailResult 만 읽는 클라이언트 호환).
        var result = reader.Transport.Last(Opcode.MailResult);
        Assert.NotNull(result);
        Assert.True(MailResult.Parse(result!.Value.Body).Success);

        // 본문은 MailContent(155) 로 실제 전송된다: 제목·보낸이·시각·본문·첨부·골드.
        var contentFrame = reader.Transport.Last(Opcode.MailContent);
        Assert.NotNull(contentFrame);
        var content = MailContent.Parse(contentFrame!.Value.Body);

        Assert.Equal(mailId, content.MailId);
        Assert.Equal("선물입니다", content.Subject);
        Assert.Equal("운영자", content.SentBy);
        Assert.Equal(new DateTimeOffset(sentAt).ToUnixTimeMilliseconds(), content.SentAtUnixMs);
        Assert.Equal("본문 내용입니다", content.Body);
        Assert.Equal(150, content.Gold);
        Assert.False(content.IsClaimed);
        var attachment = Assert.Single(content.Attachments);
        Assert.Equal("field_ration", attachment.ItemCode);
        Assert.Equal(2, attachment.Quantity);
        Assert.False(string.IsNullOrWhiteSpace(attachment.ItemName));

        // 읽음 표시는 그대로 남는다.
        var after = await fixture.Core.MailListAsync(reader.Session);
        Assert.True(after!.Mails.Single().IsRead);
    }

    [Fact]
    public async Task PartySettings_opcode_changes_loot_rule_and_share_radius()
    {
        using var fixture = new GameFixture();
        var leader = await WireClient.ConnectAsync(fixture.Core, "wireset-l", "규칙장");
        var member = await WireClient.ConnectAsync(fixture.Core, "wireset-m", "규칙원");
        member.Session.Entity!.X = leader.Session.Entity!.X + 1;
        member.Session.Entity.Y = leader.Session.Entity.Y;

        await leader.SendAsync(Opcode.PartyCreate, Array.Empty<byte>());
        await leader.SendAsync(Opcode.PartyInvite, new PartyInviteRequest("규칙원").Encode());
        await member.SendAsync(Opcode.PartyRespond, new PartyRespondRequest(true).Encode());
        Assert.Equal(2, leader.Session.Party!.Members.Count);
        Assert.Equal(LootRules.Sequential, leader.Session.Party.LootRule);
        leader.Transport.Clear();
        member.Transport.Clear();

        await leader.SendAsync(Opcode.PartySettings, new PartySettingsRequest(LootRules.Free, 3).Encode());

        Assert.False(leader.Transport.Closed, "파티 설정 요청을 보낸 뒤 연결이 닫혔습니다");
        var reply = leader.Transport.Last(Opcode.PartyResult);
        Assert.NotNull(reply);
        var result = PartyResult.Parse(reply!.Value.Body);
        Assert.True(result.Success, result.Message);
        Assert.Equal(LootRules.Free, result.Party!.LootRule);
        Assert.Equal(3, result.Party.ShareRadius);

        // 파티 상태와 파티원 화면에도 반영된다.
        Assert.Equal(LootRules.Free, leader.Session.Party.LootRule);
        Assert.Equal(3, leader.Session.Party.ShareRadius);
        var memberInfo = member.Transport.Last(Opcode.PartyInfo);
        Assert.NotNull(memberInfo);
        var info = PartyInfoResponse.Parse(memberInfo!.Value.Body);
        Assert.Equal(LootRules.Free, info.LootRule);
        Assert.Equal(3, info.ShareRadius);
    }

    [Fact]
    public async Task ShopList_accepts_a_shopId_only_body_and_an_empty_body()
    {
        using var fixture = new GameFixture();
        var client = await WireClient.ConnectAsync(fixture.Core, "wireshop", "상점보는이");

        // shopId 4바이트만 — 수정 전에는 ProtocolException → ErrorResult(BadRequest) 였다.
        await client.SendAsync(Opcode.ShopList, new ShopListRequest(1).Encode());

        Assert.Equal(0, client.Transport.Count(Opcode.ErrorResult));
        Assert.Equal(1, client.Transport.Count(Opcode.ShopListResult));
        var listed = ShopListResponse.Parse(client.Transport.Last(Opcode.ShopListResult)!.Value.Body);
        Assert.Equal(1, listed.ShopId);
        Assert.NotEmpty(listed.Items);

        // 빈 바디 = shopId 1 (기존 동작 유지).
        client.Transport.Clear();
        await client.SendAsync(Opcode.ShopList, Array.Empty<byte>());

        Assert.Equal(0, client.Transport.Count(Opcode.ErrorResult));
        var empty = ShopListResponse.Parse(client.Transport.Last(Opcode.ShopListResult)!.Value.Body);
        Assert.Equal(ShopListRequest.DefaultShopId, empty.ShopId);
        Assert.NotEmpty(empty.Items);
    }

    [Fact]
    public void ShopListRequest_rejects_a_truncated_shop_id()
    {
        Assert.Throws<ProtocolException>(() => ShopListRequest.Parse(new byte[] { 1, 0 }));
        Assert.Equal(ShopListRequest.DefaultShopId, ShopListRequest.Parse(Array.Empty<byte>()).ShopId);
        Assert.Equal(7, ShopListRequest.Parse(new ShopListRequest(7).Encode()).ShopId);

        // ShopBuyRequest 모양(shopId + itemCode + count)도 shopId만 읽고 나머지는 무시한다.
        var legacy = new ShopBuyRequest(3, "field_ration", 2).Encode();
        Assert.Equal(3, ShopListRequest.Parse(legacy).ShopId);
    }
}
