package m.redmoonm.client.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Wi-Fi ↔ 모바일 데이터 전환 감시(표준 CL-08).
 *
 * 안드로이드는 네트워크가 바뀌어도 기존 TCP 소켓을 조용히 버리거나 half-open 으로 남긴다.
 * 여기서는 **전환 사실을 알아내는 것만** 하고, 실제 재접속·백오프는 GameClient 가 한다.
 * 같은 종류의 콜백이 연달아 오는 경우(주소만 바뀐 경우 등)는 한 번만 알린다.
 */
class NetworkMonitor(
    context: Context,
    private val listener: Listener,
) {

    /** 네트워크 종류. 서버에 알려 줄 필요는 없고 화면·로그 문구에만 쓴다. */
    enum class LinkKind(val label: String) {
        WIFI("Wi-Fi"),
        CELLULAR("모바일 데이터"),
        ETHERNET("이더넷"),
        VPN("VPN"),
        OTHER("기타 연결"),
        NONE("연결 없음"),
    }

    interface Listener {
        /** [from] 이 NONE 이면 새로 연결된 것, [to] 가 NONE 이면 끊긴 것이다. */
        fun onLinkChanged(from: LinkKind, to: LinkKind)
    }

    private val main = Handler(Looper.getMainLooper())
    private val connectivity = context.applicationContext
        .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private var lastKind: LinkKind? = null
    private var registered = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            // 실제 종류는 뒤따르는 onCapabilitiesChanged 에서 확정된다.
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val kind = kindOf(caps)
            main.post { observe(kind, "capabilities") }
        }

        override fun onLost(network: Network) {
            main.post { observe(LinkKind.NONE, "lost") }
        }
    }

    /** 감시 시작. 이미 감시 중이면 무시한다(중복 등록 금지). */
    fun start() {
        val cm = connectivity ?: run {
            Log.w(TAG, "ConnectivityManager 없음 · 네트워크 전환 감시 불가")
            return
        }
        if (registered) return
        registered = try {
            cm.registerDefaultNetworkCallback(callback)
            true
        } catch (e: Exception) {
            Log.w(TAG, "네트워크 콜백 등록 실패: ${e.javaClass.simpleName} ${e.message}")
            false
        }
        lastKind = currentKind()
        Log.i(TAG, "네트워크 감시 시작 · 현재 ${lastKind?.label ?: "알 수 없음"}")
    }

    fun stop() {
        val cm = connectivity ?: return
        if (!registered) return
        registered = false
        try {
            cm.unregisterNetworkCallback(callback)
        } catch (e: Exception) {
            Log.w(TAG, "네트워크 콜백 해제 실패: ${e.javaClass.simpleName} ${e.message}")
        }
    }

    /** 현재 연결 종류(진단·로그용). */
    fun currentKind(): LinkKind {
        val cm = connectivity ?: return LinkKind.NONE
        val caps = try {
            cm.getNetworkCapabilities(cm.activeNetwork)
        } catch (e: Exception) {
            null
        }
        return kindOf(caps)
    }

    /**
     * 전환 판정. 테스트에서 직접 부를 수 있게 열어 둔다.
     * 최초 관측은 "기준선"이므로 알리지 않는다. 같은 종류가 다시 오면 알리지 않는다.
     */
    internal fun observe(kind: LinkKind, source: String) {
        val previous = lastKind
        if (previous == kind) return
        lastKind = kind
        if (previous == null) {
            Log.i(TAG, "네트워크 기준선 ${kind.label} ($source)")
            return
        }
        Log.i(TAG, "네트워크 전환 ${previous.label} → ${kind.label} ($source)")
        listener.onLinkChanged(previous, kind)
    }

    companion object {
        private const val TAG = "NetworkMonitor"

        fun kindOf(caps: NetworkCapabilities?): LinkKind = when {
            caps == null -> LinkKind.NONE
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> LinkKind.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> LinkKind.CELLULAR
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> LinkKind.ETHERNET
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> LinkKind.VPN
            else -> LinkKind.OTHER
        }
    }
}
