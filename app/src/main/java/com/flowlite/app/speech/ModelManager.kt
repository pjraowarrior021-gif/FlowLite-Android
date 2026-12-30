package com.flowlite.app.speech

import android.content.Context
import com.flowlite.app.model.FlowSettings
import com.flowlite.app.security.NetworkGuard
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages on-demand Whisper int8 model files under app-private filesDir/models/<id>/.
 * - Enforces NetworkGuard (strict-offline switch) before opening any connection.
 * - Downloads into .part temp files with resume support.
 * - Verifies exact SHA-256 before committing each file.
 */
class ModelManager(context: Context) {

    interface DownloadListener {
        fun onProgress(modelId: String, fileName: String, percent: Int, downloadedBytes: Long, totalBytes: Long)
        fun onComplete(modelId: String)
        fun onError(modelId: String, message: String)
    }

    private val modelsRoot = File(context.applicationContext.filesDir, "models")
    private val cancelFlag = AtomicBoolean(false)

    fun modelDir(modelId: String): File = File(modelsRoot, modelId)

    fun isModelInstalled(modelId: String): Boolean {
        val spec = ModelCatalog.findById(modelId) ?: return false
        val dir = modelDir(modelId)
        return spec.files.all { f ->
            val target = File(dir, f.fileName)
            target.exists() && target.length() == f.sizeBytes
        }
    }

    fun installedSizeBytes(modelId: String): Long {
        val dir = modelDir(modelId)
        if (!dir.exists()) return 0L
        return dir.listFiles()?.sumOf { it.length() } ?: 0L
    }

    fun resolvePaths(modelId: String): Triple<String, String, String>? {
        val spec = ModelCatalog.findById(modelId) ?: return null
        if (!isModelInstalled(modelId)) return null
        val dir = modelDir(modelId)
        val enc = spec.files.firstOrNull { it.role == ModelFileSpec.Role.ENCODER } ?: return null
        val dec = spec.files.firstOrNull { it.role == ModelFileSpec.Role.DECODER } ?: return null
        val tok = spec.files.firstOrNull { it.role == ModelFileSpec.Role.TOKENS } ?: return null
        return Triple(
            File(dir, enc.fileName).absolutePath,
            File(dir, dec.fileName).absolutePath,
            File(dir, tok.fileName).absolutePath
        )
    }

    fun selectModelForLanguage(settings: FlowSettings, languageTag: String): String {
        val isKannada = languageTag.startsWith("kn", ignoreCase = true)
        return if (isKannada) settings.modelForKannada else settings.modelForEnglish
    }

    fun cancelDownload() {
        cancelFlag.set(true)
    }

    fun deleteModel(modelId: String): Boolean {
        val dir = modelDir(modelId)
        if (!dir.exists()) return true
        return dir.deleteRecursively()
    }

    fun downloadModel(spec: WhisperModelSpec, settings: FlowSettings, listener: DownloadListener) {
        cancelFlag.set(false)
        Thread {
            try {
                NetworkGuard.requireOnline(settings)
                val dir = modelDir(spec.id).apply { mkdirs() }
                val totalAll = spec.totalSizeBytes
                var completedBeforeFile = 0L

                for (fileSpec in spec.files) {
                    if (cancelFlag.get()) {
                        listener.onError(spec.id, "Download cancelled.")
                        return@Thread
                    }
                    val target = File(dir, fileSpec.fileName)
                    if (target.exists() && target.length() == fileSpec.sizeBytes &&
                        computeSha256(target).equals(fileSpec.sha256, ignoreCase = true)
                    ) {
                        completedBeforeFile += fileSpec.sizeBytes
                        continue
                    }

                    val part = File(dir, "${fileSpec.fileName}.part")
                    downloadSingleFile(
                        spec = spec,
                        fileSpec = fileSpec,
                        partFile = part,
                        settings = settings,
                        completedBeforeFile = completedBeforeFile,
                        totalAll = totalAll,
                        listener = listener
                    )

                    if (cancelFlag.get()) {
                        listener.onError(spec.id, "Download cancelled.")
                        return@Thread
                    }

                    listener.onProgress(
                        spec.id,
                        "Verifying ${fileSpec.fileName}…",
                        (((completedBeforeFile + fileSpec.sizeBytes) * 100L) / totalAll).toInt().coerceIn(0, 99),
                        completedBeforeFile + fileSpec.sizeBytes,
                        totalAll
                    )

                    val actualSha = computeSha256(part)
                    if (!actualSha.equals(fileSpec.sha256, ignoreCase = true)) {
                        part.delete()
                        listener.onError(spec.id, "Checksum mismatch for ${fileSpec.fileName}. Corrupt file deleted.")
                        return@Thread
                    }

                    if (target.exists()) target.delete()
                    if (!part.renameTo(target)) {
                        part.copyTo(target, overwrite = true)
                        part.delete()
                    }
                    completedBeforeFile += fileSpec.sizeBytes
                }

                listener.onProgress(spec.id, "Ready", 100, totalAll, totalAll)
                listener.onComplete(spec.id)
            } catch (e: NetworkGuard.StrictOfflineException) {
                listener.onError(spec.id, e.message ?: "Strict Offline mode is ON.")
            } catch (e: Exception) {
                listener.onError(spec.id, e.message ?: "Download failed.")
            }
        }.apply {
            name = "FlowLite-ModelDownload"
            start()
        }
    }

    private fun downloadSingleFile(
        spec: WhisperModelSpec,
        fileSpec: ModelFileSpec,
        partFile: File,
        settings: FlowSettings,
        completedBeforeFile: Long,
        totalAll: Long,
        listener: DownloadListener
    ) {
        NetworkGuard.requireOnline(settings)
        var existing = if (partFile.exists()) partFile.length() else 0L
        if (existing > fileSpec.sizeBytes) {
            partFile.delete()
            existing = 0L
        }

        val conn = (URL(fileSpec.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            if (existing > 0L) {
                setRequestProperty("Range", "bytes=$existing-")
            }
        }

        try {
            val code = conn.responseCode
            val append = code == HttpURLConnection.HTTP_PARTIAL && existing > 0L
            if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                throw IllegalStateException("HTTP $code while downloading ${fileSpec.fileName}")
            }
            if (!append) existing = 0L

            conn.inputStream.use { input ->
                FileOutputStream(partFile, append).use { output ->
                    val buf = ByteArray(64 * 1024)
                    var fileBytes = existing
                    var lastReport = 0L
                    while (!cancelFlag.get()) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        fileBytes += read
                        val now = System.currentTimeMillis()
                        if (now - lastReport >= 200L) {
                            lastReport = now
                            val overall = completedBeforeFile + fileBytes
                            val pct = ((overall * 100L) / totalAll).toInt().coerceIn(0, 99)
                            listener.onProgress(spec.id, fileSpec.fileName, pct, overall, totalAll)
                        }
                    }
                    output.flush()
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun computeSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
