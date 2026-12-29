package io.emansec.hex.asr

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

data class AsrModelPack(
    val id: String,
    val title: String,
    val languagesLabel: String,
    val defaultCandidates: String,
    val sizeMbLabel: String,
    val bundledInApk: Boolean,
    val remoteGzUrl: String,
    val fleursWerLabel: String
)

sealed interface ModelEngineState {
    data object Idle : ModelEngineState
    data class Preparing(val message: String, val progress: Float? = null) : ModelEngineState
    data class Standby(val pack: AsrModelPack) : ModelEngineState
    data class Ready(
        val pack: AsrModelPack,
        val supportedLanguages: List<String>,
        val hasLid: Boolean,
        val hasParagrapher: Boolean
    ) : ModelEngineState
    data class Error(val reason: String) : ModelEngineState
}

class ModelManager(private val appContext: Context) {

    val catalog: List<AsrModelPack> = listOf(
        AsrModelPack(
            id = "en-es-it-pt",
            title = "TinyASR Romance + English (INT4)",
            languagesLabel = "PT-BR · EN · ES · IT",
            defaultCandidates = "pt,en",
            sizeMbLabel = "32.2 MB",
            bundledInApk = true,
            remoteGzUrl = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/en-es-it-pt.tzf.gz",
            fleursWerLabel = "6.5% WER PT · 7.8% WER EN"
        ),
        AsrModelPack(
            id = "fr-de",
            title = "TinyASR Français + Deutsch (INT4)",
            languagesLabel = "FR · DE",
            defaultCandidates = "fr,de",
            sizeMbLabel = "30.8 MB",
            bundledInApk = false,
            remoteGzUrl = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/fr-de.tzf.gz",
            fleursWerLabel = "8.8% WER FR · 7.7% WER DE"
        ),
        AsrModelPack(
            id = "en-ru-uk",
            title = "TinyASR Slavic + English (INT4)",
            languagesLabel = "EN · RU · UK",
            defaultCandidates = "en,ru,uk",
            sizeMbLabel = "31.9 MB",
            bundledInApk = false,
            remoteGzUrl = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/en-ru-uk.tzf.gz",
            fleursWerLabel = "7.8% WER EN · 5.1% WER RU"
        )
    )

    private val modelsDir = File(appContext.filesDir, "models").apply { mkdirs() }

    private val _installedPacks = MutableStateFlow<Set<String>>(scanInstalledPacks())
    val installedPacks: StateFlow<Set<String>> = _installedPacks.asStateFlow()

    fun findPack(id: String): AsrModelPack =
        catalog.firstOrNull { it.id == id } ?: catalog.first()

    fun isPackExtracted(packId: String): Boolean {
        val f = File(modelsDir, "$packId.tzf")
        return f.exists() && f.length() > 1_000_000L
    }

    fun scanInstalledPacks(): Set<String> {
        val found = mutableSetOf<String>()
        for (pack in catalog) {
            if (pack.bundledInApk || isPackExtracted(pack.id)) {
                found.add(pack.id)
            }
        }
        return found
    }

    data class ResolvedModelFiles(
        val pack: AsrModelPack,
        val asrFile: File,
        val vadFile: File,
        val paraFile: File?,
        val lidFile: File?
    )

    suspend fun ensureCoreAndPackReady(
        packId: String,
        onStatus: (String, Float?) -> Unit
    ): ResolvedModelFiles = withContext(Dispatchers.IO) {
        val pack = findPack(packId)

        val vadFile = File(modelsDir, "silero_vad.onnx")
        if (!vadFile.exists() || vadFile.length() < 100_000L) {
            onStatus("Extraindo Silero VAD...", 0.12f)
            extractBundledAsset("models/silero_vad.onnx", "models/silero_vad.onnx.gz", vadFile)
        }

        val paraFile = File(modelsDir, "tinypar.tpar")
        if (!paraFile.exists() || paraFile.length() < 50_000L) {
            onStatus("Extraindo segmentador de parágrafos...", 0.24f)
            runCatching { extractBundledAsset("models/tinypar.tpar", "models/tinypar.tpar.gz", paraFile) }
        }

        val lidFile = File(modelsDir, "tinylid.bin")
        if (!lidFile.exists() || lidFile.length() < 500_000L) {
            onStatus("Extraindo detector de idioma TinyLID...", 0.38f)
            runCatching { extractBundledAsset("models/tinylid.bin", "models/tinylid.bin.gz", lidFile) }
        }

        val asrFile = File(modelsDir, "${pack.id}.tzf")
        if (!asrFile.exists() || asrFile.length() < 1_000_000L) {
            if (pack.bundledInApk) {
                onStatus("Preparando motor ${pack.languagesLabel}...", 0.65f)
                extractBundledAsset("models/${pack.id}.tzf", "models/${pack.id}.tzf.gz", asrFile)
            } else {
                downloadAndExtractRemotePack(pack, asrFile, onStatus)
            }
        }

        _installedPacks.value = scanInstalledPacks()
        onStatus("Carregando pesos INT4 nos núcleos Prime...", 0.92f)

        ResolvedModelFiles(
            pack = pack,
            asrFile = asrFile,
            vadFile = vadFile,
            paraFile = paraFile.takeIf { it.exists() && it.length() > 0L },
            lidFile = lidFile.takeIf { it.exists() && it.length() > 0L }
        )
    }

    /** Fast non-allocating check that returns already-extracted disk paths, or null if extraction is needed. */
    fun peekReadyDiskFiles(packId: String): ResolvedModelFiles? {
        val pack = findPack(packId)
        val vadFile = File(modelsDir, "silero_vad.onnx")
        val asrFile = File(modelsDir, "${pack.id}.tzf")
        if (!vadFile.exists() || vadFile.length() < 100_000L) return null
        if (!asrFile.exists() || asrFile.length() < 1_000_000L) return null
        val paraFile = File(modelsDir, "tinypar.tpar")
        val lidFile = File(modelsDir, "tinylid.bin")
        return ResolvedModelFiles(
            pack = pack,
            asrFile = asrFile,
            vadFile = vadFile,
            paraFile = paraFile.takeIf { it.exists() && it.length() > 50_000L },
            lidFile = lidFile.takeIf { it.exists() && it.length() > 500_000L }
        )
    }

    suspend fun downloadExtraPack(
        packId: String,
        onProgress: (Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val pack = findPack(packId)
            val target = File(modelsDir, "${pack.id}.tzf")
            downloadAndExtractRemotePack(pack, target) { _, p ->
                if (p != null) onProgress(p)
            }
            _installedPacks.value = scanInstalledPacks()
            target
        }
    }

    private fun extractBundledAsset(
        directAssetPath: String,
        fallbackGzAssetPath: String,
        destination: File
    ) {
        val tmp = File(destination.parentFile, "${destination.name}.tmp")
        if (tmp.exists()) tmp.delete()

        val assetFiles = appContext.assets.list("models")?.toSet().orEmpty()
        val directName = directAssetPath.substringAfter("models/")

        if (directName in assetFiles) {
            // AAPT2 automatically gunzips .gz assets during APK packaging into direct filenames
            appContext.assets.open(directAssetPath).use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                    }
                    out.fd.sync()
                }
            }
        } else {
            appContext.assets.open(fallbackGzAssetPath).use { rawIn ->
                GZIPInputStream(rawIn, 64 * 1024).use { gzIn ->
                    FileOutputStream(tmp).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val read = gzIn.read(buf)
                            if (read <= 0) break
                            out.write(buf, 0, read)
                        }
                        out.fd.sync()
                    }
                }
            }
        }

        if (destination.exists()) destination.delete()
        if (!tmp.renameTo(destination)) {
            tmp.copyTo(destination, overwrite = true)
            tmp.delete()
        }
    }

    private fun downloadAndExtractRemotePack(
        pack: AsrModelPack,
        destination: File,
        onStatus: (String, Float?) -> Unit
    ) {
        val gzTmp = File(modelsDir, "${pack.id}.tzf.gz.part")
        val rawTmp = File(modelsDir, "${pack.id}.tzf.tmp")
        if (gzTmp.exists()) gzTmp.delete()
        if (rawTmp.exists()) rawTmp.delete()

        val conn = (URL(pack.remoteGzUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "HexAndroid/1.0")
        }
        try {
            conn.connect()
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("Falha HTTP ${conn.responseCode} ao baixar ${pack.id}")
            }
            val totalBytes = conn.contentLengthLong.coerceAtLeast(1L)
            var downloaded = 0L
            conn.inputStream.use { netIn ->
                FileOutputStream(gzTmp).use { fileOut ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = netIn.read(buf)
                        if (n <= 0) break
                        fileOut.write(buf, 0, n)
                        downloaded += n
                        val frac = (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 0.88f)
                        onStatus("Baixando ${pack.title}...", frac)
                    }
                }
            }
        } finally {
            conn.disconnect()
        }

        onStatus("Descompactando ${pack.id}...", 0.94f)
        FileInputStream(gzTmp).use { rawIn ->
            GZIPInputStream(rawIn, 64 * 1024).use { gzIn ->
                FileOutputStream(rawTmp).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = gzIn.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                    out.fd.sync()
                }
            }
        }
        gzTmp.delete()
        if (destination.exists()) destination.delete()
        if (!rawTmp.renameTo(destination)) {
            rawTmp.copyTo(destination, overwrite = true)
            rawTmp.delete()
        }
    }
}
