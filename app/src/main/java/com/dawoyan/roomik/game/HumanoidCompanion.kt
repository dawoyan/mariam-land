package com.dawoyan.roomik.game

import android.content.Context
import android.speech.tts.TextToSpeech
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.filled.Send
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.clickable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.dawoyan.roomik.AppViewModel
import com.dawoyan.roomik.R
import com.dawoyan.roomik.core.PointKind
import com.dawoyan.roomik.core.allFloors
import com.dawoyan.roomik.core.YardKind
import com.dawoyan.roomik.core.growing
import com.dawoyan.roomik.core.ResidentNavigation
import com.dawoyan.roomik.core.floor
import com.dawoyan.roomik.core.groundFloor
import com.dawoyan.roomik.core.SITE
import com.dawoyan.roomik.Diagnostics
import java.util.Locale
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.common.FeatureStatus

private data class HomeProgress(val bedrooms: Int, val bed: Boolean, val toilet: Boolean, val kitchen: Boolean, val lights: Int, val yard: Boolean) {
    val checks get() = listOf("Ննջասենյակ" to (bedrooms > 0), "Մահճակալ" to bed, "Զուգարան" to toilet, "Խոհանոց" to kitchen, "Լույս" to (lights > 0), "Բակ" to yard)
    val score: Int get() = checks.count { it.second } * 100 / checks.size
    val complete: Boolean get() = checks.all { it.second }
    fun next(): String = when {
        bedrooms < 1 -> "Мне нужна спальня. Добавьте комнату и выберите тип «Спальня». / Ինձ ննջասենյակ է պետք։"
        !bed -> "Мне нужна кровать, чтобы спать. / Ինձ մահճակալ է պետք։"
        !toilet -> "Я не вижу туалет. Добавьте его в ванной. / Ես զուգարան չեմ տեսնում։ Ավելացրեք այն լոգասենյակում։"
        !kitchen -> "Нужна кухня: поставьте холодильник и плиту. / Խոհանոցի համար ավելացրեք սառնարան և վառարան։"
        lights < 1 -> "Дома темно. Интерьер → 💡 Лампа → нажмите внутри комнаты. / Տանը մութ է։ Ինտերիերում ավելացրեք լամպ։"
        !yard -> "Хочу двор! Добавьте участок в инструментах участка. / Ես բակ եմ ուզում։ Ավելացրեք հողամաս։"
        else -> "Дом готов, мне здесь нравится! / Տունը պատրաստ է, ինձ այստեղ դուր է գալիս։"
    }
}

/** The resident is both a visual companion and a live checklist for the room plan. */
@Composable
fun HumanoidCompanion(vm: AppViewModel) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mariam_companion", Context.MODE_PRIVATE) }
    var selected by remember { mutableStateOf(prefs.getString("character", "") ?: "") }
    var residentName by remember { mutableStateOf(prefs.getString("name", "") ?: "") }
    var residentAge by remember { mutableStateOf(prefs.getInt("age", 0)) }
    var place by remember { mutableStateOf(prefs.getString("place", "Дома") ?: "Дома") }
    var happiness by remember { mutableStateOf(prefs.getInt("happiness", 50)) }
    var dialog by remember { mutableStateOf(selected.isEmpty()) }
    var careOpen by remember { mutableStateOf(false) }
    var shopOpen by remember { mutableStateOf(false) }
    var mindOpen by remember { mutableStateOf(false) }
    // her mood comes from her needs, kept up to date by the 3D view
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(2000); happiness = prefs.getInt("happiness", happiness) } }
    val progress = remember(vm.root) { homeProgress(vm) }
    var navigation by remember(vm.root, vm.floor) { mutableStateOf<ResidentNavigation.Diagnosis?>(null) }
    androidx.compose.runtime.LaunchedEffect(vm.root, vm.floor) {
        val root = vm.root ?: return@LaunchedEffect
        val floorNumber = if (vm.floor == SITE) root.groundFloor else vm.floor
        val plan = root.floor(floorNumber)
        val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { ResidentNavigation.diagnose(plan) }
        navigation = result
        Diagnostics.record(context, "navigation floor=$floorNumber rooms=${result.rooms} doors=${result.doors} exteriorEntry=${result.exteriorEntry} points=${result.points} lengthMm=${result.lengthMm} reason=${result.reason} walls=${plan.walls.size} openings=${plan.openings.size} furniture=${plan.items.size}")
    }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    androidx.compose.runtime.LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(60000); now = System.currentTimeMillis() } }
    val dryTree = vm.root?.allFloors.orEmpty().flatMap { it.models }.firstOrNull { tree ->
        val key = "tree_${vm.root?.id}_${tree.id}"
        tree.yard?.kind?.growing == true && prefs.contains(key) && now - prefs.getLong(key, now) >= 14 * 3600000L
    }
    val concern = when {
        navigation?.reason == "no_detected_indoor_room" -> "Я не вижу закрытой комнаты. Проверьте, соединены ли стены. / Ես փակ սենյակ չեմ տեսնում։"
        navigation?.reason == "no_usable_door" -> "Я не вижу подходящей двери. Добавьте дверь в стену дома. / Տան պատի մեջ դուռ է պետք։"
        navigation?.reason == "no_safe_exterior_entry_found" -> "Я не могу найти путь с улицы в дом. Проверьте наружную дверь и свободное место рядом. / Չեմ գտնում մուտքը դեպի տուն։"
        !progress.complete -> progress.next()
        prefs.getBoolean("dog", false) && now - prefs.getLong("dog_fed", now) > 12 * 3600000L -> "Собака голодна, давай её покормим. / Շունը սոված է, կերակրենք նրան։"
        dryTree != null -> "Дерево ${dryTree.name} засыхает, ему нужна вода. / Ծառը ջրի կարիք ունի։"
        now - prefs.getLong("cleaned", 0L) > 24 * 3600000L -> "Дома пора пропылесосить. / Ժամանակն է փոշեկուլով մաքրել տունը։"
        else -> "Спасибо, дома хорошо! / Շնորհակալ եմ, տանը լավ է։"
    }
    val speak = rememberRussianSpeech(context)
    val pulse by rememberInfiniteTransition(label = "resident")
        .animateFloat(0f, 5f, infiniteRepeatable(tween(1100, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "resident-breath")
    val name = residentName.ifBlank { if (selected == "boy") "Максим" else "Марьям" }
    val portrait = if (selected == "boy") R.drawable.mariam_guide_boy else R.drawable.mariam_guide
    val face = when { happiness < 35 -> "😟"; happiness >= 70 -> "😁"; happiness >= 55 -> "😊"; else -> "🙂" }
    fun go(destination: String) {
        place = destination
        happiness = (happiness + when (destination) { "Работа" -> -6; "Магазин" -> 8; "Спортзал" -> 6; else -> 2 }).coerceIn(0, 100)
        prefs.edit().putString("place", place).putInt("happiness", happiness).apply()
    }

    Surface(color = Color.Transparent, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(portrait), contentDescription = name, modifier = Modifier.height(64.dp).clickable { dialog = true })
                Text("$face $name · $happiness%", modifier = Modifier.weight(1f).clickable { dialog = true }, style = MaterialTheme.typography.labelLarge)
                TextButton(onClick = { mindOpen = true }) { Text("🧠") }
                TextButton(onClick = { careOpen = true }) { Text("🌱 🐕") }
                TextButton(onClick = { speak(concern.substringBefore(" / ")) }) { Text("🔊") }
                TextButton(onClick = { dialog = true }) { Text("💬") }
            }
            Text("💬 ${concern.substringAfter(" / ", "Տունը դեռ բարելավելու կարիք ունի։")}", modifier = Modifier.clickable { dialog = true }, style = MaterialTheme.typography.labelSmall, maxLines = 2)
            Text(progress.checks.joinToString("  ") { (label, done) -> "${if (done) "✓" else "○"} $label" }, style = MaterialTheme.typography.labelSmall, maxLines = 2)
        }
    }
    if (dialog && selected.isEmpty()) CharacterChoice(
        onPick = { choice, chosenName, age ->
            selected = choice
            residentName = chosenName
            residentAge = age
            prefs.edit().putString("character", choice).putString("name", chosenName).putInt("age", age).apply()
            speak("Привет! Я $chosenName, мне $age. Я хочу уютный дом.")
        }
    )
    if (dialog && selected.isNotEmpty()) ResidentDialog(name, residentAge, portrait, face, progress, concern, pulse, place, happiness, speak, { destination ->
        go(destination)
        if (destination == "Магазин") { dialog = false; shopOpen = true }
    }) { dialog = false }
    // Her creative life: every so often she draws a picture of her day (and, with Gemini Nano, writes a thought).
    var newDrawing by remember { mutableStateOf<Drawing?>(null) }
    LaunchedEffect(selected) {
        if (selected.isEmpty()) return@LaunchedEffect
        kotlinx.coroutines.delay(3 * 60000L)
        while (true) {
            if (System.currentTimeMillis() - prefs.getLong("last_drawing", 0L) >= 25 * 60000L)
                runCatching { Artist.createNow(context) }.getOrNull()?.let { newDrawing = it }
            kotlinx.coroutines.delay(60000L)
        }
    }
    newDrawing?.let { d ->
        AlertDialog(onDismissRequest = { newDrawing = null }, title = { Text("🎨 $name-ը նկար է նկարել քեզ համար") }, text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                DrawingView(d, Modifier.fillMaxWidth())
                Text("«${d.title}»" + if (d.byAi) " · " + Brain.name(context) else "", style = MaterialTheme.typography.labelMedium)
            }
        }, confirmButton = { TextButton(onClick = { newDrawing = null }) { Text("Շնորհակալություն ❤️") } })
    }
    if (mindOpen) MindDialog(name, prefs) { mindOpen = false }
    if (shopOpen) AlertDialog(onDismissRequest = { shopOpen = false }, title = { Text("🛍️ Խանութ") }, text = {
        Column {
            Text("Ընտրեք առարկան և 2D տեսքում սեղմեք հատակին՝ տեղադրելու համար։")
            TextButton(onClick = { shopOpen = false; go("Дома"); vm.placeShopItem("vacuum") }) { Text("🧹 Փոշեկուլ") }
            TextButton(onClick = { shopOpen = false; go("Дома"); vm.placeShopItem("robot_vacuum") }) { Text("🤖 Ռոբոտ փոշեկուլ") }
        }
    }, confirmButton = { TextButton(onClick = { shopOpen = false; go("Дома") }) { Text("Տուն") } })
    if (careOpen) {
        val root = vm.root
        val trees = root?.allFloors.orEmpty().flatMap { it.models }
            .filter { it.yard?.kind?.growing == true }
        var tick by remember { mutableStateOf(System.currentTimeMillis()) }
        var dog by remember { mutableStateOf(prefs.getBoolean("dog", false)) }
        var cat by remember { mutableStateOf(prefs.getBoolean("cat", false)) }
        var catFed by remember { mutableStateOf(prefs.getLong("cat_fed", 0L)) }
        var fed by remember { mutableStateOf(prefs.getLong("dog_fed", 0L)) }
        val homeItems = root?.allFloors.orEmpty().flatMap { it.items }
        val hasVacuum = homeItems.any { it.kind == "vacuum" }
        val hasRobot = homeItems.any { it.kind == "robot_vacuum" }
        var cleaned by remember { mutableStateOf(prefs.getLong("cleaned", 0L)) }
        androidx.compose.runtime.LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(1000); tick = System.currentTimeMillis() } }
        AlertDialog(onDismissRequest = { careOpen = false; now = System.currentTimeMillis() }, title = { Text("Տան խնամք") }, text = {
            Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                Text(if (cleaned == 0L || tick - cleaned > 24 * 3600000L) "🏠 Ժամանակն է մաքրել" else "✨ Հատակը մաքուր է")
                if (hasVacuum) Text("🧹 3D տեսքում սեղմեք փոշեկուլի վրա՝ մաքրումը սկսելու համար։")
                if (hasRobot) Text("🤖 3D տեսքում սեղմեք փոշեկուլի վրա՝ մաքրումը սկսելու համար։")
                if (!hasVacuum || !hasRobot) TextButton(onClick = { careOpen = false; shopOpen = true }) { Text("🛍️ Ընտրել փոշեկուլ") }
                if (trees.isEmpty()) Text("Բակում ծառ տնկեք։")
                Text("🧺 Տանը՝ 🍎 ${prefs.getInt("pantry_apples", 0)} · 🥕 ${prefs.getInt("pantry_veg", 0)}" + com.dawoyan.roomik.core.Crop.entries.filter { prefs.getInt("pantry_${it.name}", 0) > 0 }.joinToString("") { " · ${it.icon} ${prefs.getInt("pantry_${it.name}", 0)}" })
                trees.forEach { tree ->
                    val key = "tree_${root?.id}_${tree.id}"
                    val last = prefs.getLong(key, tick).also { if (!prefs.contains(key)) prefs.edit().putLong(key, it).apply() }
                    val dryness = (((tick - last).coerceAtLeast(0L) / 3600000L) * 5).coerceIn(0, 100).toInt()
                    Text("${tree.name}: չորություն $dryness% ${if (dryness >= 70 && (tick / 500) % 2L == 0L) "🔴" else "🌱"}", color = if (dryness >= 70) Color.Red else Color.Unspecified)
                    TextButton(onClick = { prefs.edit().putLong(key, System.currentTimeMillis()).apply(); tick = System.currentTimeMillis() }) { Text("💧 Ջրել") }
                }
                if (!cat) TextButton(onClick = { cat = true; catFed = tick; prefs.edit().putBoolean("cat", true).putLong("cat_fed", tick).apply() }) { Text("🐈 Որդեգրել կատու") }
                else {
                    Text(if (tick - catFed > 12 * 3600000L) "🐈 Կատուն սոված է" else "🐈 Կատուն կուշտ է")
                    Text("Կերակրելու համար բացեք 3D տեսքը և սեղմեք կատվի կոճակը։")
                }
                if (!dog) TextButton(onClick = { dog = true; fed = tick; prefs.edit().putBoolean("dog", true).putLong("dog_fed", tick).apply() }) { Text("🐕 Որդեգրել շուն") }
                else {
                    Text(if (tick - fed > 12 * 3600000L) "🐕 Շունը սոված է" else "🐕 Շունը կուշտ է")
                    TextButton(onClick = {
                        root?.let { house ->
                            prefs.edit().putBoolean("pending_feed_dog", true).apply()
                            careOpen = false
                            vm.selectFloor(house.groundFloor)
                            vm.screen = com.dawoyan.roomik.Screen.VIEW3D
                        }
                    }) { Text("🍖 Տեսնել և կերակրել շանը") }
                }
            }
        }, confirmButton = { TextButton(onClick = { careOpen = false; now = System.currentTimeMillis() }) { Text("Պատրաստ է") } })
    }
}

private fun homeProgress(vm: AppViewModel): HomeProgress {
    val floors = vm.root?.allFloors.orEmpty()
    val items = floors.flatMap { it.items }
    return HomeProgress(
        bedrooms = floors.sumOf { floor -> floor.rooms.count { it.type?.name == "BEDROOM" } },
        bed = items.any { it.kind == "bed" || it.kind == "bed1" },
        toilet = items.any { it.kind == "toilet" },
        kitchen = items.any { it.kind == "fridge" } && items.any { it.kind == "stove" },
        lights = floors.sumOf { floor -> floor.points.count { it.kind == PointKind.LAMP } },
        yard = vm.root?.site != null
    )
}

@Composable
private fun CharacterChoice(onPick: (String, String, Int) -> Unit) {
    var gender by remember { mutableStateOf("girl") }
    var name by remember { mutableStateOf("Марьям") }
    var ageText by remember { mutableStateOf("18") }
    val age = ageText.toIntOrNull()
    AlertDialog(
        onDismissRequest = {},
        icon = { Icon(Icons.Filled.Person, null) },
        title = { Text("Ստեղծեք բնակիչ") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Այս կերպարը կապրի ձեր կառուցած տանը։")
            OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Անուն") }, singleLine = true)
            OutlinedTextField(value = ageText, onValueChange = { ageText = it.filter(Char::isDigit).take(2) }, label = { Text("Տարիք") }, singleLine = true, isError = age != null && age !in 4..99)
            Text("Սեռ")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = { gender = "girl"; if (name == "Максим") name = "Марьям" }, label = { Text(if (gender == "girl") "✓ Աղջիկ" else "Աղջիկ") })
                AssistChip(onClick = { gender = "boy"; if (name == "Марьям") name = "Максим" }, label = { Text(if (gender == "boy") "✓ Տղա" else "Տղա") })
            }
        } },
        confirmButton = { TextButton(enabled = name.isNotBlank() && age in 4..99, onClick = { onPick(gender, name.trim(), age!!) }) { Text("Սկսել կառուցել") } }
    )
}

@Composable
private fun ResidentDialog(name: String, age: Int, portrait: Int, face: String, progress: HomeProgress, message: String, bob: Float, place: String, happiness: Int, speak: (String) -> Unit, go: (String) -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("mariam_companion", Context.MODE_PRIVATE) }
    val model = remember { Generation.getClient() }
    val scope = rememberCoroutineScope()
    var aiStatus by remember { mutableStateOf(-1) }
    var aiBusy by remember { mutableStateOf(false) }
    var aiError by remember { mutableStateOf("") }
    var history by remember { mutableStateOf("") }
    LaunchedEffect(model) {
        try { aiStatus = model.checkStatus() } catch (_: Exception) { aiStatus = FeatureStatus.UNAVAILABLE }
    }
    DisposableEffect(model) { onDispose { model.close() } }
    var question by remember { mutableStateOf("") }
    var reply by remember(message, place) { mutableStateOf(message) }
    // the conversation as bubbles: true = the player, false = her
    var log by remember { mutableStateOf(listOf(false to message.substringAfter(" / ", message))) }
    var aiOpen by remember { mutableStateOf(false) }
    val listState = androidx.compose.foundation.rememberScrollState()
    LaunchedEffect(log.size) { listState.animateScrollTo(listState.maxValue) }
    LaunchedEffect(reply) { val text = reply.substringAfter(" / ", reply); if (log.lastOrNull()?.second != text) log = (log + (false to text)).takeLast(30) }
    fun send() {
                val asked = question.trim().take(500)
                if (asked.isEmpty() || aiBusy) return
                // she writes back in the question's language and always speaks Russian
                val lang = when { asked.any { it in '\u0530'..'\u058F' } -> "Armenian"; asked.any { it in 'а'..'я' || it in 'А'..'Я' } -> "Russian"; else -> "English" }
                log = (log + (true to asked)).takeLast(30); question = ""
                if (aiStatus == FeatureStatus.AVAILABLE || LocalBrain.ready(context)) {
                    scope.launch {
                        aiBusy = true
                        aiError = if (LocalBrain.ready(context)) "Մտածում եմ (${Brain.name(context)})…" else "Մտածում եմ…"
                        try {
                            val lastAction = prefs.getString("last_action", "") ?: ""
                            val lastAt = prefs.getLong("last_action_time", 0L)
                            val minutesAgo = if (lastAt > 0) (System.currentTimeMillis() - lastAt).coerceAtLeast(0) / 60000 else -1
                            // the phone's own small model gets a short, plain brief and answers in the question's language
                            val localSystem = "Ты — $name, тебе $age, ты живёшь в уютном доме в игре. Что известно: ${progress.checks.joinToString { "${it.first} " + if (it.second) "есть" else "нет" }}; сейчас ты: $place; настроение $happiness из 100; последнее дело: ${if (minutesAgo >= 0) "$lastAction, $minutesAgo мин назад" else "нет"}. Отвечай как $name, от первого лица, тепло, одним-двумя короткими предложениями, Ничего не выдумывай. Ответь ровно двумя строками: первая — 'TEXT:' и ответ на языке ${when (lang) { "Armenian" -> "армянском"; "Russian" -> "русском"; else -> "английском" }}; вторая — 'RU:' и тот же ответ по-русски."
                            val prompt = """You are $name, a friendly resident in a house-building game, age $age. Answer the specific question in one or two natural sentences; use recent conversation for follow-up questions. If you don't know, say so. Do not invent facts, events, capabilities or completed actions. You cannot actually perform actions through chat. Home status: ${progress.checks.joinToString { "${it.first}: ${if (it.second) "present" else "missing"}" }}. Location: $place. Mood: $happiness out of 100. Most recent completed activity: ${if (minutesAgo >= 0) "$lastAction, $minutesAgo minutes ago" else "none recorded"}. These facts are the only known facts about the resident's activities.
Recent conversation: $history
User: $asked
Give exactly two lines: TEXT: followed by your answer in $lang, and RU: followed by the same answer in Russian. No other text."""
                            val result = (if (aiStatus == FeatureStatus.AVAILABLE && LocalBrain.imported(context) == null) model.generateContent(prompt).candidates.firstOrNull()?.text else LocalBrain.ask(context, "${if (history.isNotBlank()) "Недавний разговор:$history\n\n" else ""}$asked", localSystem, 220)).orEmpty()
                            val hy0 = Regex("(?im)^\\s*(?:TEXT|HY)\\s*:\\s*(.+)$").find(result)?.groupValues?.get(1)?.trim()
                            val ru0 = Regex("(?im)^\\s*RU\\s*:\\s*(.+)$").find(result)?.groupValues?.get(1)?.trim()
                            // a small model may give only one language, or no labels at all
                            val plain = result.lines().firstOrNull { it.isNotBlank() }?.trim()
                            val hy = hy0?.takeIf { it.isNotBlank() } ?: ru0 ?: plain
                            val ru = ru0?.takeIf { it.isNotBlank() } ?: (hy0 ?: plain)?.takeIf { t -> t.any { it in 'а'..'я' || it in 'А'..'Я' } } ?: ""
                            if (hy.isNullOrBlank()) throw IllegalStateException("Empty response")
                            reply = "$ru / $hy"
                            history = (history + "\nUser: $asked\nResident: $ru").takeLast(1200)
                            aiError = ""
                            if (ru.any { it in 'а'..'я' || it in 'А'..'Я' }) speak(ru)
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { aiError = "AI-ն չկարողացավ պատասխանել։ Կրկին փորձեք։" }
                        finally { aiBusy = false }
                    }
                } else {
                reply = when {
                    asked.contains("настро", ignoreCase = true) || asked.contains("տրամադր", ignoreCase = true) -> "Моё настроение сейчас $happiness процентов. / Իմ տրամադրությունը հիմա $happiness տոկոս է։"
                    asked.contains("անունդ") || asked.contains("зовут", true) -> "Меня зовут $name. / Իմ անունը $name է։"
                    asked.contains("տարիք") || asked.contains("лет", true) -> "Мне $age лет. / Ես $age տարեկան եմ։"
                    asked.contains("որտեղ") || asked.contains("где", true) -> "Сейчас я $place. / Հիմա ես ${if (place == "Дома") "տանն եմ" else "դրսում եմ"}։"
                    asked.contains("ուտ") || asked.contains("ел", true) -> if (prefs.getLong("routine_eat", 0L) > 0) "Последний приём пищи был ${((System.currentTimeMillis() - prefs.getLong("routine_eat", 0L)).coerceAtLeast(0L) / 60000)} минут назад. / Վերջին անգամ կերել եմ ${((System.currentTimeMillis() - prefs.getLong("routine_eat", 0L)).coerceAtLeast(0L) / 60000)} րոպե առաջ։" else "Я пока не помню, чтобы ела. / Դեռ չեմ հիշում, որ կերած լինեմ։"
                    asked.contains("տուն") || asked.contains("дом", true) -> message
                    else -> "Я пока не знаю ответа. Спроси меня о доме, возрасте или настроении. / Դեռ չգիտեմ պատասխանը։ Հարցրու ինձ տան, տարիքի կամ տրամադրության մասին։"
                }
                // without AI: the written answer in the question's language (Russian or Armenian), spoken in Russian
                if (lang == "Russian") reply.substringBefore(" / ").let { reply = "$it / $it" }
                speak(reply.substringBefore(" / "))
                }
    }
    AlertDialog(
        onDismissRequest = close,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(portrait), null, Modifier.size(44.dp).clip(androidx.compose.foundation.shape.CircleShape).graphicsLayer { translationY = bob / 3 })
                Column(Modifier.padding(start = 10.dp)) {
                    Text("$face $name", style = MaterialTheme.typography.titleMedium)
                    Text("$happiness% · ${when (place) { "Дома" -> "🏠 տանը"; "Работа" -> "💼 աշխատանքում"; "Магазин" -> "🛍️ խանութում"; else -> "🏋️ մարզասրահում" }} · ${progress.checks.count { it.second }}/${progress.checks.size} ✓",
                        style = MaterialTheme.typography.labelSmall)
                }
            }
        },
        text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(listState), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                log.forEach { (mine, text) ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                        Surface(shape = MaterialTheme.shapes.medium, color = if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.widthIn(max = 240.dp)) {
                            Text(text, Modifier.padding(horizontal = 10.dp, vertical = 6.dp), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            if (aiError.isNotEmpty()) Text(aiError, style = MaterialTheme.typography.labelSmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(question, { question = it }, placeholder = { Text("Գրիր…") }, singleLine = true, modifier = Modifier.weight(1f),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Send),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { send() }))
                if (aiBusy) androidx.compose.material3.CircularProgressIndicator(Modifier.padding(start = 8.dp).size(24.dp), strokeWidth = 2.dp)
                else IconButton(enabled = question.isNotBlank(), onClick = { send() }) { Icon(Icons.Filled.Send, "Ուղարկել") }
            }
            if (aiOpen) {
            if (aiStatus == FeatureStatus.DOWNLOADABLE) TextButton(enabled = !aiBusy, onClick = {
                scope.launch {
                    aiBusy = true
                    aiError = "Ներբեռնվում է հեռախոսի AI մոդելը…"
                    try {
                        model.download().collect { }
                        aiStatus = model.checkStatus()
                        aiError = if (aiStatus == FeatureStatus.AVAILABLE) "AI-ն պատրաստ է։" else "Ներբեռնումը չավարտվեց։ Կրկին փորձեք։"
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { aiError = "Չհաջողվեց ներբեռնել AI-ն։ Ստուգեք կապը և կրկին փորձեք։" }
                    finally { aiBusy = false }
                }
            }) { Text("Ներբեռնել հեռախոսի AI-ն") }
                if (aiStatus != FeatureStatus.AVAILABLE) LocalBrainSetup()
            }
        } },
        confirmButton = { Row(verticalAlignment = Alignment.CenterVertically) {
            for ((p, e) in listOf("Дома" to "🏠", "Работа" to "💼", "Магазин" to "🛍️", "Спортзал" to "🏋️"))
                TextButton(onClick = { go(p) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp)) { Text(e) }
            TextButton(onClick = { aiOpen = !aiOpen }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp)) { Text("🤖") }
            IconButton(onClick = { speak(reply.substringBefore(" / ")) }) { Icon(Icons.Filled.Campaign, "Озвучить") }
            TextButton(onClick = close) { Text("✕") }
        } }
    )
}

@Composable
fun rememberRussianSpeech(context: Context): (String) -> Unit {
    var tts by remember { mutableStateOf<TextToSpeech?>(null) }
    DisposableEffect(context) {
        val engine = TextToSpeech(context) { }
        tts = engine
        onDispose { engine.stop(); engine.shutdown() }
    }
    return { text -> if (context.getSharedPreferences("mariam_companion", Context.MODE_PRIVATE).getBoolean("sound_enabled", true)) tts?.let { it.language = Locale("ru", "RU"); it.speak(text, TextToSpeech.QUEUE_FLUSH, null, "mariam") } }
}

/** What goes on in her head: needs, what she has learned she likes and dislikes, and her diary. */
@Composable
private fun MindDialog(name: String, prefs: android.content.SharedPreferences, close: () -> Unit) {
    var mind by remember { mutableStateOf(MindStore.load(prefs)) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(1000); mind = MindStore.load(prefs) } }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pictures by remember { mutableStateOf(Artist.drawings(context)) }
    var thoughts by remember { mutableStateOf(Artist.thoughts(context)) }
    var big by remember { mutableStateOf<Drawing?>(null) }
    var drawing by remember { mutableStateOf(false) }
    var aiCode by remember { mutableStateOf<Int?>(null) }
    var downloading by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { aiCode = Artist.aiStatus(context) }
    big?.let { d -> AlertDialog(onDismissRequest = { big = null }, title = { Text("🎨 ${d.title}") }, text = { DrawingView(d, Modifier.fillMaxWidth()) },
        confirmButton = { TextButton(onClick = { big = null }) { Text("Լավ") } }) }
    AlertDialog(onDismissRequest = close, title = { Text("🧠 $name-ի միտքը") }, text = {
        Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (mind.thought.isNotBlank()) Text("💭 ${mind.thought}", style = MaterialTheme.typography.bodyMedium)
            Text("Տրամադրություն՝ ${Math.round(mind.mood)}%", style = MaterialTheme.typography.titleSmall)
            com.dawoyan.roomik.core.Need.entries.forEach { n ->
                val v = mind.need(n)
                Text("${n.icon} ${n.hy} ${Math.round(v)}%", style = MaterialTheme.typography.labelMedium)
                LinearProgressIndicator(progress = { (v / 100).toFloat() }, modifier = Modifier.fillMaxWidth(),
                    color = if (v < 30) Color(0xFFD9534F) else if (v < 60) Color(0xFFE0A030) else Color(0xFF4CAF50))
            }
            val ops = mind.opinions()
            Text("Ինչ է սովորել (${mind.experiences} փորձ)", style = MaterialTheme.typography.titleSmall)
            if (ops.isEmpty()) Text("Դեռ փորձում է ամեն ինչ և սովորում, թե ինչն է իրեն դուր գալիս։", style = MaterialTheme.typography.bodySmall)
            ops.filter { it.third > 3 }.take(4).forEach { (a, slot, _) -> Text("❤️ Սիրում է ${com.dawoyan.roomik.core.SLOT_HY[slot]} ${a.hy} ${a.icon}", style = MaterialTheme.typography.bodySmall) }
            ops.filter { it.third < -3 }.take(3).forEach { (a, slot, _) -> Text("👎 Չի սիրում ${com.dawoyan.roomik.core.SLOT_HY[slot]} ${a.hy} ${a.icon}", style = MaterialTheme.typography.bodySmall) }
            if (LocalBrain.ready(context)) Text("🧠 Իր ուղեղը՝ ${Brain.name(context)} ✓ աշխատում է", style = MaterialTheme.typography.titleSmall)
            else Text("🤖 Gemini Nano: " + when (aiCode) {
                null -> "ստուգվում է…"
                FeatureStatus.AVAILABLE -> "աշխատում է ✓"
                FeatureStatus.DOWNLOADABLE -> "կարելի է ներբեռնել"
                FeatureStatus.DOWNLOADING -> "ներբեռնվում է…"
                FeatureStatus.UNAVAILABLE -> "այս հեռախոսը չի աջակցում (${android.os.Build.MODEL})"
                else -> "սխալ, տես Diagnostics"
            }, style = MaterialTheme.typography.labelMedium)
            if (aiCode != null) LocalBrainSetup()
            if (aiCode == FeatureStatus.DOWNLOADABLE || aiCode == FeatureStatus.DOWNLOADING) TextButton(enabled = !downloading, onClick = {
                downloading = true
                scope.launch { Artist.download(); aiCode = Artist.aiStatus(context); downloading = false }
            }) { Text(if (downloading) "Ներբեռնվում է…" else "⬇ Ներբեռնել Gemini Nano") }
            Text("🎨 Նկարներ", style = MaterialTheme.typography.titleSmall)
            if (pictures.isEmpty()) Text("Դեռ ոչինչ չի նկարել։", style = MaterialTheme.typography.bodySmall)
            else Row(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                pictures.take(12).forEach { d -> DrawingView(d, Modifier.size(72.dp).clickable { big = d }) }
            }
            TextButton(enabled = !drawing, onClick = {
                drawing = true
                scope.launch {
                    val d = runCatching { Artist.createNow(context) }.getOrNull()
                    pictures = Artist.drawings(context); thoughts = Artist.thoughts(context); drawing = false
                    if (d != null) big = d
                }
            }) { Text(if (drawing) "Նկարում է…" else "🎨 Խնդրել նկարել հիմա") }
            if (thoughts.isNotEmpty()) {
                Text("💭 Իր մտքերը", style = MaterialTheme.typography.titleSmall)
                thoughts.take(4).forEach { Text("«$it»", style = MaterialTheme.typography.bodySmall) }
            }
            if (mind.diary.isNotEmpty()) {
                Text("📔 Օրագիր", style = MaterialTheme.typography.titleSmall)
                mind.diary.takeLast(6).reversed().forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("Լավ") } })
}
