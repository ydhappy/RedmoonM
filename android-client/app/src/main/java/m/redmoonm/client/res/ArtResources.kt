package m.redmoonm.client.res

import android.content.Context
import android.util.Log

/**
 * 앱이 쓰는 아트 자원 한 벌: 카탈로그 + 검증 결과 + 스프라이트 캐시.
 *
 * 무거운 작업(카탈로그 파싱, 파일 해시 82개)은 [load] 를 부른 쪽 스레드에서 일어난다.
 * 앱에서는 백그라운드 스레드에서 부르고 결과만 메인으로 넘긴다. 검증에 실패해도 예외를 던지지 않고
 * [SpriteStore] 가 실루엣으로 대체하므로 화면은 항상 그려진다.
 */
object ArtResources {

    private const val TAG = "ArtResources"

    /** 앱이 기대하는 카탈로그 버전. assets/art/catalog.json 의 version 과 같아야 한다. */
    const val EXPECTED_CATALOG_VERSION = 1

    @Volatile
    var catalog: ArtCatalog? = null
        private set

    @Volatile
    var report: ArtAuditReport? = null
        private set

    @Volatile
    var sprites: SpriteStore? = null
        private set

    @Volatile
    var loaded: Boolean = false
        private set

    /** 진단 화면이 읽는 한 줄 요약. 아직 검증 전이면 그렇게 말한다. */
    fun summary(): String {
        val audit = report ?: return "아트 검증 전"
        return audit.summary()
    }

    /** 스프라이트 수(카탈로그 엔트리 수). */
    fun entryCount(): Int = catalog?.total ?: 0

    /** 한 번만 읽는다. 이미 읽었으면 다시 하지 않는다(해시 82개는 가볍지 않다). */
    fun load(context: Context, force: Boolean = false): ArtAuditReport {
        val previous = report
        if (!force && loaded && previous != null) return previous
        val source = AssetSource.assets(context.applicationContext.assets)
        val loadedCatalog = ArtCatalogLoader.load(source)
        val audit = ArtAudit(source, EXPECTED_CATALOG_VERSION).run(loadedCatalog)
        catalog = loadedCatalog
        report = audit
        sprites = SpriteStore(source, loadedCatalog)
        loaded = true
        // 한 줄 요약 + 문제가 있으면 개별 내역은 debug 로만 남긴다(로그 폭주 금지).
        if (audit.ok) {
            Log.i(TAG, audit.summary())
        } else {
            Log.w(TAG, audit.summary())
            if (audit.missing.isNotEmpty()) Log.w(TAG, "누락: ${audit.missing.take(10)}")
            if (audit.mismatched.isNotEmpty()) Log.w(TAG, "해시 불일치: ${audit.mismatched.take(10)}")
        }
        return audit
    }
}
