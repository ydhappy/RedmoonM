package m.eldarn.client.audio

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.SoundPool
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File

/**
 * 실제 재생을 맡는 계층(설계서 20 §2·§3).
 *
 * - SFX: [SoundPool] 최대 16 스트림. 같은 id 를 50ms 안에 다시 부르면 무시한다(중복 이벤트 제거).
 * - BGM: [MediaPlayer] 두 대를 번갈아 쓰며 1.5·2.0초 크로스페이드를 만든다. 루프는 `isLooping`.
 * - 파일이 없으면([AudioEntry.missing]) 아무 것도 하지 않고 [lastSkipReason] 에만 남긴다. 소리 때문에
 *   앱이 죽는 일은 없어야 한다.
 */
class SoundManager(
    private val context: Context,
    private val catalog: AudioCatalog,
    private val volumes: VolumeStore,
) {

    private val main = Handler(Looper.getMainLooper())
    private var soundPool: SoundPool? = null
    // 렌더 스레드(발소리·타격음)와 메인 스레드(UI 탭)가 동시에 부를 수 있다 — 동시성 안전한 맵을 쓴다.
    private val loadedSfx = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val lastPlayAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val lastVariant = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** 로드가 끝나기 전에 요청된 재생(첫 소리 누락 방지). */
    private val pendingGain = java.util.concurrent.ConcurrentHashMap<Int, Float>()
    private val random = java.util.Random()
    @Volatile
    private var preloadStarted = false

    private val players = arrayOfNulls<MediaPlayer>(2)
    private var activePlayer = 0
    private var bgmId: String? = null
    private var bgmScale = 1f
    private var duckScale = 1f
    private var pausedForBackground = false

    /** 마지막으로 재생을 건너뛴 이유(진단 화면용). */
    @Volatile
    var lastSkipReason: String? = null
        private set

    val currentBgm: String? get() = bgmId

    // ------------------------------------------------------------ SFX

    fun playSfx(id: String, gainScale: Float = 1f, pitch: Float = 1f) {
        val entry = catalog.playable(id) ?: run {
            lastSkipReason = "missing:$id"
            return
        }
        val gain = volumes.sfxGain() * gainScale
        if (gain <= 0f) return
        val now = System.currentTimeMillis()
        val previous = lastPlayAt[id] ?: 0L
        if (now - previous < DEDUP_MS) return
        val pool = ensurePool() ?: return
        val path = pickVariant(entry)
        val soundId = loadedSfx[path] ?: loadSfx(entry, path) ?: return
        lastPlayAt[id] = now
        val stream = pool.play(soundId, gain, gain, 1, 0, pitch.coerceIn(0.5f, 2f))
        if (stream == 0) {
            // 아직 로드 중이면 완료 리스너가 이어서 재생한다.
            pendingGain[soundId] = gain
            lastSkipReason = "loading:$id"
        } else {
            lastSkipReason = null
        }
    }

    /** 같은 소리의 변형을 무작위로 고르되 직전 변형은 피한다(팩 engine 규칙). */
    private fun pickVariant(entry: AudioEntry): String {
        val files = entry.playableFiles()
        if (files.size <= 1) return files.firstOrNull() ?: entry.file
        val last = lastVariant[entry.id]
        var pick = files[random.nextInt(files.size)]
        var guard = 0
        while (pick == last && guard++ < 4) pick = files[random.nextInt(files.size)]
        lastVariant[entry.id] = pick
        return pick
    }

    /** 모든 SFX 변형을 백그라운드에서 미리 올린다(전투 첫 타격 끊김 방지). */
    fun preloadSfx() {
        if (preloadStarted) return
        preloadStarted = true
        val pool = ensurePool() ?: return
        val entries = catalog.sfx
        Thread({
            var ok = 0
            for (entry in entries) {
                for (path in entry.playableFiles()) {
                    if (loadedSfx.containsKey(path)) continue
                    val id = loadInto(pool, path)
                    if (id != null) {
                        loadedSfx[path] = id
                        ok++
                    }
                }
            }
            Log.i(TAG, "SFX 프리로드 $ok/${entries.sumOf { it.playableFiles().size }}")
        }, "sfx-preload").start()
    }

    private fun ensurePool(): SoundPool? {
        soundPool?.let { return it }
        return try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val pool = SoundPool.Builder().setMaxStreams(MAX_STREAMS).setAudioAttributes(attrs).build()
            pool.setOnLoadCompleteListener { p, sampleId, status ->
                if (status != 0) {
                    Log.w(TAG, "SFX 로드 실패 status=$status")
                    return@setOnLoadCompleteListener
                }
                val g = pendingGain.remove(sampleId) ?: return@setOnLoadCompleteListener
                p.play(sampleId, g, g, 1, 0, 1f)
            }
            soundPool = pool
            pool
        } catch (e: Exception) {
            Log.w(TAG, "SoundPool 생성 실패: ${e.javaClass.simpleName} ${e.message}")
            null
        }
    }

    private fun loadSfx(entry: AudioEntry, path: String): Int? {
        val pool = soundPool ?: return null
        return try {
            val soundId = loadInto(pool, path) ?: return null
            loadedSfx[path] = soundId
            soundId
        } catch (e: Exception) {
            Log.w(TAG, "SFX 준비 실패 ${entry.id}: ${e.javaClass.simpleName} ${e.message}")
            lastSkipReason = "loadFailed:${entry.id}"
            null
        }
    }

    private fun loadInto(pool: SoundPool, path: String): Int? = try {
        val id = openDescriptor(path)?.use { fd -> pool.load(fd, 1) }
            ?: pool.load(stagedFile(path)?.absolutePath ?: return null, 1)
        if (id <= 0) null else id
    } catch (e: Exception) {
        Log.w(TAG, "SFX 파일 열기 실패 $path: ${e.javaClass.simpleName} ${e.message}")
        null
    }

    // ------------------------------------------------------------ BGM

    /** [fadeMs] 0 이면 즉시 교체. 재생을 시작했으면 true. */
    fun playBgm(id: String, fadeMs: Int = 0): Boolean {
        if (bgmId == id && players[activePlayer]?.isPlaying == true) return true
        val entry = catalog.playable(id) ?: run {
            lastSkipReason = "missing:$id"
            return false
        }
        val next = try {
            createPlayer(entry)
        } catch (e: Exception) {
            Log.w(TAG, "BGM 준비 실패 ${entry.id}: ${e.javaClass.simpleName} ${e.message}")
            lastSkipReason = "loadFailed:${entry.id}"
            return false
        } ?: return false

        val previousIndex = activePlayer
        val previous = players[previousIndex]
        activePlayer = (activePlayer + 1) % players.size
        players[activePlayer] = next
        bgmId = id
        bgmScale = 0f
        pausedForBackground = false

        try {
            next.setVolume(0f, 0f)
            next.start()
        } catch (e: Exception) {
            Log.w(TAG, "BGM 시작 실패: ${e.message}")
            releasePlayer(activePlayer)
            return false
        }
        if (fadeMs <= 0) {
            bgmScale = 1f
            applyBgmVolume()
            stopPlayer(previous, 0)
        } else {
            fadeIn(fadeMs, previous)
        }
        return true
    }

    fun stopBgm(fadeMs: Int = 0) {
        val current = players[activePlayer]
        bgmId = null
        if (fadeMs <= 0) {
            stopPlayer(current, 0)
            releasePlayer(activePlayer)
            bgmScale = 1f
            return
        }
        val from = bgmScale
        val steps = (fadeMs / FADE_STEP_MS).coerceAtLeast(1)
        main.post(object : Runnable {
            var step = 0
            override fun run() {
                step++
                bgmScale = (from * (1f - step.toFloat() / steps)).coerceIn(0f, 1f)
                applyBgmVolume()
                if (step < steps) {
                    main.postDelayed(this, FADE_STEP_MS)
                } else {
                    stopPlayer(players[activePlayer], 0)
                    releasePlayer(activePlayer)
                    bgmScale = 1f
                }
            }
        })
    }

    /** 오디오 포커스 상실 시 BGM 만 0.3 으로 낮춘다. */
    fun duck(factor: Float = DUCK_FACTOR) {
        duckScale = factor.coerceIn(0f, 1f)
        applyBgmVolume()
    }

    fun unduck() {
        duckScale = 1f
        applyBgmVolume()
    }

    fun pauseForBackground() {
        val player = players[activePlayer] ?: return
        if (player.isPlaying) {
            try {
                player.pause()
                pausedForBackground = true
                Log.i(TAG, "BGM pause · 위치 ${player.currentPosition}ms 기억")
            } catch (e: Exception) {
                Log.w(TAG, "BGM pause 실패: ${e.message}")
            }
        }
    }

    fun resumeFromBackground() {
        val player = players[activePlayer] ?: return
        if (!pausedForBackground) return
        try {
            player.start()
            pausedForBackground = false
            Log.i(TAG, "BGM resume · 위치 ${player.currentPosition}ms")
        } catch (e: Exception) {
            Log.w(TAG, "BGM resume 실패: ${e.message}")
        }
    }

    fun refreshVolumes() {
        applyBgmVolume()
    }

    private fun fadeIn(durationMs: Int, previous: MediaPlayer?) {
        val steps = (durationMs / FADE_STEP_MS).coerceAtLeast(1)
        val fromPrevious = 1f
        main.post(object : Runnable {
            var step = 0
            override fun run() {
                step++
                val t = step.toFloat() / steps
                bgmScale = t.coerceIn(0f, 1f)
                applyBgmVolume()
                previous?.let {
                    try {
                        if (it.isPlaying) it.setVolume(fromPrevious * (1f - t), fromPrevious * (1f - t))
                    } catch (_: Exception) {
                    }
                }
                if (step < steps) {
                    main.postDelayed(this, FADE_STEP_MS)
                } else {
                    val index = players.indexOfFirst { it === previous }
                    if (previous != null && index >= 0) {
                        stopPlayer(previous, 0)
                        releasePlayer(index)
                    }
                }
            }
        })
    }

    private fun applyBgmVolume() {
        val gain = volumes.bgmGain() * bgmScale * duckScale
        try {
            players[activePlayer]?.setVolume(gain, gain)
        } catch (e: Exception) {
            Log.w(TAG, "BGM 음량 적용 실패: ${e.message}")
        }
    }

    private fun createPlayer(entry: AudioEntry): MediaPlayer? {
        val player = MediaPlayer()
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build(),
        )
        val fd = openDescriptor(entry.file)
        if (fd != null) {
            fd.use { player.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
        } else {
            val staged = stagedFile(entry.file) ?: run {
                player.release()
                return null
            }
            player.setDataSource(staged.absolutePath)
        }
        player.isLooping = entry.loop
        player.setOnErrorListener { _, what, extra ->
            Log.w(TAG, "BGM 오류 what=$what extra=$extra")
            true
        }
        player.prepare()
        return player
    }

    private fun stopPlayer(player: MediaPlayer?, fadeMs: Int) {
        if (player == null) return
        try {
            if (fadeMs <= 0) player.stop()
        } catch (e: Exception) {
            Log.w(TAG, "BGM stop 실패: ${e.message}")
        }
    }

    private fun releasePlayer(index: Int) {
        val player = players.getOrNull(index) ?: return
        players[index] = null
        try {
            player.reset()
        } catch (_: Exception) {
        }
        try {
            player.release()
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------ 파일 열기

    /**
     * assets 안의 파일을 AssetFileDescriptor 로 연다. ogg 가 압축 저장돼 있으면 실패하므로
     * 그때는 캐시 디렉터리에 한 번 풀어서 쓴다.
     */
    private fun openDescriptor(path: String): AssetFileDescriptor? = try {
        context.assets.openFd(path)
    } catch (e: Exception) {
        null
    }

    private fun stagedFile(path: String): File? = try {
        val target = File(context.cacheDir, "audio-" + path.replace('/', '_'))
        if (!target.isFile || target.length() == 0L) {
            context.assets.open(path).use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
        }
        target
    } catch (e: Exception) {
        Log.w(TAG, "오디오 파일 준비 실패 $path: ${e.javaClass.simpleName} ${e.message}")
        null
    }

    fun release() {
        main.removeCallbacksAndMessages(null)
        for (i in players.indices) releasePlayer(i)
        loadedSfx.clear()
        pendingGain.clear()
        try {
            soundPool?.release()
        } catch (_: Exception) {
        }
        soundPool = null
        bgmId = null
    }

    companion object {
        private const val TAG = "SoundManager"
        private const val MAX_STREAMS = 16
        private const val DEDUP_MS = 50L
        private const val FADE_STEP_MS = 50L
        const val DUCK_FACTOR = 0.3f
    }
}
