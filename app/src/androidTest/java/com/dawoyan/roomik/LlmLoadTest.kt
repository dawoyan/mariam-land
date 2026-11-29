package com.dawoyan.roomik

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dawoyan.roomik.game.LocalBrain
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The game's own AI path with model files pushed to /data/local/tmp (each skipped when missing). */
@RunWith(AndroidJUnit4::class)
class LlmLoadTest {
    private val system = "Ты — Маша, тебе 18, ты живёшь в уютном доме в игре. Что известно: Спальня есть, Кухня есть; сейчас ты: Дома; настроение 15 из 100; последнее дело: eat, 3 мин назад. Отвечай как Маша, от первого лица, тепло, одним-двумя короткими предложениями, на том же языке, что и вопрос. Ничего не выдумывай."

    private fun run(src: String, m: LocalBrain.Model) {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val f = File(src)
        val target = LocalBrain.file(ctx, m)
        if (target.length() != m.bytes) {
            if (!f.exists()) return
            LocalBrain.Model.entries.forEach { LocalBrain.file(ctx, it).delete() }
            f.copyTo(target, overwrite = true)
        }
        for (q in listOf("Как дела?", "ոնց ես՞")) {
            val t = System.currentTimeMillis()
            val a = kotlinx.coroutines.runBlocking { LocalBrain.ask(ctx, q, system, 120) }
            android.util.Log.i("LlmLoadTest", "${m.name} [$q] in ${System.currentTimeMillis() - t} ms: $a")
        }
    }

    @Test fun qwenTask() = run("/data/local/tmp/qwen.task", LocalBrain.Model.SMALL)
    @Test fun gemma4() = run("/data/local/tmp/gemma4.litertlm", LocalBrain.Model.GEMMA4)
}
