using System.Diagnostics;
using System.Net.Sockets;
using RedmoonM.Protocol;
using RedmoonM.Protocol.Messages;

namespace RedmoonM.ClientSim;

/// <summary>
/// End-to-end scenario: login server → ticket → character → party → guild → trade → combat → mail.
/// The runner drives one character; the other simulated clients answer party/trade invitations.
/// </summary>
internal sealed partial class SimClient
{
    private long _gold;
    private long _rationEntryId;
    private bool _partnerAcceptedParty;
    private bool _partnerOffered;
    private bool _partnerConfirmed;
    private int _scenarioFailures;

    /// <summary>Talks to the login server (5554) and returns a one-time game ticket.</summary>
    private async Task<string?> ObtainTicketAsync(CancellationToken ct)
    {
        using var client = new TcpClient { NoDelay = true };
        try
        {
            await client.ConnectAsync(_options.Host, _options.LoginPort, ct);
            var stream = client.GetStream();
            var decoder = new FrameDecoder();

            async Task Send(string account, string password)
            {
                var frame = FrameCodec.Encode(Opcode.AuthLogin,
                    new AuthLoginRequest(account, password).Encode());
                await stream.WriteAsync(frame, ct);
                await stream.FlushAsync(ct);
            }

            async Task<FrameMessage?> ReadAsync(TimeSpan timeout)
            {
                using var timeoutCts = CancellationTokenSource.CreateLinkedTokenSource(ct);
                timeoutCts.CancelAfter(timeout);
                var buffer = new byte[4096];
                while (!timeoutCts.IsCancellationRequested)
                {
                    if (decoder.TryRead(out var frame))
                    {
                        return frame;
                    }

                    int read;
                    try
                    {
                        read = await stream.ReadAsync(buffer, timeoutCts.Token);
                    }
                    catch (OperationCanceledException)
                    {
                        return null;
                    }

                    if (read <= 0)
                    {
                        return null;
                    }

                    decoder.Feed(buffer.AsSpan(0, read));
                }

                return null;
            }

            await Send(_account, _options.Password);
            var loginFrame = await ReadAsync(TimeSpan.FromSeconds(5));
            if (loginFrame is null)
            {
                Log("LOGIN_SERVER no response");
                return null;
            }

            var login = AuthLoginResult.Parse(loginFrame.Value.Body);
            if (!login.Success)
            {
                Log($"LOGIN_SERVER fail: {login.Message} ({login.Code})");
                return null;
            }

            Log($"LOGIN_SERVER ok account={login.AccountName} chars={login.CharacterCount} created={login.AccountCreated}");

            var ticketFrame = FrameCodec.Encode(Opcode.AuthSelectServer,
                new AuthSelectServerRequest(login.AuthToken, 1).Encode());
            await stream.WriteAsync(ticketFrame, ct);
            await stream.FlushAsync(ct);

            var responseFrame = await ReadAsync(TimeSpan.FromSeconds(5));
            if (responseFrame is null)
            {
                Log("LOGIN_SERVER ticket: no response");
                return null;
            }

            var ticket = AuthTicketResponse.Parse(responseFrame.Value.Body);
            if (!ticket.Success)
            {
                Log($"LOGIN_SERVER ticket fail: {ticket.Message} ({ticket.Code})");
                return null;
            }

            Log($"LOGIN_SERVER ticket ok server={ticket.ServerName} {ticket.Host}:{ticket.Port} ttl={ticket.ExpiresInSeconds}s");
            return ticket.Ticket;
        }
        catch (Exception ex)
        {
            Log($"LOGIN_SERVER error: {ex.GetType().Name}: {ex.Message}");
            return null;
        }
    }

    // ---------------------------------------------------------------- runner

    private async Task RunScenarioAsync(DateTimeOffset deadline, CancellationToken ct, string partnerName)
    {
        var step = 0;
        void Step(string name) => Log($"SCENARIO[{++step}] {name}");

        Step("inventory");
        var inventory = await RequestAsync(Opcode.InventoryList, Array.Empty<byte>(), Opcode.InventoryListResult, ct);
        if (inventory is not null)
        {
            var bag = InventoryListResponse.Parse(inventory.Value.Body);
            _gold = bag.Gold;
            _rationEntryId = bag.Items.FirstOrDefault(i => i.ItemCode == "field_ration")?.EntryId ?? 0;
            Log($"  inventory items={bag.Items.Count} gold={bag.Gold} rationEntry={_rationEntryId}");
        }

        Step("skill list + learn");
        var skills = await RequestAsync(Opcode.SkillList, Array.Empty<byte>(), Opcode.SkillListResult, ct);
        if (skills is not null)
        {
            var list = SkillListResponse.Parse(skills.Value.Body);
            var learnable = list.Skills.FirstOrDefault(s => !s.Learned && s.UnlockLevel <= _level);
            Log($"  skills={list.Skills.Count} spirit={list.Spirit} learnable={learnable?.SkillId ?? "none"}");
            if (learnable is not null)
            {
                var learned = await RequestAsync(Opcode.SkillLearn,
                    new SkillLearnRequest(learnable.SkillId).Encode(), Opcode.SkillLearnResult, ct);
                if (learned is not null)
                {
                    var result = SkillLearnResult.Parse(learned.Value.Body);
                    Log($"  learn {learnable.SkillId} ok={result.Success} {result.Message}");
                    if (!result.Success)
                    {
                        _scenarioFailures++;
                    }
                }
            }
        }

        Step("party create + invite");
        var party = await RequestAsync(Opcode.PartyCreate, Array.Empty<byte>(), Opcode.PartyInfo, ct);
        Log($"  party created={party is not null}");
        var invite = await RequestAsync(Opcode.PartyInvite, new PartyInviteRequest(partnerName).Encode(), Opcode.PartyResult, ct);
        if (invite is not null)
        {
            var result = PartyResult.Parse(invite.Value.Body);
            Log($"  invite ok={result.Success} {result.Message}");
            if (!result.Success)
            {
                _scenarioFailures++;
            }
        }

        // Wait for the partner to accept: the server pushes a fresh PartyInfo to every member.
        var partyInfo = await WaitForAsync(Opcode.PartyInfo, ct, TimeSpan.FromSeconds(5));
        if (partyInfo is not null)
        {
            var info = PartyInfoResponse.Parse(partyInfo.Value.Body);
            Log($"  party members={info.Members.Count} loot={info.LootRule} radius={info.ShareRadius}");
        }

        Step("guild create");
        var guildName = $"{_options.AccountPrefix}길드{_index:00}";
        var guild = await RequestAsync(Opcode.GuildCreate, new GuildCreateRequest(guildName).Encode(), Opcode.GuildResult, ct);
        if (guild is not null)
        {
            var result = GuildResult.Parse(guild.Value.Body);
            Log($"  guild ok={result.Success} {result.Message} id={result.GuildId}");
            if (!result.Success)
            {
                _scenarioFailures++;
            }
        }

        var guildInfo = await RequestAsync(Opcode.GuildInfoRequest, Array.Empty<byte>(), Opcode.GuildInfo, ct);
        if (guildInfo is not null)
        {
            var info = GuildInfoResponse.Parse(guildInfo.Value.Body);
            Log($"  guild {info.Name} members={info.Members.Count} vault={info.VaultGold}");
        }

        Step("trade");
        var tradeRequest = await RequestAsync(Opcode.TradeRequest, new TradeRequestRequest(partnerName).Encode(), Opcode.TradeResult, ct);
        if (tradeRequest is not null)
        {
            Log($"  trade request: {TradeResult.Parse(tradeRequest.Value.Body).Message}");
        }

        var state = await WaitForAsync(Opcode.TradeState, ct, TimeSpan.FromSeconds(5));
        if (state is not null && _rationEntryId > 0)
        {
            var open = TradeStateResponse.Parse(state.Value.Body);
            Log($"  trade open with {open.PartnerName}");
            var offer = new TradeOfferRequest(0, new[] { new TradeItem(_rationEntryId, "field_ration", "비상 식량", 1, 0) });
            await SendAsync(Opcode.TradeOfferRequest, offer.Encode(), ct);
            await WaitForAsync(Opcode.TradeResult, ct, TimeSpan.FromSeconds(3));

            // Wait for the partner's side to appear, then confirm (an offer change clears confirmations).
            var partnerOffer = await WaitForTradeOfferAsync(ct, TimeSpan.FromSeconds(5));
            Log($"  partner offer visible={partnerOffer}");

            await SendAsync(Opcode.TradeConfirm, new TradeConfirmRequest(true).Encode(), ct);
            var done = await WaitForAsync(Opcode.TradeResult, ct, TimeSpan.FromSeconds(8));
            if (done is not null)
            {
                var result = TradeResult.Parse(done.Value.Body);
                Log($"  trade result ok={result.Success} {result.Message}");
                if (!result.Success)
                {
                    _scenarioFailures++;
                }
            }
        }
        else
        {
            Log("  trade did not open");
            _scenarioFailures++;
        }

        Step("mail send + claim");
        var mail = await RequestAsync(Opcode.MailSend,
            new MailSendRequest(_characterName, "시나리오 우편", "자동 시나리오에서 보낸 우편입니다", "field_ration", 1, 0).Encode(),
            Opcode.MailResult, ct);
        if (mail is not null)
        {
            var result = MailResult.Parse(mail.Value.Body);
            Log($"  mail send ok={result.Success} {result.Message} id={result.MailId}");
            if (result.Success)
            {
                var list = await RequestAsync(Opcode.MailList, Array.Empty<byte>(), Opcode.MailListResult, ct);
                if (list is not null)
                {
                    var box = MailListResponse.Parse(list.Value.Body);
                    var target = box.Mails.FirstOrDefault(m => m.MailId == result.MailId);
                    Log($"  mailbox={box.Mails.Count} unread={box.Unread} target={target?.Subject}");
                    if (target is not null)
                    {
                        var claim = await RequestAsync(Opcode.MailClaim, new MailIdRequest(target.MailId).Encode(), Opcode.MailResult, ct);
                        if (claim is not null)
                        {
                            var claimed = MailResult.Parse(claim.Value.Body);
                            Log($"  mail claim ok={claimed.Success} {claimed.Message}");
                            if (!claimed.Success)
                            {
                                _scenarioFailures++;
                            }
                        }
                    }
                }
            }
            else
            {
                _scenarioFailures++;
            }
        }

        Step("shop buy + sell");
        var shop = await RequestAsync(Opcode.ShopList,
            new ShopBuyRequest(1, string.Empty, 0).Encode(), Opcode.ShopListResult, ct);
        if (shop is not null)
        {
            var list = ShopListResponse.Parse(shop.Value.Body);
            Log($"  shop {list.Title} stock={list.Items.Count}");
            var cheapest = list.Items.FirstOrDefault(i => i.ItemCode == "field_ration")
                           ?? list.Items.OrderBy(i => i.Price).FirstOrDefault();
            if (cheapest is not null)
            {
                var buy = await RequestAsync(Opcode.ShopBuy,
                    new ShopBuyRequest(1, cheapest.ItemCode, 1).Encode(), Opcode.ShopResult, ct);
                if (buy is not null)
                {
                    var result = ShopResult.Parse(buy.Value.Body);
                    Log($"  buy {cheapest.ItemCode} ok={result.Success} {result.Message}");
                }
            }
        }

        Step("quest + attendance + ranking");
        var quests = await RequestAsync(Opcode.QuestList, Array.Empty<byte>(), Opcode.QuestListResult, ct);
        if (quests is not null)
        {
            var list = QuestListResponse.Parse(quests.Value.Body);
            Log($"  quests={list.Quests.Count}");
            var offer = list.Quests.FirstOrDefault(q => q.State == QuestStates.Available);
            if (offer is not null)
            {
                var accept = await RequestAsync(Opcode.QuestAccept, new QuestIdRequest(offer.QuestId).Encode(), Opcode.QuestResult, ct);
                if (accept is not null)
                {
                    Log($"  accept quest {offer.QuestId}: {QuestResult.Parse(accept.Value.Body).Message}");
                }
            }
        }

        var attendance = await RequestAsync(Opcode.AttendanceClaim, Array.Empty<byte>(), Opcode.AttendanceResult, ct);
        if (attendance is not null)
        {
            var result = AttendanceResult.Parse(attendance.Value.Body);
            Log($"  attendance ok={result.Success} {result.Message}");
        }

        var ranking = await RequestAsync(Opcode.RankingRequest, new RankingRequest(RankingKinds.Level).Encode(), Opcode.RankingList, ct);
        if (ranking is not null)
        {
            var list = RankingListResponse.Parse(ranking.Value.Body);
            Log($"  ranking entries={list.Entries.Count} first={list.Entries.FirstOrDefault()?.Name}");
        }

        Step("combat");
        var kills = await FightAsync(ct, TimeSpan.FromSeconds(20));
        Log($"  combat kills={kills}");

        Log($"SCENARIO DONE failures={_scenarioFailures}");
        if (_scenarioFailures == 0)
        {
            Success = true;
        }
    }

    /// <summary>Runs the --gm commands and prints the server's private reply for each one.</summary>
    private async Task RunGmCommandsAsync(CancellationToken ct)
    {
        var failures = 0;
        var refused = 0;
        foreach (var command in _options.GmCommands)
        {
            Log($"GM> {command}");
            await SendAsync(Opcode.GmCommand, new GmCommandRequest(command).Encode(), ct);

            var reply = await WaitForAsync(Opcode.ChatDelivered, ct, TimeSpan.FromSeconds(5));
            if (reply is not null)
            {
                var chat = ChatDelivered.Parse(reply.Value.Body);
                Log($"GM< {chat.Text}");
                if (chat.Text.StartsWith("✗", StringComparison.Ordinal))
                {
                    refused++; // deliberate negative checks (permission, self-sanction, unknown command)
                }
            }
            else
            {
                Log("GM< (응답 없음)");
                failures++;
            }

            // Drain any follow-up packets (chip damage, inventory refresh) so they do not pile up.
            await DrainAsync(ct);
        }

        Success = failures == 0;
        Log($"GM SCENARIO DONE commands={_options.GmCommands.Count} replied={_options.GmCommands.Count - failures} refused={refused} noReply={failures}");
    }

    /// <summary>Waits for a TradeState in which the partner has put something up.</summary>
    private async Task<bool> WaitForTradeOfferAsync(CancellationToken ct, TimeSpan timeout)
    {
        var deadline = DateTime.UtcNow.Add(timeout);
        while (DateTime.UtcNow < deadline)
        {
            var frame = await WaitForAsync(Opcode.TradeState, ct, TimeSpan.FromMilliseconds(500));
            if (frame is not null)
            {
                var state = TradeStateResponse.Parse(frame.Value.Body);
                if (state.Active && (state.PartnerGold > 0 || state.PartnerItems.Count > 0))
                {
                    return true;
                }
            }
        }

        return false;
    }

    private async Task<int> FightAsync(CancellationToken ct, TimeSpan budget)
    {
        var until = DateTime.UtcNow.Add(budget);
        var kills = 0;
        while (DateTime.UtcNow < until)
        {
            await DrainAsync(ct);
            if (_lastSnapshot?.Entities.FirstOrDefault(e => e.EntityId == _lastSnapshot.SelfEntityId) is not { } me)
            {
                await Task.Delay(100, ct);
                continue;
            }

            var target = _lastSnapshot.Entities
                .Where(e => e.Kind == EntitySnapshot.KindMonster && e.Hp > 0)
                .OrderBy(e => Math.Abs(e.X - me.X) + Math.Abs(e.Y - me.Y))
                .FirstOrDefault();

            if (target is null)
            {
                await Task.Delay(200, ct);
                continue;
            }

            var distance = Math.Abs(target.X - me.X) + Math.Abs(target.Y - me.Y);
            if (distance <= 3)
            {
                await SendAsync(Opcode.Attack, new AttackRequest(target.EntityId, ++_sequence).Encode(), ct);
            }
            else
            {
                var dx = Math.Sign(target.X - me.X) * Math.Min(8, Math.Abs(target.X - me.X));
                var dy = Math.Sign(target.Y - me.Y) * Math.Min(8, Math.Abs(target.Y - me.Y));
                await SendAsync(Opcode.Move, new MoveRequest(me.X + dx, me.Y + dy, ++_sequence).Encode(), ct);
            }

            await Task.Delay(250, ct);
            kills = _kills;
            if (kills > 0)
            {
                break;
            }
        }

        return _kills;
    }

    /// <summary>Sends a request and waits for its reply opcode (error packets count as a reply).</summary>
    private async Task<FrameMessage?> RequestAsync(Opcode request, byte[] body, Opcode reply, CancellationToken ct)
    {
        await SendAsync(request, body, ct);
        return await WaitForAsync(reply, ct, TimeSpan.FromSeconds(5));
    }

    // ---------------------------------------------------------------- partner

    /// <summary>Answers party and trade invitations so the runner's scenario can finish.</summary>
    private async Task RunPartnerAsync(DateTimeOffset deadline, CancellationToken ct)
    {
        while (DateTimeOffset.UtcNow < deadline && !ct.IsCancellationRequested)
        {
            while (_inbox.Reader.TryRead(out var frame))
            {
                _received++;
                switch (frame.Opcode)
                {
                    case Opcode.PartyInviteNotice:
                    {
                        var notice = PartyInviteNotice.Parse(frame.Body);
                        Log($"PARTNER party invite from {notice.FromName} -> accept");
                        await SendAsync(Opcode.PartyRespond, new PartyRespondRequest(true).Encode(), ct);
                        _partnerAcceptedParty = true;
                        break;
                    }

                    case Opcode.TradeInviteNotice:
                    {
                        var notice = TradeInviteNotice.Parse(frame.Body);
                        Log($"PARTNER trade request from {notice.FromName} -> accept");
                        await SendAsync(Opcode.TradeRespond, new TradeRespondRequest(true).Encode(), ct);
                        break;
                    }

                    case Opcode.TradeState:
                    {
                        var state = TradeStateResponse.Parse(frame.Body);
                        if (!state.Active)
                        {
                            break;
                        }

                        if (!_partnerOffered)
                        {
                            _partnerOffered = true;
                            Log($"PARTNER trade open with {state.PartnerName} -> offer 10 gold");
                            await SendAsync(Opcode.TradeOfferRequest,
                                new TradeOfferRequest(10, Array.Empty<TradeItem>()).Encode(), ct);
                        }
                        else if (!state.MyConfirmed && state.PartnerConfirmed && !_partnerConfirmed)
                        {
                            _partnerConfirmed = true;
                            Log("PARTNER partner confirmed -> confirm");
                            await SendAsync(Opcode.TradeConfirm, new TradeConfirmRequest(true).Encode(), ct);
                        }

                        break;
                    }

                    case Opcode.TradeResult:
                    {
                        var result = TradeResult.Parse(frame.Body);
                        Log($"PARTNER trade result ok={result.Success} {result.Message}");
                        break;
                    }

                    case Opcode.ErrorResult:
                    {
                        var error = ErrorResult.Parse(frame.Body);
                        _errors++;
                        Log($"PARTNER ERROR {error.Code} {error.Message}");
                        break;
                    }

                    case Opcode.WorldSnapshot:
                    {
                        _lastSnapshot = WorldSnapshot.Parse(frame.Body);
                        _snapshots++;
                        break;
                    }

                    case Opcode.Pong:
                    case Opcode.PartyInfo:
                    case Opcode.PartyResult:
                    case Opcode.ChatBroadcast:
                    case Opcode.ChatDelivered:
                    case Opcode.EnterWorldResult:
                    case Opcode.CharacterList:
                    case Opcode.LoginResult:
                    case Opcode.EffectsUpdate:
                        break;
                }
            }

            await Task.Delay(50, ct);
        }

        Success = _partnerAcceptedParty || _partnerOffered;
    }
}
