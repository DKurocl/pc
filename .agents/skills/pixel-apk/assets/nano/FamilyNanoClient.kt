package ua.olex.family.nano

import android.content.Context
import com.google.mlkit.common.MlKit
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

import ua.olex.family.NanoEngine
import ua.olex.family.NanoStatus
import ua.olex.family.checkedTopic

/** Calls are owned by a resumed screen. No workers, chat history or remote inference. */
internal class FamilyNanoClient<T : Enum<T>> : NanoEngine<T> {
    private val lock = Mutex()
    private var initialized = false

    private suspend fun <T> use(context: Context, timeout: Long, block: suspend (GenerativeModel) -> T): T? =
        withContext(Dispatchers.IO) {
            withTimeoutOrNull(timeout) {
                try {
                    lock.withLock {
                        if (!initialized) {
                            MlKit.initialize(context.applicationContext)
                            initialized = true
                        }
                        val model = Generation.getClient()
                        try { block(model) } finally { model.close() }
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    null
                } catch (_: LinkageError) {
                    null
                }
            }
        }

    override suspend fun status(context: Context, download: Boolean): NanoStatus =
        use(context, if (download) 900_000L else 10_000L) { model ->
            when (model.checkStatus()) {
                FeatureStatus.AVAILABLE -> NanoStatus.READY
                FeatureStatus.DOWNLOADING -> NanoStatus.DOWNLOADING
                FeatureStatus.DOWNLOADABLE -> if (!download) NanoStatus.DOWNLOADABLE else {
                    val end = model.download().first { it is DownloadStatus.DownloadFailed || it is DownloadStatus.DownloadCompleted }
                    if (end is DownloadStatus.DownloadCompleted) NanoStatus.READY else NanoStatus.FAILED
                }
                else -> NanoStatus.UNAVAILABLE
            }
        } ?: NanoStatus.FAILED

    override suspend fun choose(context: Context, prompt: String, choices: Collection<T>): T? =
        use(context, 8_000L) { model ->
            if (model.checkStatus() != FeatureStatus.AVAILABLE) return@use null
            checkedTopic(model.generateContent(prompt).candidates.firstOrNull()?.text, choices)
        }
}
