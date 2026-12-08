package m.redmoonm.client.res

import android.content.res.AssetManager
import java.io.File

/**
 * 리소스 파일을 읽는 통로. 앱에서는 assets, 시험에서는 임시 디렉터리를 쓴다.
 * 이렇게 분리해 두면 파일 존재·해시 검증을 기기 없이 JVM 에서 그대로 시험할 수 있다.
 */
interface AssetSource {

    /** 디렉터리 안의 파일 이름 목록(없으면 빈 배열). */
    fun list(directory: String): Array<String>

    /** 파일 전체 바이트. 없으면 null. */
    fun read(path: String): ByteArray?

    fun exists(path: String): Boolean = read(path) != null

    companion object {
        /** assets/ 를 읽는 기본 구현. 경로는 assets 기준 상대 경로("art/atlas.json"). */
        fun assets(manager: AssetManager): AssetSource = object : AssetSource {
            override fun list(directory: String): Array<String> = try {
                manager.list(directory) ?: emptyArray()
            } catch (e: Exception) {
                emptyArray()
            }

            override fun read(path: String): ByteArray? = try {
                manager.open(path).use { it.readBytes() }
            } catch (e: Exception) {
                null
            }
        }

        /** 디렉터리를 뿌리로 읽는다(시험·오프라인 검증용). */
        fun directory(root: File): AssetSource = object : AssetSource {
            override fun list(directory: String): Array<String> =
                File(root, directory).list() ?: emptyArray()

            override fun read(path: String): ByteArray? {
                val file = File(root, path)
                return if (file.isFile) file.readBytes() else null
            }
        }
    }
}
