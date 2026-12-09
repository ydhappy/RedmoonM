using Eldarn.Protocol;
using Eldarn.Protocol.Messages;
using Eldarn.Server;

namespace Eldarn.Host;

/// <summary>
/// Transport-independent message pump: turns frames into game core calls and replies.
/// Both the TCP listener and the WebSocket endpoint use this same pipeline.
/// </summary>
public sealed class ClientLink
{
    private readonly GameCore _core;
    private readonly ISessionTransport _transport;
    private readonly ILogger _logger;
    private readonly FrameDecoder _decoder = new();

    public ClientLink(GameCore core, ISessionTransport transport, ILogger logger)
    {
        _core = core;
        _transport = transport;
        _logger = logger;
    }

    public GameSession? Session { get; private set; }

    /// <summary>Identifies this connection so a resume can retire exactly one previous link.</summary>
    public Guid Id { get; } = Guid.NewGuid();

    /// <summary>False once the session moved to a newer connection; frames from this link are ignored.</summary>
    public bool IsActive { get; private set; } = true;

    public async Task OnDataAsync(ReadOnlyMemory<byte> data, CancellationToken cancellationToken)
    {
        if (!IsActive)
        {
            return;
        }

        _core.Metrics.FrameReceived();
        _decoder.Feed(data.Span);

        while (_decoder.TryRead(out var frame))
        {
            try
            {
                await HandleAsync(frame, cancellationToken);
            }
            catch (ProtocolException ex)
            {
                _core.Metrics.Error();
                _core.Metrics.PacketError();
                _logger.LogWarning("malformed {Opcode} frame from {Remote}: {Message}", frame.Opcode, _transport.RemoteEndPoint, ex.Message);
                await ReplyAsync(Opcode.ErrorResult,
                    new ErrorResult(ErrorCode.BadRequest, "잘못된 패킷 형식입니다", frame.Opcode).Encode(), cancellationToken);
            }
            catch (Exception ex)
            {
                _core.Metrics.Error();
                _logger.LogError(ex, "handler failed for {Opcode} from {Remote}", frame.Opcode, _transport.RemoteEndPoint);
                await ReplyAsync(Opcode.ErrorResult,
                    new ErrorResult(ErrorCode.InternalError, "서버 내부 오류입니다", frame.Opcode).Encode(), cancellationToken);
            }
        }

        if (_decoder.IsFaulted)
        {
            _core.Metrics.Error();
            _logger.LogWarning("dropping {Remote}: {Error}", _transport.RemoteEndPoint, _decoder.LastError);
            _transport.Close($"프로토콜 오류: {_decoder.LastError}");
        }
    }

    private async Task HandleAsync(FrameMessage frame, CancellationToken cancellationToken)
    {
        switch (frame.Opcode)
        {
            // ------------------------------------------------------------ login / characters
            case Opcode.Login:
            {
                var request = LoginRequest.Parse(frame.Body);
                var result = await _core.LoginAsync(request, _transport, cancellationToken);
                if (result.Success)
                {
                    BindSession(result.SessionToken);
                }

                await ReplyAsync(Opcode.LoginResult, result.Encode(), cancellationToken);
                break;
            }

            case Opcode.TicketLogin:
            {
                var result = await _core.LoginWithTicketAsync(TicketLoginRequest.Parse(frame.Body), _transport, cancellationToken);
                if (result.Success)
                {
                    BindSession(result.SessionToken);
                }

                await ReplyAsync(Opcode.LoginResult, result.Encode(), cancellationToken);
                break;
            }

            case Opcode.CreateCharacter:
            {
                if (!RequireSession(Opcode.CreateCharacter, out var session))
                {
                    return;
                }

                // Empty body = "show me my characters"; a name means "create one".
                var request = frame.Body.Length == 0
                    ? new CreateCharacterRequest(string.Empty, 0)
                    : CreateCharacterRequest.Parse(frame.Body);
                var result = await _core.CreateCharacterAsync(session!, request, cancellationToken);
                await ReplyAsync(Opcode.CharacterList, result.Encode(), cancellationToken);
                break;
            }

            case Opcode.DeleteCharacter:
            {
                if (!RequireSession(Opcode.DeleteCharacter, out var session))
                {
                    return;
                }

                var result = await _core.DeleteCharacterAsync(session!, DeleteCharacterRequest.Parse(frame.Body), cancellationToken);
                await ReplyAsync(Opcode.CharacterOpResult, result.Encode(), cancellationToken);
                var list = await _core.ListCharactersAsync(session!, cancellationToken);
                await ReplyAsync(Opcode.CharacterList, list.Encode(), cancellationToken);
                break;
            }

            case Opcode.RestoreCharacter:
            {
                if (!RequireSession(Opcode.RestoreCharacter, out var session))
                {
                    return;
                }

                var result = await _core.RestoreCharacterAsync(session!, RestoreCharacterRequest.Parse(frame.Body), cancellationToken);
                await ReplyAsync(Opcode.CharacterOpResult, result.Encode(), cancellationToken);
                var list = await _core.ListCharactersAsync(session!, cancellationToken);
                await ReplyAsync(Opcode.CharacterList, list.Encode(), cancellationToken);
                break;
            }

            case Opcode.EnterWorld:
            {
                if (!RequireSession(Opcode.EnterWorld, out var session))
                {
                    return;
                }

                var result = await _core.EnterWorldAsync(session!, EnterWorldRequest.Parse(frame.Body), cancellationToken);
                await ReplyAsync(Opcode.EnterWorldResult, result.Encode(), cancellationToken);
                if (result.Success)
                {
                    _core.SendBuffList(session!);
                }

                break;
            }

            case Opcode.Move:
            {
                if (!RequireSession(Opcode.Move, out var session))
                {
                    return;
                }

                _core.ValidateMove(session!, MoveRequest.Parse(frame.Body));
                break;
            }

            case Opcode.ChangeMap:
            {
                if (!RequireSession(Opcode.ChangeMap, out var session))
                {
                    return;
                }

                _core.ChangeMap(session!, ChangeMapRequest.Parse(frame.Body));
                break;
            }

            case Opcode.Attack:
            {
                if (!RequireSession(Opcode.Attack, out var session))
                {
                    return;
                }

                await _core.AttackAsync(session!, AttackRequest.Parse(frame.Body), cancellationToken);
                break;
            }

            case Opcode.Chat:
            {
                if (!RequireSession(Opcode.Chat, out var session))
                {
                    return;
                }

                _core.Chat(session!, ChatRequestEx.Parse(frame.Body));
                break;
            }

            case Opcode.Ping:
            {
                if (!RequireSession(Opcode.Ping, out var session))
                {
                    return;
                }

                _core.Ping(session!, PingRequest.Parse(frame.Body));
                break;
            }

            case Opcode.AllocateStat:
            {
                if (!RequireSession(Opcode.AllocateStat, out var session))
                {
                    return;
                }

                await _core.AllocateStatAsync(session!, AllocateStatRequest.Parse(frame.Body), cancellationToken);
                break;
            }

            // ------------------------------------------------------------ inventory / equipment
            case Opcode.InventoryList:
                await WithSession(Opcode.InventoryList, session => _core.InventoryListAsync(session, cancellationToken));
                break;

            case Opcode.EquipItem:
                await WithSession(Opcode.EquipItem, session => _core.EquipAsync(session, EquipRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.UnequipItem:
                await WithSession(Opcode.UnequipItem, session => _core.UnequipAsync(session, UnequipRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.UseItem:
                await WithSession(Opcode.UseItem, session => _core.UseItemAsync(session, UseItemRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.EnhanceItem:
                await WithSession(Opcode.EnhanceItem, session => _core.EnhanceAsync(session, EnhanceRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.RefineItem:
                await WithSession(Opcode.RefineItem, session => _core.RefineAsync(session, RefineRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.WarehouseList:
                await WithSession(Opcode.WarehouseList, session => _core.WarehouseListAsync(session, cancellationToken));
                break;

            case Opcode.WarehouseDeposit:
                await WithSession(Opcode.WarehouseDeposit, session => _core.WarehouseDepositAsync(session, WarehouseMoveRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.WarehouseWithdraw:
                await WithSession(Opcode.WarehouseWithdraw, session => _core.WarehouseWithdrawAsync(session, WarehouseMoveRequest.Parse(frame.Body), cancellationToken));
                break;

            // ------------------------------------------------------------ skills
            case Opcode.SkillList:
                await WithSession(Opcode.SkillList, session => _core.SkillListAsync(session, cancellationToken));
                break;

            case Opcode.SkillLearn:
                await WithSession(Opcode.SkillLearn, session => _core.LearnSkillAsync(session, SkillLearnRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.SkillCast:
                await WithSession(Opcode.SkillCast, session => _core.CastSkillAsync(session, SkillCastRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.BuffList:
                await WithSession(Opcode.BuffList, session =>
                {
                    _core.SendBuffList(session);
                    return Task.FromResult<object?>(null);
                });
                break;

            // ------------------------------------------------------------ party
            case Opcode.PartyCreate:
            {
                if (!RequireSession(Opcode.PartyCreate, out var session))
                {
                    return;
                }

                _core.PartyCreate(session!);
                break;
            }

            case Opcode.PartyInvite:
            {
                if (!RequireSession(Opcode.PartyInvite, out var session))
                {
                    return;
                }

                _core.PartyInvite(session!, PartyInviteRequest.Parse(frame.Body));
                break;
            }

            case Opcode.PartyRespond:
            {
                if (!RequireSession(Opcode.PartyRespond, out var session))
                {
                    return;
                }

                _core.PartyRespond(session!, PartyRespondRequest.Parse(frame.Body));
                break;
            }

            case Opcode.PartyLeave:
            {
                if (!RequireSession(Opcode.PartyLeave, out var session))
                {
                    return;
                }

                _core.PartyLeave(session!);
                break;
            }

            case Opcode.PartyKick:
            {
                if (!RequireSession(Opcode.PartyKick, out var session))
                {
                    return;
                }

                _core.PartyKick(session!, PartyKickRequest.Parse(frame.Body));
                break;
            }

            case Opcode.PartySettings:
            {
                if (!RequireSession(Opcode.PartySettings, out var session))
                {
                    return;
                }

                _core.PartySettings(session!, PartySettingsRequest.Parse(frame.Body));
                break;
            }

            // ------------------------------------------------------------ guild
            case Opcode.GuildCreate:
                await WithSession(Opcode.GuildCreate, session => _core.GuildCreateAsync(session, GuildCreateRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.GuildInvite:
                await WithSession(Opcode.GuildInvite, session => _core.GuildInviteAsync(session, GuildInviteRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.GuildRespond:
                await WithSession(Opcode.GuildRespond, session => _core.GuildRespondAsync(session, GuildRespondRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.GuildLeave:
                await WithSession(Opcode.GuildLeave, session => _core.GuildLeaveAsync(session, cancellationToken));
                break;

            case Opcode.GuildInfoRequest:
                await WithSession(Opcode.GuildInfoRequest, session => _core.GuildInfoAsync(session, cancellationToken));
                break;

            case Opcode.GuildKick:
                await WithSession(Opcode.GuildKick, session => _core.GuildKickAsync(session, GuildKickRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.GuildSetRank:
                await WithSession(Opcode.GuildSetRank, session => _core.GuildSetRankAsync(session, GuildSetRankRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.GuildDeposit:
                await WithSession(Opcode.GuildDeposit, session => _core.GuildDepositAsync(session, GuildVaultRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.GuildWithdraw:
                await WithSession(Opcode.GuildWithdraw, session => _core.GuildWithdrawAsync(session, GuildVaultRequest.Parse(frame.Body), cancellationToken));
                break;

            // ------------------------------------------------------------ mail / trade / shop
            case Opcode.MailList:
                await WithSession(Opcode.MailList, session => _core.MailListAsync(session, cancellationToken));
                break;

            case Opcode.MailRead:
                await WithSession(Opcode.MailRead, session => _core.MailReadAsync(session, MailIdRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.MailClaim:
                await WithSession(Opcode.MailClaim, session => _core.MailClaimAsync(session, MailIdRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.MailSend:
                await WithSession(Opcode.MailSend, session => _core.MailSendAsync(session, MailSendRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.MailDelete:
                await WithSession(Opcode.MailDelete, session => _core.MailDeleteAsync(session, MailIdRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.TradeRequest:
                await WithSession(Opcode.TradeRequest, session => _core.TradeRequestAsync(session, TradeRequestRequest.Parse(frame.Body)));
                break;

            case Opcode.TradeRespond:
                await WithSession(Opcode.TradeRespond, session => _core.TradeRespondAsync(session, TradeRespondRequest.Parse(frame.Body)));
                break;

            case Opcode.TradeOfferRequest:
                await WithSession(Opcode.TradeOfferRequest, session => _core.TradeOfferAsync(session, TradeOfferRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.TradeConfirm:
                await WithSession(Opcode.TradeConfirm, session => _core.TradeConfirmAsync(session, TradeConfirmRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.TradeCancel:
            {
                if (!RequireSession(Opcode.TradeCancel, out var session))
                {
                    return;
                }

                _core.TradeCancel(session!);
                break;
            }

            case Opcode.ShopList:
                await WithSession(Opcode.ShopList,
                    session => _core.ShopListAsync(session, ShopListRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.ShopBuy:
                await WithSession(Opcode.ShopBuy, session => _core.ShopBuyAsync(session, ShopBuyRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.ShopSell:
                await WithSession(Opcode.ShopSell, session => _core.ShopSellAsync(session, ShopSellRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.NpcTalk:
            {
                if (!RequireSession(Opcode.NpcTalk, out var session))
                {
                    return;
                }

                _core.NpcTalk(session!, NpcTalkRequest.Parse(frame.Body));
                break;
            }

            // ------------------------------------------------------------ progress
            case Opcode.QuestList:
                await WithSession(Opcode.QuestList, session => _core.QuestListAsync(session, cancellationToken));
                break;

            case Opcode.QuestAccept:
                await WithSession(Opcode.QuestAccept, session => _core.QuestAcceptAsync(session, QuestIdRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.QuestComplete:
                await WithSession(Opcode.QuestComplete, session => _core.QuestCompleteAsync(session, QuestIdRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.AttendanceClaim:
                await WithSession(Opcode.AttendanceClaim, session => _core.AttendanceClaimAsync(session, cancellationToken));
                break;

            case Opcode.RankingRequest:
                await WithSession(Opcode.RankingRequest, session => _core.RankingAsync(session, RankingRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.BlockList:
                await WithSession(Opcode.BlockList, session => _core.BlockListAsync(session, cancellationToken));
                break;

            case Opcode.BlockAdd:
                await WithSession(Opcode.BlockAdd, session => _core.BlockAddAsync(session, BlockRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.BlockRemove:
                await WithSession(Opcode.BlockRemove, session => _core.BlockRemoveAsync(session, BlockRequest.Parse(frame.Body), cancellationToken));
                break;

            case Opcode.Respawn:
            {
                if (!RequireSession(Opcode.Respawn, out var session))
                {
                    return;
                }

                await _core.RespawnAsync(session!, cancellationToken);
                break;
            }

            case Opcode.GmCommand:
            {
                if (!RequireSession(Opcode.GmCommand, out var session))
                {
                    return;
                }

                await _core.ExecuteGmCommandAsync(session!, GmCommandRequest.Parse(frame.Body), cancellationToken);
                break;
            }

            // ------------------------------------------------------------ MVP 슬라이스 (docs/13 §4)
            case Opcode.MvpInteract:
            {
                if (!RequireSession(Opcode.MvpInteract, out var session))
                {
                    return;
                }

                await _core.MvpInteractAsync(session!, MvpInteractRequest.Parse(frame.Body), cancellationToken);
                break;
            }

            case Opcode.MvpShopBuy:
            {
                if (!RequireSession(Opcode.MvpShopBuy, out var session))
                {
                    return;
                }

                await _core.MvpShopBuyAsync(session!, MvpShopBuyRequest.Parse(frame.Body), cancellationToken);
                break;
            }

            case Opcode.MvpShopSell:
            {
                if (!RequireSession(Opcode.MvpShopSell, out var session))
                {
                    return;
                }

                await _core.MvpShopSellAsync(session!, MvpShopSellRequest.Parse(frame.Body), cancellationToken);
                break;
            }

            case Opcode.MvpInventory:
            {
                if (!RequireSession(Opcode.MvpInventory, out var session))
                {
                    return;
                }

                await _core.MvpInventoryAsync(session!, cancellationToken);
                break;
            }

            case Opcode.MvpUseSkill:
            {
                if (!RequireSession(Opcode.MvpUseSkill, out var session))
                {
                    return;
                }

                await _core.MvpUseSkillAsync(session!, MvpUseSkillRequest.Parse(frame.Body), cancellationToken);
                break;
            }

            case Opcode.MvpQuestAccept:
            {
                if (!RequireSession(Opcode.MvpQuestAccept, out var session))
                {
                    return;
                }

                await _core.MvpQuestAcceptAsync(session!, MvpQuestAcceptRequest.Parse(frame.Body), cancellationToken);
                break;
            }

            default:
                await ReplyAsync(Opcode.ErrorResult,
                    new ErrorResult(ErrorCode.NotImplemented, "지원하지 않는 요청입니다", frame.Opcode).Encode(), cancellationToken);
                break;
        }
    }

    /// <summary>
    /// Attaches this link to the session. The cleanup handed to the session closes this link if a
    /// later resume replaces it, so the session never has two live connections.
    /// </summary>
    private void BindSession(string token)
    {
        var session = _core.FindSessionByToken(token);
        if (session is null)
        {
            return;
        }

        Session = session;
        _core.BindLink(session, Id, _transport, Retire);
    }

    private void Retire()
    {
        if (!IsActive)
        {
            return;
        }

        IsActive = false;
        _transport.Close("세션이 새 연결로 이전되었습니다");
    }

    private bool RequireSession(Opcode opcode, out GameSession? session)
    {
        session = Session;
        if (session is not null && !session.IsClosed)
        {
            return true;
        }

        _ = ReplyAsync(Opcode.ErrorResult, new ErrorResult(ErrorCode.SessionExpired, "먼저 로그인해 주세요", opcode).Encode(), CancellationToken.None);
        return false;
    }

    /// <summary>Runs a core call that answers through the session's transport, skipping it without a session.</summary>
    private async Task WithSession(Opcode opcode, Func<GameSession, Task> action)
    {
        if (!RequireSession(opcode, out var session))
        {
            return;
        }

        await action(session!);
    }

    private async Task ReplyAsync(Opcode opcode, byte[] body, CancellationToken cancellationToken)
    {
        await _transport.SendFrameAsync(FrameCodec.Encode(opcode, body), cancellationToken);
        _core.Metrics.FrameSent();
    }
}
