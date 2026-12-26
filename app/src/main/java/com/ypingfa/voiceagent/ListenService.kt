package com.ypingfa.voiceagent

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.sqrt

/**
 * 前台服务：常驻通知 + 本地离线语音识别（sherpa-onnx + SenseVoice-small 228MB）。
 * 用能量 VAD 切句：检测到说话 → 积累音频 → 静音 ~0.5s → SenseVoice 识别 → 执行。
 */
class ListenService : Service() {

    companion object {
        const val ACTION_STOP = "com.ypingfa.voiceagent.STOP"
        private const val BASE = "https://hf-mirror.com/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main"
        private const val MODEL_URL = "$BASE/model.int8.onnx"
        private const val TOKENS_URL = "$BASE/tokens.txt"
        private const val MODEL_DIR = "sensevoice"
        private const val SAMPLE_RATE = 16000
        private const val MAX_SAMPLES = SAMPLE_RATE * 8

        @Volatile
        var running = false
    }

    private var thread: Thread? = null
    @Volatile
    private var stop = false
    private var recognizer: OfflineRecognizer? = null
    private var audioRecord: AudioRecord? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        stop = false
        createChannel()
        val type = if (Build.VERSION.SDK_INT >= 29) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else 0
        startForeground(1001, buildNotification(), type)
        VoiceLog.add("监听已开启（SenseVoice 本地识别）：直接说指令即可")
        thread = Thread { loop() }.also { it.start() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) stopSelf()
        return START_STICKY
    }

    private fun loop() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            VoiceLog.add("没有麦克风权限，请在 App 里点 2")
            return
        }
        try {
            val dir = File(filesDir, MODEL_DIR).also { it.mkdirs() }
            val model = File(dir, "model.int8.onnx")
            val tokens = File(dir, "tokens.txt")
            if (!model.exists() || model.length() < 100_000_000L) {
                val inAsset = try {
                    val l = assets.list(MODEL_DIR)
                    l != null && l.isNotEmpty()
                } catch (e: Exception) {
                    false
                }
                if (inAsset) {
                    VoiceLog.add("首次启动：释放内置 SenseVoice 模型（约 228MB），请稍等…")
                    if (!copyAssets(MODEL_DIR, dir)) {
                        VoiceLog.add("模型释放失败")
                        return
                    }
                    VoiceLog.add("内置模型已释放")
                } else {
                    VoiceLog.add("首次启动：下载 SenseVoice 模型（约 228MB，国内镜像），请稍等…")
                    if (!download(model, MODEL_URL)) {
                        VoiceLog.add("模型下载失败：检查网络后重试")
                        return
                    }
                }
            }
            if (!tokens.exists()) {
                if (!download(tokens, TOKENS_URL)) {
                    VoiceLog.add("tokens 下载失败")
                    return
                }
            }
            VoiceLog.add("加载 SenseVoice 模型…")
            val config = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OfflineModelConfig(
                    senseVoice = OfflineSenseVoiceModelConfig(
                        model = model.absolutePath,
                        language = "zh",
                        useInverseTextNormalization = true
                    ),
                    tokens = tokens.absolutePath,
                    numThreads = 2,
                    provider = "cpu",
                    debug = false
                ),
                decodingMethod = "greedy_search"
            )
            // 模型已释放到 filesDir，用文件系统路径加载；传 null 才会走 newFromFile（传 assets 会当成 APK 内路径而崩）
            val rec = OfflineRecognizer(null, config)
            recognizer = rec
            cleanupOldModels()
            VoiceLog.add("SenseVoice 已就绪，直接说指令")

            val frame = ShortArray(1600) // 100ms，读一次顶三次，省唤醒
            val seg = ShortArray(MAX_SAMPLES)
            var segLen = 0
            var inSpeech = false
            var silenceFrames = 0
            var speechFrames = 0
            var noise = 300.0
            var ar: AudioRecord? = null

            while (!stop && running) {
                // 省电模式：熄屏且没充电时，把麦克风完全关掉，服务进入空转等待
                if (powerSaveOn() && !isInteractiveOrCharging()) {
                    if (ar != null) {
                        try {
                            ar.stop()
                        } catch (_: Exception) {
                        }
                        try {
                            ar.release()
                        } catch (_: Exception) {
                        }
                        ar = null
                        audioRecord = null
                        inSpeech = false
                        segLen = 0
                        silenceFrames = 0
                        speechFrames = 0
                        VoiceLog.add("省电：熄屏暂停监听（亮屏/充电自动恢复）")
                    }
                    Thread.sleep(500)
                    continue
                }
                if (ar == null) {
                    val bufSize = AudioRecord.getMinBufferSize(
                        SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                    ).coerceAtLeast(8192)
                    val a = AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize
                    )
                    audioRecord = a
                    a.startRecording()
                    ar = a
                    inSpeech = false
                    segLen = 0
                    silenceFrames = 0
                    speechFrames = 0
                    VoiceLog.add("麦克风已开启，正在听")
                }
                if (ar.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    try {
                        ar.release()
                    } catch (_: Exception) {
                    }
                    ar = null
                    audioRecord = null
                    continue
                }
                val n = ar.read(frame, 0, frame.size)
                if (n <= 0) continue
                var sum = 0.0
                for (i in 0 until n) {
                    val v = frame[i].toDouble()
                    sum += v * v
                }
                val rms = sqrt(sum / n)
                if (!inSpeech) noise = noise * 0.97 + rms * 0.03
                val thr = maxOf(noise * 4.0, 600.0)
                if (rms > thr) {
                    inSpeech = true
                    silenceFrames = 0
                    speechFrames++
                } else if (inSpeech) {
                    silenceFrames++
                }
                if (inSpeech) {
                    if (segLen + n <= MAX_SAMPLES) {
                        System.arraycopy(frame, 0, seg, segLen, n)
                        segLen += n
                    }
                    if (silenceFrames > 6 || segLen >= MAX_SAMPLES - 1600) {
                        if (segLen > SAMPLE_RATE / 2 && speechFrames >= 3) decode(seg, segLen)
                        segLen = 0
                        inSpeech = false
                        silenceFrames = 0
                        speechFrames = 0
                    }
                }
            }
            try {
                ar?.stop()
            } catch (_: Exception) {
            }
            try {
                ar?.release()
            } catch (_: Exception) {
            }
            audioRecord = null
        } catch (e: Exception) {
            VoiceLog.add("识别异常：${e.javaClass.simpleName} ${e.message?.take(60) ?: ""}")
        }
    }

    /** 省电模式：默认开启，熄屏且未充电时暂停麦克风 */
    private fun powerSaveOn(): Boolean =
        getSharedPreferences("settings", MODE_PRIVATE).getBoolean("power_save", true)

    private fun isInteractiveOrCharging(): Boolean {
        val pm = getSystemService(PowerManager::class.java)
        if (pm?.isInteractive == true) return true
        val bm = getSystemService(BatteryManager::class.java)
        return bm?.isCharging == true
    }

    private fun decode(seg: ShortArray, len: Int) {
        val r = recognizer ?: return
        try {
            val samples = FloatArray(len) { seg[it] / 32768f }
            val stream = r.createStream()
            stream.acceptWaveform(samples, SAMPLE_RATE)
            r.decode(stream)
            val text = cleanText(r.getResult(stream).text)
            stream.release()
            // 只有标点/空白的识别结果（环境噪声）直接丢弃，不刷日志
            if (text.replace(Regex("[\\s，。,.!?！？、]"), "").isNotEmpty()) {
                CommandExecutor.execute(text)
            }
        } catch (e: Exception) {
            VoiceLog.add("识别异常：${e.javaClass.simpleName}")
        }
    }

    private fun cleanText(t: String): String =
        t.replace(Regex("<\\|[^|]*\\|>"), "")
            .replace(Regex("[\\s，。,.!?！？、]"), "")

    private fun download(file: File, url: String): Boolean {
        try {
            val existing = if (file.exists()) file.length() else 0L
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 20000
            conn.readTimeout = 60000
            conn.instanceFollowRedirects = true
            if (existing > 0) conn.setRequestProperty("Range", "bytes=$existing-")
            conn.connect()
            val code = conn.responseCode
            if (code != 200 && code != 206) {
                VoiceLog.add("下载失败 HTTP $code")
                return false
            }
            val append = code == 206
            if (existing > 0) VoiceLog.add(if (append) "续传：已有 ${existing / 1048576} MB" else "从头下载")
            conn.inputStream.use { input ->
                FileOutputStream(file, append).use { out ->
                    val buffer = ByteArray(256 * 1024)
                    var total = if (append) existing else 0L
                    var lastLog = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n <= 0) break
                        out.write(buffer, 0, n)
                        total += n
                        val now = System.currentTimeMillis()
                        if (now - lastLog > 5000) {
                            lastLog = now
                            VoiceLog.add("下载中… ${total / 1048576} MB")
                        }
                    }
                }
            }
            VoiceLog.add("下载完成")
            return true
        } catch (e: Exception) {
            VoiceLog.add("下载失败：${e.message?.take(60) ?: ""}")
            return false
        }
    }

    private fun cleanupOldModels() {
        for (name in listOf("model-big", "model-cn")) {
            val d = File(filesDir, name)
            if (d.exists()) {
                d.deleteRecursively()
                VoiceLog.add("已清理旧模型 $name，释放空间")
            }
        }
    }

    private fun copyAssets(assetPath: String, dest: File): Boolean {
        val list = try {
            assets.list(assetPath)
        } catch (e: Exception) {
            null
        } ?: return false
        if (list.isEmpty()) {
            return try {
                dest.parentFile?.mkdirs()
                assets.open(assetPath).use { input ->
                    FileOutputStream(dest).use { out -> input.copyTo(out) }
                }
                true
            } catch (e: Exception) {
                false
            }
        }
        dest.mkdirs()
        for (name in list) {
            if (!copyAssets("$assetPath/$name", File(dest, name))) return false
        }
        return true
    }

    private fun createChannel() {
        val cm = getSystemService(NotificationManager::class.java)
        if (cm.getNotificationChannel("voice") == null) {
            cm.createNotificationChannel(
                NotificationChannel("voice", "随声", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(): Notification {
        val stopPi = PendingIntent.getService(
            this, 2,
            Intent(this, ListenService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val icon = android.graphics.drawable.Icon.createWithResource(
            this, android.R.drawable.ic_btn_speak_now
        )
        return Notification.Builder(this, "voice")
            .setContentTitle("随声 · 正在听")
            .setContentText("直接说指令即可（返回/下一页/搜索…）")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(icon, "停止监听", stopPi).build())
            .build()
    }

    override fun onDestroy() {
        running = false
        stop = true
        try {
            audioRecord?.stop()
        } catch (_: Exception) {
        }
        try {
            thread?.join(1500)
        } catch (_: Exception) {
        }
        try {
            audioRecord?.release()
        } catch (_: Exception) {
        }
        try {
            recognizer?.release()
        } catch (_: Exception) {
        }
        audioRecord = null
        recognizer = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
