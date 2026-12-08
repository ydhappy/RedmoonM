package m.redmoonm.client.lifecycle

/**
 * 앱이 백그라운드에 있던 시간만 보고 "복귀할 때 무엇을 해야 하는지" 정하는 순수 Kotlin 정책.
 *
 * 안드로이드는 앱을 백그라운드로 보낼 때 소켓을 끊어 주지 않는다. 화면이 꺼지거나 홈으로 나가도
 * TCP 는 살아 있는 것처럼 보이다가, 통신사 NAT 가 매핑을 지우면 응답 없이 죽어 있는(half-open)
 * 소켓이 남는다. 그래서 복귀 시에는 무조건 "지금 이 소켓이 진짜 살아 있는지"를 확인해야 한다.
 *
 * 판단 기준
 *  - 서버는 소켓이 끊긴 뒤 [networkGraceMs](기본 30초, `Game:ReconnectGraceSeconds`) 동안만
 *    재개 토큰을 받아 준다. 그보다 오래 백그라운드였다면 재개는 의미가 없다.
 *  - 재개 토큰을 파일에 저장해 두는 경우에도 20초까지만 믿는다([resumeSafeMs]).
 *  - 월드에 들어가지 않은 상태(로그인·캐릭터 화면)에서는 아무것도 하지 않는다.
 *
 * 이 클래스는 Android·네트워크에 의존하지 않는다. GameClient 가 결과([Decision])를 실제 동작으로 옮긴다.
 */
class AppLifecyclePolicy(
    private val networkGraceMs: Long = 30_000L,
    private val verifyAfterMs: Long = 5_000L,
    private val resumeSafeMs: Long = 20_000L,
) {

    enum class Decision {
        /** 할 일 없음(월드 밖이거나 아주 짧은 백그라운드). */
        NONE,

        /** 소켓은 살아 있을 수 있다. ping + 첫 스냅샷으로 생존을 확인하고, 없으면 재접속한다. */
        VERIFY,

        /** 세션 재개(resumeToken)로 이어 붙인다. */
        RESUME,

        /** 재개는 만료됐다. 저장한 자격증명(메모리)으로 전체 로그인한다. */
        FULL_LOGIN,

        /** 재로그인이 필요하다(자격증명 없음). 화면에 그대로 알린다. */
        REQUIRE_LOGIN,
    }

    data class Resume(
        val decision: Decision,
        val backgroundMs: Long,
        val reason: String,
    )

    private var pausedAtMs: Long? = null

    /** 마지막으로 백그라운드에 들어간 시각. 한 번도 안 들어갔으면 null. */
    val pausedAt: Long? get() = pausedAtMs

    fun onPaused(nowMs: Long) {
        if (pausedAtMs == null) pausedAtMs = nowMs
    }

    fun backgroundMs(nowMs: Long): Long =
        pausedAtMs?.let { (nowMs - it).coerceAtLeast(0L) } ?: 0L

    /**
     * 복귀 시점의 결정. [pausedAtMs] 를 0으로 되돌리므로 두 번 호출해도 두 번째는 NONE 이다.
     */
    fun onResumed(
        nowMs: Long,
        inWorld: Boolean,
        socketAlive: Boolean,
        hasCredentials: Boolean,
        resumeTokenFresh: Boolean,
    ): Resume {
        val background = backgroundMs(nowMs)
        pausedAtMs = null

        if (!inWorld) {
            return Resume(Decision.NONE, background, "월드 밖 · 연결 상태 그대로 둡니다")
        }
        if (background < 1_000L) {
            return Resume(Decision.NONE, background, "짧은 전환(${background}ms) · 연결 유지")
        }
        if (socketAlive && background < verifyAfterMs) {
            return Resume(Decision.NONE, background, "백그라운드 ${seconds(background)} · 연결 유지")
        }
        if (socketAlive && background < networkGraceMs) {
            return Resume(
                Decision.VERIFY, background,
                "백그라운드 ${seconds(background)} · 소켓 생존 확인 후 필요하면 재접속",
            )
        }
        if (socketAlive) {
            // 오래 있었으면 half-open 소켓일 수 있다. 서버도 유예가 지나 세션을 정리했다.
            return if (hasCredentials) {
                Resume(Decision.FULL_LOGIN, background, "백그라운드 ${seconds(background)} · 유예 초과로 다시 로그인")
            } else {
                Resume(Decision.REQUIRE_LOGIN, background, "백그라운드 ${seconds(background)} · 유예 초과 · 다시 로그인 필요")
            }
        }
        if (resumeTokenFresh && background < resumeSafeMs) {
            return Resume(Decision.RESUME, background, "백그라운드 ${seconds(background)} · 세션 재개")
        }
        return if (hasCredentials) {
            Resume(Decision.FULL_LOGIN, background, "백그라운드 ${seconds(background)} · 토큰 만료 · 다시 로그인")
        } else {
            Resume(Decision.REQUIRE_LOGIN, background, "백그라운드 ${seconds(background)} · 토큰 만료 · 다시 로그인 필요")
        }
    }

    private fun seconds(ms: Long): String = if (ms < 1_000) "${ms}ms" else "${ms / 1_000}초"
}
