package com.dawoyan.roomik.game

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.platform.LocalContext
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The game's own AI for phones without Gemini Nano: a small open model (Qwen 2.5, Apache 2.0) downloaded once and run
 * on the phone with MediaPipe. [Brain.ask] uses Gemini Nano when the phone has it, otherwise this.
 */
object LocalBrain {
    enum class Model(val title: String, val file: String, val bytes: Long, val url: String) {
        SMALL("Փոքր · 550 MB · արագ", "qwen2.5-0.5b-q8.task", 546_660_344L,
            "https://huggingface.co/litert-community/Qwen2.5-0.5B-Instruct/resolve/main/Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task"),
        SMART("Խելացի · 1.6 GB", "qwen2.5-1.5b-q8.task", 1_597_913_616L,
            "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task"),
        GEMMA4("Google Gemma 4 · 2.6 GB · ամենախելացին", "gemma-4-E2B-it.litertlm", 2_588_147_712L,
            "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm"),
    }

    /** A LiteRT-LM model file (.litertlm, Gemma 4 and newer) rather than a MediaPipe .task: by its first bytes. */
    fun isLiteRt(f: File): Boolean = runCatching { f.inputStream().use { String(it.readNBytes(8)) } }.getOrDefault("").startsWith("LITERTLM")

    private fun dir(context: Context) = File(context.getExternalFilesDir(null) ?: context.filesDir, "llm").apply { mkdirs() }
    fun file(context: Context, m: Model) = File(dir(context), m.file)
    /** The downloaded model, the smarter one first. */
    fun installed(context: Context): Model? = Model.entries.reversed().firstOrNull { file(context, it).let { f -> f.length() == it.bytes || it == Model.GEMMA4 && f.length() > 2_000_000_000L && prefsDone(context, it) } }
    private fun prefsDone(context: Context, m: Model) = prefs(context).getBoolean("llm_done_${m.name}", false)
    fun ready(context: Context) = active(context) != null

    /** A model file the player brought in themselves (a Gemma or other MediaPipe .task / .litertlm file). */
    fun imported(context: Context): File? = prefs(context).getString("llm_imported", null)?.let { File(it) }?.takeIf { it.length() > 0 }

    /** The model she thinks with: an imported one first, else the best downloaded one. */
    fun active(context: Context): File? = imported(context) ?: installed(context)?.let { file(context, it) }

    /** How to wrap a question for a MediaPipe .task model in [f], from its name: Gemma's turns, Qwen's, or plain text. */
    private fun wrap(f: File, system: String?, prompt: String): String {
        val n = f.name.lowercase()
        val sys = system ?: "You are a helpful character in a cosy house-building game."
        return when {
            "gemma" in n -> "<start_of_turn>user\n$sys\n\n$prompt<end_of_turn>\n<start_of_turn>model\n"
            "qwen" in n -> "<|im_start|>system\n$sys<|im_end|>\n<|im_start|>user\n$prompt<|im_end|>\n<|im_start|>assistant\n"
            "llama" in n -> "<|start_header_id|>system<|end_header_id|>\n\n$sys<|eot_id|><|start_header_id|>user<|end_header_id|>\n\n$prompt<|eot_id|><|start_header_id|>assistant<|end_header_id|>\n\n"
            "phi" in n -> "<|system|>\n$sys<|end|>\n<|user|>\n$prompt<|end|>\n<|assistant|>\n"
            else -> "$sys\n\n$prompt\n"
        }
    }

    /** One loaded model, whichever engine runs it. */
    private interface Engine : AutoCloseable { fun answer(system: String?, prompt: String, maxOut: Int): String }

    /** MediaPipe for .task files; each answer in a fresh session with sampling, so it does not get stuck repeating. */
    private class TaskEngine(context: Context, val f: File) : Engine {
        private val llm = LlmInference.createFromOptions(context.applicationContext,
            LlmInference.LlmInferenceOptions.builder().setModelPath(f.absolutePath).setMaxTokens(1280).build())
        override fun answer(system: String?, prompt: String, maxOut: Int): String {
            val session = com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession.createFromOptions(llm,
                com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession.LlmInferenceSessionOptions.builder()
                    .setTopK(40).setTopP(0.95f).setTemperature(0.7f).setRandomSeed((System.nanoTime() and 0xffff).toInt()).build())
            return try { session.addQueryChunk(wrap(f, system, prompt)); session.generateResponse() } finally { session.close() }
        }
        override fun close() = llm.close()
    }

    /** LiteRT-LM for .litertlm files (Gemma 4…): it knows the model's own chat layout. */
    private class LiteRtEngine(context: Context, f: File) : Engine {
        private val engine = com.google.ai.edge.litertlm.Engine(com.google.ai.edge.litertlm.EngineConfig(modelPath = f.absolutePath,
            backend = com.google.ai.edge.litertlm.Backend.CPU(), cacheDir = context.cacheDir.path)).also { it.initialize() }
        override fun answer(system: String?, prompt: String, maxOut: Int): String {
            val conv = engine.createConversation(com.google.ai.edge.litertlm.ConversationConfig(
                systemInstruction = system?.let { com.google.ai.edge.litertlm.Contents.of(it) },
                samplerConfig = com.google.ai.edge.litertlm.SamplerConfig(40, 0.95, 0.7, (System.nanoTime() and 0xffff).toInt()),
                maxOutputToken = maxOut))
            return try {
                conv.sendMessage(prompt).contents.contents.filterIsInstance<com.google.ai.edge.litertlm.Content.Text>().joinToString("") { it.text }
            } finally { conv.close() }
        }
        override fun close() = engine.close()
    }

    private fun open(context: Context, f: File): Engine = if (isLiteRt(f)) LiteRtEngine(context, f) else TaskEngine(context, f)

    /** The answer without the model's leftovers: end marks, thinking, and runs of one repeated letter. */
    private fun clean(text: String): String = text
        .replace(Regex("(?s)<think>.*?</think>"), "").substringBefore("<|im_end|>").substringBefore("<end_of_turn>")
        .substringBefore("<|eot_id|>").substringBefore("<|end|>").replace(Regex("(.)\\1{5,}"), "$1")
        .replace(Regex("(.{2,12}?)\\1{3,}"), "$1").trim().take(600)

    /**
     * Copies the model file at [uri] into the game (gigabytes: [progress] gets bytes done and total), checks that it
     * really loads, and makes it her brain. Returns null when it worked, else what went wrong.
     */
    suspend fun import(context: Context, uri: Uri, progress: (Long, Long) -> Unit): String? = withContext(Dispatchers.IO) {
        val cr = context.contentResolver
        var name = "model.task"; var total = -1L
        cr.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = c.getString(it) ?: name }
                c.getColumnIndex(android.provider.OpenableColumns.SIZE).takeIf { it >= 0 }?.let { total = c.getLong(it) }
            }
        }
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext !in setOf("task", "litertlm", "bin")) return@withContext "Սա AI ֆայլ չէ ($name)։ Ընտրեք .task կամ .litertlm ֆայլ։"
        val free = dir(context).usableSpace
        if (total > 0 && total + 200_000_000L > free) return@withContext "Հեռախոսում բավարար տեղ չկա՝ պետք է ${total / 1_000_000} MB, ազատ է ${free / 1_000_000} MB։"
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val target = File(dir(context), "imported_$safe")
        val part = File(dir(context), "imported_$safe.part")
        try {
            cr.openInputStream(uri)!!.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(8 shl 20); var done = 0L; var last = 0L
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        out.write(buf, 0, n); done += n
                        if (done - last > 32_000_000L) { last = done; progress(done, total) }
                    }
                    progress(done, total)
                }
            }
            target.delete(); part.renameTo(target)
        } catch (e: Exception) {
            part.delete()
            com.dawoyan.roomik.Diagnostics.record(context, "llm_import_failed copy ${e.javaClass.simpleName}: ${e.message?.take(160)}")
            return@withContext "Չհաջողվեց պատճենել ֆայլը։"
        }
        // the engine goes by the name's ending: a LiteRT-LM file must end in .litertlm, a MediaPipe one in .task
        var model = target
        val wanted = if (isLiteRt(target)) "litertlm" else "task"
        if (target.extension.lowercase() != wanted) { model = File(dir(context), target.nameWithoutExtension + "." + wanted); model.delete(); target.renameTo(model) }
        // does it really load?
        val error = synchronized(this@LocalBrain) {
            runCatching {
                engine?.close(); engine = null; enginePath = null
                engine = open(context, model)
                enginePath = model.absolutePath
            }.exceptionOrNull()
        }
        if (error != null) {
            model.delete()
            com.dawoyan.roomik.Diagnostics.record(context, "llm_import_failed load $name ${error.javaClass.simpleName}: ${error.message?.take(200)}")
            return@withContext "Ֆայլը պատճենվեց, բայց չբեռնվեց որպես AI (${error.message?.take(120)})։"
        }
        imported(context)?.takeIf { it != model }?.delete()
        prefs(context).edit().putString("llm_imported", model.absolutePath).apply()
        com.dawoyan.roomik.Diagnostics.record(context, "llm_imported $name size=${model.length()} engine=$wanted")
        null
    }

    /** An import running in the background (it goes on when the dialog is closed): bytes done and total. */
    @Volatile var importing: Pair<Long, Long>? = null; private set
    @Volatile var importMessage: String = ""; private set
    private val background = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    fun startImport(context: Context, uri: Uri) {
        if (importing != null) return
        val app = context.applicationContext
        importing = 0L to -1L; importMessage = "Պատճենում եմ AI ֆայլը…"
        background.launch {
            val err = import(app, uri) { done, total -> importing = done to total }
            importing = null
            importMessage = err ?: "✓ Ներմուծված AI-ն հիմա իր ուղեղն է՝ ${Brain.name(app)}"
        }
    }

    /** Forgets the imported model and deletes its copy. */
    fun removeImported(context: Context) {
        synchronized(this) { engine?.close(); engine = null; enginePath = null }
        imported(context)?.delete()
        prefs(context).edit().remove("llm_imported").apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences("mariam_companion", Context.MODE_PRIVATE)

    /** Starts the download with the phone's download manager (it carries on in the background, with a notification). */
    fun download(context: Context, m: Model) {
        val target = file(context, m); target.delete()
        val dm = context.getSystemService(DownloadManager::class.java)
        val id = dm.enqueue(DownloadManager.Request(Uri.parse(m.url)).setTitle("Mariam Land · AI").setDescription(m.title)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationUri(Uri.fromFile(target)).setAllowedOverMetered(true))
        prefs(context).edit().putLong("llm_download", id).putString("llm_download_model", m.name).apply()
    }

    /** The download in progress: its model and 0..1, or null when none is running. */
    fun progress(context: Context): Pair<Model, Float>? {
        val id = prefs(context).getLong("llm_download", -1L).takeIf { it >= 0 } ?: return null
        val m = runCatching { Model.valueOf(prefs(context).getString("llm_download_model", "") ?: "") }.getOrNull() ?: return null
        val dm = context.getSystemService(DownloadManager::class.java)
        dm.query(DownloadManager.Query().setFilterById(id)).use { c ->
            if (!c.moveToFirst()) { prefs(context).edit().remove("llm_download").apply(); return null }
            val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            if (status == DownloadManager.STATUS_SUCCESSFUL || status == DownloadManager.STATUS_FAILED) {
                prefs(context).edit().remove("llm_download").putBoolean("llm_done_${m.name}", status == DownloadManager.STATUS_SUCCESSFUL).apply()
                com.dawoyan.roomik.Diagnostics.record(context, "llm_download ${m.name} status=${if (status == DownloadManager.STATUS_SUCCESSFUL) "ok" else "failed reason=" + c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))} size=${file(context, m).length()}")
                return null
            }
            val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            return m to (done.toFloat() / m.bytes).coerceIn(0f, 1f)
        }
    }

    private var engine: Engine? = null
    private var enginePath: String? = null

    /** An answer from her model ([system] says who she is, [maxOut] caps its length), or null when there is none or it failed. */
    suspend fun ask(context: Context, prompt: String, system: String? = null, maxOut: Int = 200): String? = withContext(Dispatchers.Default) {
        val f = active(context) ?: return@withContext null
        synchronized(this@LocalBrain) {
            runCatching {
                if (engine == null || enginePath != f.absolutePath) {
                    engine?.close(); engine = null
                    engine = open(context, f)
                    enginePath = f.absolutePath
                }
                clean(engine!!.answer(system, prompt, maxOut)).ifBlank { null }
            }.onFailure { com.dawoyan.roomik.Diagnostics.record(context, "llm_error ${it.javaClass.simpleName}: ${it.message?.take(160)}") }.getOrNull()
        }
    }
}

/** One way to think for the resident: Gemini Nano when the phone has it, else the game's own downloaded model. */
object Brain {
    suspend fun nano(): Boolean = runCatching { Generation.getClient().let { c -> try { c.checkStatus() == FeatureStatus.AVAILABLE } finally { c.close() } } }.getOrDefault(false)

    suspend fun available(context: Context): Boolean = nano() || LocalBrain.ready(context)

    suspend fun ask(context: Context, prompt: String, maxOut: Int = 300): String? =
        if (LocalBrain.imported(context) == null && nano()) runCatching { Generation.getClient().let { c -> try { c.generateContent(prompt).candidates.firstOrNull()?.text } finally { c.close() } } }.getOrNull()
        else LocalBrain.ask(context, prompt, maxOut = maxOut)

    fun name(context: Context): String = LocalBrain.imported(context)?.name?.removePrefix("imported_")?.substringBeforeLast('.')
        ?: LocalBrain.installed(context)?.let { when (it) { LocalBrain.Model.GEMMA4 -> "Gemma 4"; LocalBrain.Model.SMART -> "Qwen 2.5 (1.5B)"; else -> "Qwen 2.5 (0.5B)" } } ?: "Gemini Nano"
}

/** Download choice and progress for the game's own AI. */
@Composable
fun LocalBrainSetup() {
    val context = LocalContext.current
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(1000); tick++ } }
    val installed = remember(tick) { LocalBrain.active(context) }
    val progress = remember(tick) { LocalBrain.progress(context) }
    val copying = remember(tick) { LocalBrain.importing }
    val message = remember(tick) { LocalBrain.importMessage }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { LocalBrain.startImport(context, uri); tick++ }
    }
    Column {
        copying?.let { (done, total) ->
            Text("📂 Պատճենվում է… ${done / 1_000_000} MB" + if (total > 0) " / ${total / 1_000_000} MB" else "", style = MaterialTheme.typography.labelMedium)
            if (total > 0) LinearProgressIndicator(progress = { (done.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
        }
        if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall)
        if (copying == null) TextButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text("📂 Ներմուծել AI ֆայլ (.task, Gemma…)") }
        if (copying == null && LocalBrain.imported(context) != null) TextButton(onClick = { LocalBrain.removeImported(context); tick++ }) { Text("🗑 Հեռացնել ներմուծված AI-ն") }
        when {
            installed != null -> Text("✓ ${Brain.name(context)}-ն պատրաստ է և աշխատում է այս հեռախոսում", style = MaterialTheme.typography.labelMedium)
            progress != null -> {
                Text("⬇ Ներբեռնվում է ${progress.first.title}… ${Math.round(progress.second * 100)}%", style = MaterialTheme.typography.labelMedium)
                LinearProgressIndicator(progress = { progress.second }, modifier = Modifier.fillMaxWidth())
            }
            else -> {
                Text("Այս հեռախոսում Gemini Nano չկա։ Ներբեռնեք խաղի սեփական AI-ն (մեկ անգամ, Wi-Fi-ով ավելի լավ է)՝", style = MaterialTheme.typography.bodySmall)
                LocalBrain.Model.entries.forEach { m -> TextButton(onClick = { LocalBrain.download(context, m); tick++ }) { Text("⬇ ${m.title}") } }
            }
        }
    }
}
