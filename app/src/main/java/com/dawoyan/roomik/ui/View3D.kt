package com.dawoyan.roomik.ui

import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.material.icons.filled.Search
import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import com.dawoyan.roomik.core.floorRange
import com.dawoyan.roomik.core.floor
import com.dawoyan.roomik.core.allFloors
import com.dawoyan.roomik.core.Act
import com.dawoyan.roomik.game.MindStore
import com.dawoyan.roomik.core.growing
import com.dawoyan.roomik.core.harvest
import com.dawoyan.roomik.core.crop
import com.dawoyan.roomik.core.groundFloor
import com.dawoyan.roomik.core.withFloor
import com.dawoyan.roomik.core.PlanOps
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import com.dawoyan.roomik.core.Geo
import com.dawoyan.roomik.core.Interior
import com.dawoyan.roomik.core.P
import com.dawoyan.roomik.core.Plan
import com.dawoyan.roomik.core.Rooms
import com.dawoyan.roomik.core.Fences
import com.dawoyan.roomik.core.elevation
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dawoyan.roomik.AppViewModel
import com.dawoyan.roomik.game.rememberRussianSpeech
import com.dawoyan.roomik.R
import com.dawoyan.roomik.core.Mesh
import com.dawoyan.roomik.core.ResidentNavigation
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun View3DScreen(vm: AppViewModel) {
    val root = vm.root ?: return
    val context = LocalContext.current
    val commandScope = rememberCoroutineScope()
    var residentFeedback by remember { mutableStateOf("") }
    var navigationJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // What is shown: the whole house (null), or one floor on its own. Walking inside is on that floor, or on the one
    // being edited when the whole house is shown.
    var shown by remember { mutableStateOf<Int?>(if (root.floors.isEmpty() && root.basements.isEmpty()) (if (vm.floor == com.dawoyan.roomik.core.SITE) root.groundFloor else vm.floor) else null) }
    val floorNo = (shown ?: vm.floor).let { if (it == com.dawoyan.roomik.core.SITE) root.groundFloor else it }
    val plan = root.floor(floorNo)
    /** What she and the pets walk on: on the ground floor the yard's fences block the way too (gates let them through). */
    val navPlan = remember(root, floorNo) { if (floorNo == root.groundFloor) plan.copy(fences = plan.fences + root.site?.fences.orEmpty()) else plan }
    val planFingerprint = remember(plan) { com.dawoyan.roomik.core.PlanJson.encode(plan).hashCode() }
    // with a roof the house is first seen whole; low walls take the roof off to look in
    var cutaway by remember { mutableStateOf(true) }
    val hidden = vm.hidden + setOf(com.dawoyan.roomik.core.Layer.ELECTRIC, com.dawoyan.roomik.core.Layer.WATER, com.dawoyan.roomik.core.Layer.HEATING, com.dawoyan.roomik.core.Layer.SEWER, com.dawoyan.roomik.core.Layer.NETWORK) + if (cutaway) setOf(com.dawoyan.roomik.core.Layer.ROOF) else emptySet()
    var ghost by remember { mutableStateOf(false) }
    fun meshFor(h: Set<com.dawoyan.roomik.core.Layer>, step: Int = 0) = shown?.let { Mesh.build(root, it, it, hidden = h, residentFloor = floorNo, residentStep = step) } ?: Mesh.build(root, root.floors.size, hidden = h, residentFloor = floorNo, residentStep = step)
    val statePrefs = remember { context.getSharedPreferences("resident_session", Context.MODE_PRIVATE) }
    val stateKey = "${root.id}_$floorNo"
    var sceneError by remember(root, shown) { mutableStateOf(false) }
    val rendererState by produceState<PlanRenderer?>(null, root, shown) {
        value = null
        try {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                val mesh = meshFor(hidden)
                val topShown = shown ?: root.floors.size
                PlanRenderer(mesh, plan, root.elevation(floorNo) / 1000f, root.elevation(topShown) / 1000f).also {
                    it.cutaway = cutaway; it.ghost = ghost; it.south = root.south
                    it.restoreSession(statePrefs.getString(stateKey, null), planFingerprint)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { android.util.Log.e("MariamLand", "3D scene failed", e); com.dawoyan.roomik.Diagnostics.record(context, "scene_failed " + e.stackTraceToString().take(5000)); sceneError = true }
    }
    val renderer = rendererState
    if (renderer == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (sceneError) "Не удалось открыть 3D. Дом сохранён." else "Загружаем дом…")
                TextButton(onClick = { vm.back() }) { Text("Открыть 2D") }
            }
        }
        return
    }
    var xray by remember { mutableStateOf(false) }
    var lensAt by remember { mutableStateOf<Offset?>(null) }
    val lensR = with(LocalDensity.current) { 95.dp.toPx() }
    var inside by remember { mutableStateOf(false) }
    var sun by remember { mutableFloatStateOf(0.45f) }
    // the season: the sun's declination (winter, spring/autumn, summer)
    var season by remember { mutableStateOf(0.0) }
    // photos of each side of the plot (north, east, south, west), stood round it in 3D
    var photosOpen by remember { mutableStateOf(false) }
    var photoTick by remember { mutableStateOf(0) }
    var photosReady by remember { mutableStateOf(0) }
    LaunchedEffect(renderer, photoTick) {
        val bms = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Array(4) { i -> SidePhotos.bitmap(context, root.id, i) } }
        renderer.photos = bms; renderer.photosChanged = true; photosReady++
    }
    var lightsOn by remember { mutableStateOf(true) }
    var localWeather by remember { mutableStateOf<LocalWeather?>(null) }
    var controlsExpanded by remember { mutableStateOf(false) }
    val applyWeather: (LocalWeather) -> Unit = { w ->
        localWeather = w; renderer.weatherSnow = w.snow
        renderer.weatherNight = !w.day; renderer.weatherCloudy = w.code >= 3
        renderer.sun = if (w.day) 0.45f else 0f
    }
    var followResident by remember { mutableStateOf(false) }
    var fadeToken by remember { mutableStateOf(0) }
    // Each switch controls only the lamps linked to it in the electrical plan.  Values survive recomposition while this view is open.
    val switchOn = remember(plan) { mutableStateMapOf<Int, Boolean>().apply { plan.points.filter { it.kind == com.dawoyan.roomik.core.PointKind.SWITCH }.forEach { put(it.id, true) } } }
    // with a roof the house is first seen whole; low walls take the roof off to look in

    var movingItem by remember(renderer) { mutableStateOf<com.dawoyan.roomik.core.Item?>(null) }
    var pendingMove by remember(renderer) { mutableStateOf<Pair<Int, P>?>(null) }
    var pendingYard by remember { mutableStateOf<Int?>(null) }
    var petDialog by remember { mutableStateOf<String?>(null) }
    val companionPrefs = remember { context.getSharedPreferences("mariam_companion", Context.MODE_PRIVATE) }
    var soundEnabled by remember { mutableStateOf(companionPrefs.getBoolean("sound_enabled", true)) }
    val speak = rememberRussianSpeech(context)
    var hasDog by remember { mutableStateOf(companionPrefs.getBoolean("dog", false)) }
    var dogHungry by remember { mutableStateOf(false) }
    var isDancing by remember(renderer) { mutableStateOf(false) }
    var dogFeedingActive by remember(renderer) { mutableStateOf(false) }
    var dogEatingVisible by remember(renderer) { mutableStateOf(false) }
    LaunchedEffect(renderer) {
        while (true) {
            dogFeedingActive = renderer.currentAction == "feed_dog"
            dogEatingVisible = renderer.dogEating
            kotlinx.coroutines.delay(150)
        }
    }
    LaunchedEffect(renderer) { while (true) { isDancing = renderer.performingDance; kotlinx.coroutines.delay(250) } }
    fun saveResident() {
        renderer.saveSession(planFingerprint)?.let { statePrefs.edit().putString(stateKey, it).apply() }
    }
    LaunchedEffect(renderer) { while (true) { kotlinx.coroutines.delay(1000); saveResident() } }
    DisposableEffect(renderer) { onDispose { saveResident() } }
    LaunchedEffect(renderer) {
        while (true) {
            dogHungry = companionPrefs.getBoolean("dog", false) && System.currentTimeMillis() - companionPrefs.getLong("dog_fed", System.currentTimeMillis()) >= 12 * 3600000L
            renderer.dogHungry = dogHungry
            kotlinx.coroutines.delay(5000)
        }
    }
    LaunchedEffect(residentFeedback, soundEnabled) {
        if (soundEnabled) {
            val russian = when (residentFeedback) {
                "Գնում եմ փոշեկուլով մաքրելու։", "Գնում եմ մաքրելու։" -> "Я иду убираться."
                "Գնում եմ ուտելու։" -> "Я иду есть."
                "Գնում եմ լվացվելու։" -> "Я иду умываться."
                "Գնում եմ հագուստս փոխելու։" -> "Я иду переодеться."
                "Գնում եմ հանգստանալու։", "Գնում եմ քնելու։" -> "Я иду отдыхать."
                "Ես մաքրեցի այս հարկը։" -> "Я убрала этот этаж."
                "Տեղափոխում եմ կահույքը։" -> "Я переставляю мебель."
                "Տեղափոխեցի կահույքը։" -> "Я переставила мебель."
                "Ես կերա։" -> "Я поела."
                "Ես լվացվեցի։" -> "Я умылась."
                "Ես փոխեցի հագուստս։" -> "Я переоделась."
                "Ես հանգստացա։" -> "Я отдохнула."
                "Ուրախ եմ, երաժշտություն միացնեմ ու պարեմ։" -> "У меня хорошее настроение, я потанцую."
                "Ես պարեցի։" -> "Как здорово потанцевать!"
                "Գնում եմ կերակրելու շանը։" -> "Я иду кормить собаку."
                "Կերակրեցի շանը։" -> "Я покормила собаку."
                else -> null
            }
            if (russian != null) speak(russian)
        }
    }
    LaunchedEffect(dogHungry, soundEnabled, renderer.showDog) {
        while (true) {
            kotlinx.coroutines.delay(if (dogHungry) 45000 else 180000)
            if (soundEnabled && renderer.showDog) android.media.MediaPlayer.create(context, R.raw.dog_bark)?.apply { setOnCompletionListener { it.release() }; start() }
        }
    }
    val view = remember(renderer) { PlanGlView(context, renderer) }
    fun feedPet(pet: String) {
        val dog = pet == "dog"
        if (!renderer.hasPetModel(pet)) {
            petDialog = null
            residentFeedback = "Շանը տեսնելու համար կառուցեք փակ սենյակ առաջին հարկում։"
            return
        }
        if (dog) {
            val door = ResidentNavigation.exteriorDoor(plan)
            val start = renderer.residentPosition
            if (door == null || start == null) {
                petDialog = null
                residentFeedback = "Շանը հասնելու համար տան արտաքին դուռ է պետք։"
                return
            }
            if (!hasDog) { hasDog = true; companionPrefs.edit().putBoolean("dog", true).apply() }
            renderer.showDog = true
            petDialog = null
            navigationJob?.cancel()
            navigationJob = commandScope.launch {
                residentFeedback = "Գնում եմ կերակրելու շանը։"
                val destination = door.first
                val path = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    ResidentNavigation.route(navPlan, start, destination)
                }
                if (path.isEmpty()) {
                    residentFeedback = "Չեմ կարող հասնել շանը։ Ստուգեք դուռն ու ճանապարհը։"
                } else {
                    inside = false; followResident = false; renderer.followResident = false
                    renderer.focusDog()
                    renderer.command(path, "feed_dog", door.first)
                }
            }
            return
        }
        renderer.feedingPet = 1
        val feedingDeadline = android.os.SystemClock.elapsedRealtime() + 8000
        renderer.feedingUntil = feedingDeadline
        petDialog = null
        residentFeedback = "Կատուն ուտում է։"
        commandScope.launch {
            kotlinx.coroutines.delay(8000)
            if (renderer.feedingPet == 1 && renderer.feedingUntil == feedingDeadline) {
                companionPrefs.edit().putLong("cat_fed", System.currentTimeMillis()).apply()
                residentFeedback = "Կատուն կերավ։"
            }
        }
    }
    LaunchedEffect(renderer, floorNo) {
        if (floorNo == root.groundFloor && companionPrefs.getBoolean("pending_feed_dog", false)) {
            companionPrefs.edit().remove("pending_feed_dog").apply()
            kotlinx.coroutines.delay(500)
            feedPet("dog")
        }
    }
    LaunchedEffect(renderer) {
        val lines = listOf("☕ Բարև՛, ինչպե՞ս ես։", "☕ Լավ եմ, շատ ուրախ եմ քեզ տեսնել։", "☕ Ի՞նչ նորություն կա։", "☕ Հաճելի է միասին զրուցել։ 💕")
        while (true) {
            if (renderer.currentAction == "coffee") {
                for (line in lines) {
                    if (renderer.currentAction != "coffee") break
                    residentFeedback = line
                    kotlinx.coroutines.delay(4000)
                }
            } else kotlinx.coroutines.delay(500)
        }
    }
    fun startDance() {
        if (companionPrefs.getInt("happiness", 50) < 55) {
            residentFeedback = "Հիմա պարելու տրամադրություն չունեմ։"
            return
        }
        if (renderer.busy || navigationJob?.isActive == true) {
            residentFeedback = "Նախ կավարտեմ գործս։"
            return
        }
        val start = renderer.residentPosition ?: return
        navigationJob = commandScope.launch {
            val path = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                val rooms = Rooms.detect(plan).filter { it.info?.type?.name !in setOf("YARD", "BALCONY", "GARAGE") }
                if (rooms.any { Geo.inside(start, it.polygon) }) listOf(start)
                else rooms.sortedBy { (it.anchor - start).len }.firstNotNullOfOrNull { room ->
                    ResidentNavigation.route(navPlan, start, room.anchor).takeIf { it.isNotEmpty() }
                }
            }
            if (path.isNullOrEmpty()) residentFeedback = "Պարելու համար հասանելի սենյակ է պետք։"
            else if (!renderer.busy) {
                companionPrefs.edit().putLong("routine_dance", System.currentTimeMillis()).apply()
                renderer.command(path, "dance", null)
                residentFeedback = "Ուրախ եմ, երաժշտություն միացնեմ ու պարեմ։"
            }
        }
    }
    fun startCoffee() {
        if (renderer.busy || navigationJob?.isActive == true) {
            residentFeedback = "Նախ կավարտեմ գործս։"
            return
        }
        val start = renderer.residentPosition ?: return
        navigationJob = commandScope.launch {
            val seat = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                plan.items.filter { it.kind in setOf("chair", "armchair", "sofa") }
                    .sortedBy { (P(it.x.toDouble(), it.y.toDouble()) - start).len }
                    .firstNotNullOfOrNull { item ->
                        val at = P(item.x.toDouble(), item.y.toDouble())
                        ResidentNavigation.route(navPlan, start, at).takeIf { it.isNotEmpty() }?.let { at to it }
                    }
            }
            if (seat == null) residentFeedback = "Սուրճ խմելու համար հասանելի աթոռ է պետք։"
            else if (!renderer.busy) {
                renderer.command(seat.second, "coffee", seat.first)
                residentFeedback = "Ընկերուհիս գալիս է սուրճ խմելու ☕"
            }
        }
    }
    fun startCleaning() {
        navigationJob?.cancel()
        pendingMove = null
        movingItem = null
        navigationJob = commandScope.launch {
            val start = renderer.residentPosition
            val vacuums = plan.items.filter { it.kind == "vacuum" || it.kind == "robot_vacuum" }
            if (start == null || vacuums.isEmpty()) {
                residentFeedback = if (vacuums.isEmpty()) "Այս հարկում փոշեկուլ չկա։" else "Այս հարկում բնակիչ չկա։"
                return@launch
            }
            residentFeedback = "Փնտրում եմ ճանապարհը դեպի փոշեկուլ…"
            val route = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                vacuums.firstNotNullOfOrNull { item ->
                    val at = P(item.x.toDouble(), item.y.toDouble())
                    ResidentNavigation.cleaningRoute(navPlan, start, at).takeIf { it.size > 1 }?.let { it to at }
                }
            }
            if (route == null) residentFeedback = "Չեմ կարող հասնել փոշեկուլին։ Ստուգեք դռներն ու կահույքը։"
            else { companionPrefs.edit().putLong("routine_vacuum", System.currentTimeMillis()).apply(); renderer.command(route.first, "vacuum", route.second); residentFeedback = "Գնում եմ փոշեկուլով մաքրելու։" }
        }
    }
    DisposableEffect(renderer) {
        renderer.onActionComplete = complete@{ action ->
            val prefs = context.getSharedPreferences("mariam_companion", Context.MODE_PRIVATE)
            if (action == "arrange") {
                val move = pendingMove
                pendingMove = null
                val currentRoot = vm.root
                if (move != null && currentRoot != null) {
                    val currentPlan = currentRoot.floor(floorNo)
                    val item = currentPlan.items.firstOrNull { it.id == move.first }
                    if (item != null) {
                        val updated = PlanOps.updateItem(currentPlan, item.copy(x = move.second.x.toInt(), y = move.second.y.toInt()))
                        vm.commitHouse(currentRoot.withFloor(floorNo, updated))
                    }
                }
                residentFeedback = "Տեղափոխեցի կահույքը։"
                return@complete
            }
            val doneAt = System.currentTimeMillis()
            Act.of(action)?.let { act ->
                val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
                MindStore.save(prefs, MindStore.load(prefs, doneAt).decayed(doneAt).after(act, hour, doneAt, java.util.Random()).first)
            }
            if (action == "feed_dog") {
                prefs.edit().putLong("dog_fed", doneAt).putString("last_action", action).putLong("last_action_time", doneAt).apply()
                renderer.dogHungry = false
                dogHungry = false
                residentFeedback = "Կերակրեցի շանը։"
                return@complete
            }
            if (action == "water" || action == "harvest") {
                val id = pendingYard; pendingYard = null
                val thing = root.allFloors.flatMap { it.models }.firstOrNull { it.id == id }
                if (thing != null) {
                    val e = prefs.edit()
                    if (action == "water") { e.putLong("tree_${root.id}_${thing.id}", doneAt); residentFeedback = "Ջրեցի ${if (thing.yard?.kind == com.dawoyan.roomik.core.YardKind.VEGETABLE_GARDEN) "բանջարանոցը" else "ծառը"}։" }
                    else {
                        e.putLong("harvest_${root.id}_${thing.id}", doneAt)
                        if (thing.yard?.kind == com.dawoyan.roomik.core.YardKind.APPLE_TREE) { e.putInt("pantry_apples", prefs.getInt("pantry_apples", 0) + 6); residentFeedback = "Բերեցի 6 խնձոր տուն 🍎" }
                        else thing.yard?.kind?.crop?.let { c ->
                            e.putInt("pantry_veg", prefs.getInt("pantry_veg", 0) + c.yield).putInt("pantry_${c.name}", prefs.getInt("pantry_${c.name}", 0) + c.yield)
                            residentFeedback = "Բերեցի ${c.yield} ${c.hy} տուն ${c.icon}"
                        } ?: run { e.putInt("pantry_veg", prefs.getInt("pantry_veg", 0) + 5); residentFeedback = "Բերեցի 5 բանջարեղեն տուն 🥕🍅" }
                    }
                    e.putString("last_action", action).putLong("last_action_time", doneAt).apply()
                }
                return@complete
            }
            if (action == "cook") {
                val veg = prefs.getInt("pantry_veg", 0); val apples = prefs.getInt("pantry_apples", 0)
                val e = prefs.edit().putLong("routine_eat", doneAt).putLong("routine_cook", doneAt)
                    .putString("last_action", action).putLong("last_action_time", doneAt)
                    .putInt("happiness", (prefs.getInt("happiness", 50) + 4).coerceAtMost(100))
                residentFeedback = when {
                    veg >= 2 -> {
                        e.putInt("pantry_veg", veg - 2)
                        // name what went into it, from what is at home
                        val used = com.dawoyan.roomik.core.Crop.entries.filter { prefs.getInt("pantry_${it.name}", 0) > 0 }.shuffled().take(2)
                        used.forEach { c -> e.putInt("pantry_${c.name}", prefs.getInt("pantry_${c.name}", 0) - 1) }
                        if (used.isEmpty()) "Պատրաստեցի աղցան մեր բանջարանոցից ու կերա 🥗"
                        else "Պատրաստեցի ${used.joinToString(" ու ") { it.hy }}ով ճաշ մեր այգուց ու կերա ${used.joinToString("") { it.icon }}"
                    }
                    apples >= 2 -> { e.putInt("pantry_apples", apples - 2); "Կերա մեր այգու խնձորները 🍎" }
                    else -> "Պատրաստեցի ուտելիք ու կերա։"
                }
                e.apply()
                return@complete
            }
            prefs.edit().putLong("routine_$action", System.currentTimeMillis())
                .putString("last_action", action).putLong("last_action_time", System.currentTimeMillis()).apply()
            if (action == "coffee" || action == "dance") {
                prefs.edit().putInt("friendship", (prefs.getInt("friendship", 0) + 1).coerceAtMost(100))
                    .putLong("last_visit", doneAt).apply()
            }
            if (action == "change") renderer.outfit = (renderer.outfit + 1) % 3
            if (action == "vacuum") {
                context.getSharedPreferences("mariam_companion", Context.MODE_PRIVATE).edit().putLong("cleaned", System.currentTimeMillis()).apply()
                residentFeedback = "Ես մաքրեցի այս հարկը։"
            } else if (action == "sleep") residentFeedback = "Ես հանգստացա։"
            else if (action == "eat") residentFeedback = "Ես կերա։"
            else if (action == "wash") residentFeedback = "Ես լվացվեցի։"
            else if (action == "change") residentFeedback = "Ես փոխեցի հագուստս։"
            else if (action == "dance") residentFeedback = "Ընկերներիս հետ պարեցինք ու մտերմացանք։ 💕"
            else if (action == "coffee") residentFeedback = "Սուրճ խմեցինք, զրուցեցինք ու ավելի մտերմացանք։ ☕💕"
            else if (action == "rest") residentFeedback = "Մի քիչ հանգստացա բազմոցին։"
            else if (action == "laundry") residentFeedback = "Լվացքը պատրաստ է 🧺"
            else if (action == "dishes") residentFeedback = "Ամանները լվացի 🍽"
            else if (action == "tv") residentFeedback = "Հետաքրքիր հաղորդում էր։"
            else if (action == "stroll") residentFeedback = "Լավ զբոսանք էր բակում։"
            else if (action == "swing") residentFeedback = "Ճոճվեցի, ուրախ էր։"
            else residentFeedback = "Ես այստեղ եմ։"
        }
        onDispose { renderer.onActionComplete = null }
    }
    // She asks the player before some things: a trip, buying a car, planting a new bed.
    class Ask(val text: String, val choices: List<Pair<String, () -> Unit>>)
    var ask by remember { mutableStateOf<Ask?>(null) }
    ask?.let { a ->
        AlertDialog(onDismissRequest = {}, title = { Text("💬 " + (companionPrefs.getString("name", "")?.ifBlank { null } ?: "Մարյամ")) }, text = { Text(a.text) },
            confirmButton = { Row { a.choices.forEach { (label, act) -> TextButton(onClick = { ask = null; act() }) { Text(label) } } } })
    }
    val door = remember(plan) { ResidentNavigation.exteriorDoor(plan) }
    /** The way out of the yard: the middle of the gate nearest the door and the direction away from the house, or straight out from the door. */
    val wayOut = remember(navPlan, door) {
        val d = door ?: return@remember null
        val corners = Rooms.detect(plan).flatMap { it.polygon }
        val mid = if (corners.isEmpty()) d.first else P(corners.map { it.x }.average(), corners.map { it.y }.average())
        val gates = navPlan.fences.flatMap { f ->
            val pts = f.points.map { P(it.x.toDouble(), it.y.toDouble()) }
            Fences.openings(f).map { (a, b) -> Fences.at(pts, (a + b) / 2).first }
        }
        val gate = gates.minByOrNull { (it - d.first).len }
        if (gate != null) gate to (gate - mid).norm() else (d.first + d.second * 8000.0) to d.second
    }
    var tripBusy by remember { mutableStateOf(false) }
    /** A trip to the gym or the supermarket: to the car (or out of the gate on foot), away a while, back home. */
    fun trip(act: Act, onFoot: Boolean) {
        val (gate, out) = wayOut ?: return
        val start = renderer.residentPosition ?: return
        val car = renderer.cars.minByOrNull { (it.at - start).len }
        if (tripBusy) return
        tripBusy = true
        navigationJob?.cancel()
        navigationJob = commandScope.launch {
            val dest = if (act == Act.GYM) "Спортзал" else "Магазин"
            val home = door?.let { it.first - it.second * 1500.0 } ?: start
            try {
                suspend fun walkTo(p: P): Boolean {
                    val path = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { ResidentNavigation.route(navPlan, renderer.residentPosition ?: start, p) }
                    if (path.isEmpty()) return false
                    renderer.command(path, "walk", null)
                    kotlinx.coroutines.delay(400); while (renderer.busy) kotlinx.coroutines.delay(300)
                    return true
                }
                val drivePath = if (car != null && !onFoot) listOf(car.at, gate, gate + out * 25000.0) else emptyList()
                if (car != null && !onFoot) {
                    residentFeedback = "Նստում եմ մեքենան ու ${act.going}։ 🚗"
                    if (!walkTo(car.at)) { residentFeedback = "Չեմ կարող հասնել մեքենային։"; return@launch }
                    renderer.residentAway = true
                    renderer.driveCar(car.id, drivePath, 5.0)
                    kotlinx.coroutines.delay((renderer.driveSeconds(drivePath, 5.0) * 1000).toLong())
                    renderer.carsAway = renderer.carsAway + car.id
                } else {
                    residentFeedback = "Ոտքով ${act.going}։ 🚶"
                    if (!walkTo(gate + out * 1500.0)) { residentFeedback = "Չեմ գտնում ճանապարհը դեպի դարպաս։"; return@launch }
                    renderer.residentAway = true
                }
                companionPrefs.edit().putString("place", dest).apply()
                residentFeedback = if (act == Act.GYM) "Մարզասրահում եմ 🏋️" else "Սուպերմարկետում եմ 🛒"
                kotlinx.coroutines.delay(45_000L + java.util.Random().nextInt(45_000))
                // back
                if (car != null && !onFoot) {
                    renderer.carsAway = renderer.carsAway - car.id
                    val back = drivePath.reversed()
                    renderer.driveCar(car.id, back, 5.0)
                    kotlinx.coroutines.delay((renderer.driveSeconds(back, 5.0) * 1000).toLong() + 300)
                    renderer.command(listOf(car.at + out.left() * 1400.0), "walk", null)
                } else renderer.command(listOf(gate + out * 1500.0), "walk", null)
                renderer.residentAway = false
                kotlinx.coroutines.delay(500)
                walkTo(home)
                val now = System.currentTimeMillis()
                val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
                MindStore.save(companionPrefs, MindStore.load(companionPrefs, now).decayed(now).after(act, hour, now, java.util.Random()).first)
                val e = companionPrefs.edit().putString("place", "Дома").putString("last_action", act.id).putLong("last_action_time", now)
                if (act == Act.SHOP) { e.putInt("pantry_veg", companionPrefs.getInt("pantry_veg", 0) + 6); residentFeedback = "Վերադարձա սուպերմարկետից, մթերք բերեցի 🛒" }
                else residentFeedback = "Վերադարձա մարզասրահից 💪"
                e.apply()
            } finally {
                renderer.residentAway = false
                if (companionPrefs.getString("place", "Дома") != "Дома") companionPrefs.edit().putString("place", "Дома").apply()
                tripBusy = false
            }
        }
    }
    /** She wants to go: sometimes she asks first; without a car she asks to buy one. */
    fun wantTrip(act: Act) {
        if (tripBusy || wayOut == null) return
        val where = if (act == Act.GYM) "մարզասրահ 🏋️" else "սուպերմարկետ 🛒"
        if (renderer.cars.isEmpty()) {
            ask = Ask("Ուզում եմ գնալ $where, բայց մեքենա չունենք։ Գնե՞նք մեքենա 🚗", listOf(
                "🚗 Գնել" to {
                    val d = door
                    if (d != null) {
                        val at = d.first + d.second * 4500.0 + d.second.left() * 2600.0
                        val site = root.floor(com.dawoyan.roomik.core.SITE)
                        vm.commitHouse(root.withFloor(com.dawoyan.roomik.core.SITE, PlanOps.addItem(site, "car", at.x.toInt(), at.y.toInt())))
                        residentFeedback = "Շնորհակալություն, մեքենա ունենք 🚗"
                    }
                },
                "🚶 Ոտքով" to { trip(act, onFoot = true) },
                "Ոչ" to { residentFeedback = "Լավ, կմնամ տանը։" }))
        } else if (java.util.Random().nextDouble() < 0.5) {
            ask = Ask("Կարո՞ղ եմ մեքենայով գնալ $where", listOf("✓ Այո" to { trip(act, onFoot = false) }, "Ոչ" to { residentFeedback = "Լավ, կմնամ տանը։" }))
        } else trip(act, onFoot = false)
    }
    // Now and then she offers to plant something new in the yard.
    LaunchedEffect(renderer, root) {
        val rnd = java.util.Random()
        while (true) {
            kotlinx.coroutines.delay(6 * 60_000L)
            if (ask != null || tripBusy || floorNo != root.groundFloor || door == null) continue
            val models = root.allFloors.flatMap { it.models }
            val beds = models.filter { it.yard?.kind?.crop != null }
            if (beds.size >= 8 || rnd.nextDouble() > 0.4) continue
            val crop = com.dawoyan.roomik.core.Crop.entries.filter { c -> beds.none { it.yard?.kind == c.kind } }.randomOrNull() ?: com.dawoyan.roomik.core.Crop.entries.random()
            ask = Ask("Կարո՞ղ եմ բակում ${crop.hy} տնկել ${crop.icon}", listOf("✓ Այո" to {
                val site = root.floor(com.dawoyan.roomik.core.SITE)
                val last = models.filter { it.yard?.kind?.growing == true && it.yard?.kind != com.dawoyan.roomik.core.YardKind.TREE }.lastOrNull()
                val at = last?.let { P(it.x + 2800.0, it.y.toDouble()) } ?: (door.first + door.second * 4000.0 - door.second.left() * 4000.0)
                val spec = com.dawoyan.roomik.core.Yard.default(crop.kind)
                val (after, id) = PlanOps.putModel(site, crop.hy.replaceFirstChar { it.uppercase() }, com.dawoyan.roomik.core.Yard.parts(spec, true), at)
                vm.commitHouse(root.withFloor(com.dawoyan.roomik.core.SITE, after.copy(models = after.models.map { if (it.id == id) it.copy(yard = spec) else it })))
                residentFeedback = "Տնկեցի ${crop.hy} ${crop.icon}։ Կջրեմ ու բերքը կհավաքեմ։"
            }, "Ոչ" to { residentFeedback = "Լավ, մեկ այլ անգամ։" }))
        }
    }
    // Her own mind chooses what to do: her needs, what she has learned she likes and when, and how far it is.
    LaunchedEffect(renderer, plan) {
        val prefs = companionPrefs
        val rnd = java.util.Random()
        kotlinx.coroutines.delay(6000)
        while (true) {
            if (prefs.getString("place", "Дома") == "Дома" && !renderer.busy && navigationJob?.isActive != true) {
                val now = System.currentTimeMillis()
                val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
                val mind = MindStore.load(prefs, now).decayed(now)
                MindStore.save(prefs, mind)
                val start = renderer.residentPosition
                if (start != null) {
                    if (now - prefs.getLong("last_visit", 0L) > 45 * 60000L && rnd.nextInt(4) == 0) {
                        startCoffee()
                        kotlinx.coroutines.delay(20000)
                        continue
                    }
                    val ground = floorNo == root.groundFloor
                    fun near(kinds: Set<String>) = plan.items.filter { it.kind in kinds }.map { P(it.x.toDouble(), it.y.toDouble()) }.sortedBy { (it - start).len }
                    val models = if (ground) root.allFloors.flatMap { it.models } else emptyList()
                    val yardAt = HashMap<P, Int>()
                    fun spots(list: List<com.dawoyan.roomik.core.Model3D>) = list.map { m -> P(m.x.toDouble(), m.y.toDouble()).also { yardAt[it] = m.id } }.sortedBy { (it - start).len }
                    val kitchen = near(setOf("stove")).firstOrNull() ?: near(setOf("fridge")).firstOrNull()
                    val targets = LinkedHashMap<Act, List<P>>()
                    targets[Act.EAT] = near(setOf("chair", "armchair", "sofa"))
                    if (prefs.getInt("pantry_veg", 0) + prefs.getInt("pantry_apples", 0) >= 2) targets[Act.COOK] = near(setOf("stove"))
                    targets[Act.SLEEP] = near(setOf("bed", "bed1"))
                    targets[Act.WASH] = near(setOf("bath", "sink"))
                    targets[Act.CHANGE] = near(setOf("wardrobe"))
                    targets[Act.VACUUM] = near(setOf("vacuum", "robot_vacuum"))
                    targets[Act.REST] = near(setOf("sofa", "armchair"))
                    targets[Act.TV] = near(setOf("tv"))
                    targets[Act.LAUNDRY] = near(setOf("washer"))
                    targets[Act.DISHES] = near(setOf("sink"))
                    targets[Act.WATER] = spots(models.filter { it.yard?.kind?.growing == true && now - prefs.getLong("tree_${root.id}_${it.id}", 0L) >= 20 * 60000L })
                    if (kitchen != null) targets[Act.HARVEST] = spots(models.filter { it.yard?.kind?.harvest == true && now - prefs.getLong("harvest_${root.id}_${it.id}", 0L) >= 30 * 60000L })
                    targets[Act.SWING] = spots(models.filter { it.yard?.kind == com.dawoyan.roomik.core.YardKind.SWING })
                    if (ground) ResidentNavigation.exteriorDoor(plan)?.let { (door, out) ->
                        val side = out.left() * ((rnd.nextDouble() - 0.5) * 4000)
                        targets[Act.STROLL] = listOf(door + out * (1500.0 + rnd.nextDouble() * 2500) + side)
                    }
                    val options = targets.filterValues { it.isNotEmpty() }.mapValues { (_, l) -> (l.first() - start).len / 1000 }.toMutableMap()
                    if (mind.mood >= 55) options[Act.DANCE] = 0.0
                    if (ground && dogHungry) options[Act.FEED_DOG] = 5.0
                    if (ground && wayOut != null && !tripBusy && ask == null) { options[Act.GYM] = 20.0; options[Act.SHOP] = 20.0 }
                    repeat(3) attempt@{
                        val act = mind.choose(options, hour, rnd) ?: return@attempt
                        if (act == Act.DANCE) { startDance(); residentFeedback = mind.thoughtFor(act, hour); options.clear(); return@attempt }
                        if (act == Act.FEED_DOG) { feedPet("dog"); options.clear(); return@attempt }
                        if (act == Act.GYM || act == Act.SHOP) { wantTrip(act); options.clear(); return@attempt }
                        val found = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                            targets[act].orEmpty().take(4).firstNotNullOfOrNull { t ->
                                val path = when (act) {
                                    Act.VACUUM -> ResidentNavigation.cleaningRoute(navPlan, start, t)
                                    Act.HARVEST -> ResidentNavigation.route(navPlan, start, t).takeIf { it.isNotEmpty() }?.let { out ->
                                        ResidentNavigation.route(navPlan, out.last(), kitchen!!).takeIf { it.isNotEmpty() }?.let { out + it.drop(1) } } ?: emptyList()
                                    else -> ResidentNavigation.route(navPlan, start, t)
                                }
                                path.takeIf { it.isNotEmpty() }?.let { t to it }
                            }
                        }
                        if (found == null) { options.remove(act); return@attempt }
                        if (renderer.busy || navigationJob?.isActive == true) { options.clear(); return@attempt }
                        pendingYard = yardAt[found.first]
                        if (act == Act.VACUUM) prefs.edit().putLong("routine_vacuum", now).apply()
                        renderer.command(found.second, act.id, if (act == Act.HARVEST) kitchen else found.first)
                        val thought = mind.thoughtFor(act, hour)
                        MindStore.save(prefs, mind.copy(thought = thought))
                        residentFeedback = thought
                        options.clear()
                    }
                }
            }
            kotlinx.coroutines.delay(5000)
        }
    }
    // The cat's own day: long naps beside the sofa or bed, hunting mice, wandering, now and then coming to her.
    DisposableEffect(renderer) {
        renderer.onCatCaught = { residentFeedback = "🐈 Կատուն մուկ բռնեց։" }
        onDispose { renderer.onCatCaught = null }
    }
    LaunchedEffect(renderer, plan) {
        val rnd = java.util.Random()
        val rooms = Rooms.detect(plan).filter { it.info?.type?.name !in setOf("YARD", "BALCONY", "GARAGE") }
        fun inRoom(): P? {
            val room = rooms.randomOrNull() ?: return null
            val xs = room.polygon.map { it.x }; val ys = room.polygon.map { it.y }
            repeat(30) {
                val p = P(xs.min() + rnd.nextDouble() * (xs.max() - xs.min()), ys.min() + rnd.nextDouble() * (ys.max() - ys.min()))
                if (Geo.inside(p, room.polygon)) return p
            }
            return room.anchor
        }
        val beds = plan.items.filter { it.kind in setOf("sofa", "armchair", "bed", "bed1") }.map { P(it.x.toDouble(), it.y.toDouble()) }
        kotlinx.coroutines.delay(3000)
        while (true) {
            if (!renderer.showCat || rooms.isEmpty()) { kotlinx.coroutines.delay(3000); continue }
            val from = renderer.catPosition ?: renderer.residentPosition?.let { it + P(800.0, 0.0) }
            if (from == null) { kotlinx.coroutines.delay(2000); continue }
            val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
            val night = hour >= 22 || hour < 7
            val r = rnd.nextDouble()
            val her = renderer.residentPosition
            val mode = when {
                renderer.residentSleeping -> "sleep"
                night && r < 0.75 -> "sleep"
                r < 0.40 -> "sleep"
                r < 0.70 -> "hunt"
                r < 0.88 -> "wander"
                her != null -> "greet"
                else -> "wander"
            }
            val target = when (mode) {
                "sleep" -> (if (renderer.residentSleeping) beds.filter { b -> plan.items.any { it.kind.startsWith("bed") && P(it.x.toDouble(), it.y.toDouble()) == b } } else beds).randomOrNull() ?: inRoom()
                "greet" -> her
                else -> inRoom()
            }
            val path = if (target == null) emptyList() else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { ResidentNavigation.route(navPlan, from, target) }
            val speed = when (mode) { "hunt" -> 0.35; "greet" -> 0.9; else -> 0.5 }
            val walk = if (path.size > 1) path else listOf(from)
            renderer.catCommand(walk, if (path.size > 1 || mode != "hunt") mode else "sleep", speed)
            val travel = walk.zipWithNext { u, v -> (v - u).len }.sum() / 1000.0 / speed
            val dwell = when (mode) { "sleep" -> 40 + rnd.nextInt(80); "hunt" -> 4; "greet" -> 6; else -> 3 + rnd.nextInt(6) }
            kotlinx.coroutines.delay(((travel + dwell) * 1000).toLong())
        }
    }
    // The dog's own day in the yard: waiting by the door when hungry, naps by the house, running about inside the fence.
    LaunchedEffect(renderer, navPlan) {
        val rnd = java.util.Random()
        val door = ResidentNavigation.exteriorDoor(plan)
        // the yard: inside the outline of all the fences (when there are fences)
        val hull = run {
            val pts = navPlan.fences.flatMap { f -> f.points.map { P(it.x.toDouble(), it.y.toDouble()) } }.distinct().sortedWith(compareBy({ it.x }, { it.y }))
            if (pts.size < 3) null else {
                fun turn(o: P, a: P, b: P) = (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)
                val lower = ArrayList<P>(); for (p in pts) { while (lower.size >= 2 && turn(lower[lower.size - 2], lower.last(), p) <= 0) lower.removeAt(lower.lastIndex); lower += p }
                val upper = ArrayList<P>(); for (p in pts.reversed()) { while (upper.size >= 2 && turn(upper[upper.size - 2], upper.last(), p) <= 0) upper.removeAt(upper.lastIndex); upper += p }
                (lower.dropLast(1) + upper.dropLast(1)).takeIf { it.size >= 3 }
            }
        }
        fun inYard(p: P) = hull == null || Geo.inside(p, hull)
        val rooms = Rooms.detect(plan)
        kotlinx.coroutines.delay(2000)
        while (true) {
            if (!renderer.showDog || door == null) { kotlinx.coroutines.delay(3000); continue }
            val (doorAt0, out) = door
            val doorAt = if (inYard(doorAt0)) doorAt0 else (1..6).map { doorAt0 - out * (it * 500.0) }.firstOrNull { inYard(it) && rooms.none { r -> Geo.inside(it, r.polygon) } } ?: doorAt0
            val from = renderer.dogPosition ?: doorAt
            val hungryNow = renderer.dogHungry || renderer.currentAction == "feed_dog"
            val her = renderer.residentPosition?.takeIf { p -> rooms.none { Geo.inside(p, it.polygon) } }
            val r = rnd.nextDouble()
            val mode = when { hungryNow -> "wait"; r < 0.35 -> "sleep"; her != null && r < 0.55 -> "greet"; else -> "wander" }
            // somewhere in the yard all round the house, inside the fence
            fun yardSpot(): P? {
                val corners = rooms.flatMap { it.polygon }
                if (corners.isEmpty()) return null
                val x0 = corners.minOf { it.x }; val x1 = corners.maxOf { it.x }; val y0 = corners.minOf { it.y }; val y1 = corners.maxOf { it.y }
                repeat(40) {
                    val m = 800.0 + rnd.nextDouble() * 5000
                    val p = P(x0 - m + rnd.nextDouble() * (x1 - x0 + 2 * m), y0 - m + rnd.nextDouble() * (y1 - y0 + 2 * m))
                    if (rooms.none { Geo.inside(p, it.polygon) } && inYard(p)) return p
                }
                return null
            }
            val target = when (mode) {
                "wait" -> doorAt
                "sleep" -> doorAt + out.left() * (if (rnd.nextBoolean()) 1500.0 else -1500.0) + out * 400.0
                "greet" -> her
                else -> yardSpot()
            }
            val path = if (target == null) emptyList() else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { ResidentNavigation.route(navPlan, from, target) }
            val walk = if (path.size > 1) path else listOf(from)
            val speed = if (mode == "greet" || mode == "wait") 1.6 else if (rnd.nextDouble() < 0.4) 2.2 else 1.0
            renderer.dogCommand(walk, mode, speed)
            val travel = walk.zipWithNext { u, v -> (v - u).len }.sum() / 1000.0 / speed
            val dwell = when (mode) { "sleep" -> 30 + rnd.nextInt(60); "wait" -> 6; "greet" -> 5; else -> 2 + rnd.nextInt(5) }
            kotlinx.coroutines.delay(((travel + dwell) * 1000).toLong())
        }
    }
    // She turns on the lights of the room she walks into, turns them off behind her, and puts all out to sleep.
    LaunchedEffect(renderer, plan) {
        val rooms = Rooms.detect(plan)
        val lampsIn = rooms.map { room -> plan.points.filter { it.kind == com.dawoyan.roomik.core.PointKind.LAMP && Geo.inside(P(it.x.toDouble(), it.y.toDouble()), room.polygon) }.map { it.id }.toSet() }
        var last: Set<Int>? = null; var wasSleeping = false
        while (true) {
            val pos = renderer.residentPosition
            val sleeping = renderer.residentSleeping
            val lit = if (pos == null) null else if (sleeping) emptySet() else rooms.indexOfFirst { Geo.inside(pos, it.polygon) }.let { if (it < 0) emptySet() else lampsIn[it] }
            if (lit != last) {
                renderer.residentLamps = lit; last = lit
                fadeToken++; view.requestRender()
            }
            if (sleeping && !wasSleeping && lampsIn.any { it.isNotEmpty() }) residentFeedback = "Անջատեցի լույսերը։ Բարի գիշեր 🌙"
            wasSleeping = sleeping
            kotlinx.coroutines.delay(300)
        }
    }
    // This GL view normally renders on demand. Request the intervening frames so a switch change visibly fades.
    LaunchedEffect(fadeToken) { if (fadeToken > 0) repeat(36) { withFrameNanos { }; view.requestRender() } }
    LaunchedEffect(view, photosReady) { view.requestRender() }
    if (photosOpen) SidePhotosDialog(root.id, onChanged = { photoTick++ }) { photosOpen = false }
    // layers turned on or off: the same view gets the new mesh, so the camera stays
    LaunchedEffect(renderer, ghost) { renderer.ghost = ghost; view.requestRender() }
    var builtFor by remember(renderer) { mutableStateOf(hidden) }
    LaunchedEffect(renderer, hidden) {
        if (hidden == builtFor) return@LaunchedEffect
        val m = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { meshFor(hidden) }
        builtFor = hidden
        renderer.swap(m); view.requestRender()
    }
    LaunchedEffect(renderer, followResident) { renderer.followResident = followResident; if (followResident) renderer.startFollowing() }
    // Opened from a room ("View inside" in the editor, or from elektronik): start inside it.
    LaunchedEffect(renderer) {
        vm.insideAt?.let { at -> vm.insideAt = null; if (renderer.goInside(P(at.x / 1000, at.y / 1000))) { inside = true; view.requestRender() } }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, isDancing, soundEnabled) {
        val player = if (isDancing && soundEnabled && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
            android.media.MediaPlayer.create(context, R.raw.dance_tune)?.apply { isLooping = true; start() } else null
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) player?.pause()
            else if (event == Lifecycle.Event.ON_RESUME && isDancing && soundEnabled) player?.start()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); player?.release() }
    }
    LaunchedEffect(owner, view) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) { withFrameNanos { }; view.requestRender() }
        }
    }
    DisposableEffect(owner, view) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_PAUSE) { saveResident(); view.onPause() } else if (e == Lifecycle.Event.ON_RESUME) view.onResume()
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    SideEffect { renderer.showDog = hasDog; renderer.showCat = companionPrefs.getBoolean("cat", false) }
    petDialog?.let { pet ->
        val dog = pet == "dog"
        AlertDialog(onDismissRequest = { petDialog = null }, title = { Text(if (dog) "🐕 Շուն" else "🐈 Կատու") },
            text = { Text(if (dog && !hasDog) "Որդեգրեք շանը՝ նրան դրսում տեսնելու համար։" else if (System.currentTimeMillis() - companionPrefs.getLong("${pet}_fed", 0L) > 12 * 3600000L) "Սոված է։" else "Կուշտ է։") },
            confirmButton = { TextButton(onClick = { feedPet(pet) }) { Text(if (dog && !hasDog) "🐕 Որդեգրել և կերակրել" else "🍖 Կերակրել") } },
            dismissButton = { TextButton(onClick = { petDialog = null }) { Text("Փակել") } })
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { LayersButton(vm) },
                navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
                actions = {
                    SingleChoiceSegmentedButtonRow(Modifier.padding(end = 8.dp)) {
                        SegmentedButton(!inside, { inside = false; renderer.inside = false; view.requestRender() }, SegmentedButtonDefaults.itemShape(0, 2)) { Text(stringResource(R.string.outside)) }
                        SegmentedButton(inside, { inside = true; renderer.goInside(null); view.requestRender() }, SegmentedButtonDefaults.itemShape(1, 2)) { Text(stringResource(R.string.inside)) }
                    }
                    FilledTonalButton(onClick = { vm.back() }, modifier = Modifier.padding(end = 8.dp)) { Text(stringResource(R.string.view_2d)) } },
            )
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            androidx.compose.runtime.key(view) { AndroidView(factory = { view }, modifier = Modifier.fillMaxSize()) }
            if (localWeather?.rain == true || localWeather?.snow == true) WeatherParticles(localWeather!!)
            // Gestures sit on top: one finger turns the camera around the plan, two fingers move and zoom.
            // Gestures sit on top. Outside: one finger turns around the plan, two move and zoom, a tap on a room walks in.
            // Inside: one finger looks around, two fingers step, a tap on the floor walks there.
            Box(Modifier.fillMaxSize().pointerInput(renderer, xray) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    var moved = false
                    var multi = false
                    // with X-ray on, a drag that starts on the lens moves the lens
                    val lensDrag = xray && lensAt?.let { (down.position - it).getDistance() <= lensR * 1.15f } == true
                    while (true) {
                        val ev = awaitPointerEvent()
                        val pressed = ev.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        if (pressed.size == 1 && !multi) {
                            if ((pressed[0].position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                            if (moved && lensDrag) {
                                val c = pressed[0].position
                                lensAt = c
                                renderer.lens = floatArrayOf(c.x, size.height - c.y, lensR)
                            } else if (moved) {
                                val d = pressed[0].position - pressed[0].previousPosition
                                if (renderer.inside) renderer.look(d.x * 0.18f, d.y * 0.15f) else renderer.orbit(-d.x * 0.22f, d.y * 0.18f)
                            }
                        } else if (pressed.size >= 2) {
                            multi = true
                            val pan = ev.calculatePan()
                            // inside: two fingers step, and pinching widens or narrows the view (zoom out / in)
                            if (renderer.inside) { renderer.step(pan.y / size.height * 4f, -pan.x / size.height * 2f); renderer.zoomInside(ev.calculateZoom()) }
                            else { renderer.zoom(ev.calculateZoom()); renderer.pan(pan.x / size.height, pan.y / size.height) }
                        }
                        ev.changes.forEach { it.consume() }
                        view.requestRender()
                    }
                    if (!moved && !multi && lensDrag) {
                        // a tap on the lens does nothing more
                    } else if (!moved && !multi) {
                        val fx = down.position.x / size.width; val fy = down.position.y / size.height
                        val hit = renderer.floorAt(fx, fy)
                        if (hit != null) {
                            val target = P(hit.x * 1000.0, hit.y * 1000.0)
                            val item = plan.items.lastOrNull { item ->
                                listOf(.15f, .35f, .55f, .75f, .95f).any { fraction ->
                                    val atHeight = renderer.floorAt(fx, fy, (item.z + item.h * fraction) / 1000f)
                                    atHeight != null && Geo.inside(P(atHeight.x * 1000, atHeight.y * 1000), Interior.corners(item))
                                }
                            } ?: plan.items.lastOrNull { Geo.inside(target, Interior.corners(it)) }
                            val selected = movingItem
                            if (selected != null) {
                                val candidate = selected.copy(x = target.x.toInt(), y = target.y.toInt())
                                val polygon = Interior.corners(candidate)
                                val room = Rooms.detect(plan).firstOrNull { r -> polygon.all { Geo.inside(it, r.polygon) } }
                                val blocked = plan.items.any { it.id != selected.id && Interior.overlaps(polygon, Interior.corners(it)) }
                                if (room == null || blocked) residentFeedback = "Ընտրեք ազատ տեղ սենյակի ներսում։"
                                else {
                                    navigationJob?.cancel()
                                    navigationJob = commandScope.launch {
                                        val start = renderer.residentPosition
                                        val paths = if (start == null) null else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                                            val first = ResidentNavigation.route(navPlan, start, P(selected.x.toDouble(), selected.y.toDouble()))
                                            val second = if (first.isEmpty()) emptyList() else ResidentNavigation.route(navPlan, first.last(), target)
                                            if (first.isEmpty() || second.isEmpty()) null else first + second.drop(1)
                                        }
                                        if (paths == null || paths.size < 2) residentFeedback = "Չեմ կարող կահույքը տեղափոխել այնտեղ։"
                                        else { pendingMove = selected.id to target; movingItem = null; renderer.command(paths, "arrange", target); residentFeedback = "Տեղափոխում եմ կահույքը։" }
                                    }
                                }
                            } else if (item?.kind in setOf("chair", "armchair", "vacuum", "robot_vacuum") && item?.kind !in setOf("vacuum", "robot_vacuum")) {
                                movingItem = item
                                residentFeedback = "Սեղմեք հատակին՝ աթոռը տեղափոխելու համար։"
                            } else if (item?.kind in setOf("vacuum", "robot_vacuum")) {
                                startCleaning()
                            } else {
                            val action = when (item?.kind) { "bed", "bed1" -> "sleep"; "vacuum", "robot_vacuum" -> "vacuum"; else -> "walk" }
                            val destination = item?.let { P(it.x.toDouble(), it.y.toDouble()) } ?: target
                            val start = renderer.residentPosition
                            if (start == null) residentFeedback = "Այս հարկում բնակիչ չկա։"
                            else {
                              navigationJob?.cancel()
                              navigationJob = commandScope.launch {
                                residentFeedback = "Փնտրում եմ ճանապարհը…"
                                val path = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { if (action == "vacuum") ResidentNavigation.cleaningRoute(navPlan, start, destination) else ResidentNavigation.route(navPlan, start, destination) }
                                if (path.isEmpty()) {
                                    residentFeedback = "Չեմ կարող հասնել այնտեղ։ Ստուգեք դռներն ու կահույքը։"
                                    val rs = com.dawoyan.roomik.core.Rooms.detect(plan)
                                    val startRoom = rs.indexOfFirst { Geo.inside(start, it.polygon) }
                                    val targetRoom = rs.indexOfFirst { Geo.inside(destination, it.polygon) }
                                    val attached = Interior.openings(plan).values.flatten().count { it.opening.kind != com.dawoyan.roomik.core.OpeningKind.WINDOW }
                                    com.dawoyan.roomik.Diagnostics.record(context, "command_failed action=$action floor=$floorNo startRoom=$startRoom targetRoom=$targetRoom rooms=${rs.size} attachedDoors=$attached openings=${plan.openings.size} walls=${plan.walls.size} items=${plan.items.size} reason=no_route")
                                } else {
                                    renderer.command(path, action, item?.let { P(it.x.toDouble(), it.y.toDouble()) })
                                    residentFeedback = when (action) { "sleep" -> "Գնում եմ քնելու։"; "vacuum" -> "Գնում եմ մաքրելու։"; else -> "Գնում եմ այնտեղ։" }
                                }
                              }
                            }
                            }
                        }
                    }
                }
            })
            if (xray) lensAt?.let { c ->
                Canvas(Modifier.fillMaxSize()) {
                    drawCircle(Color.White, lensR, c, style = Stroke(3.dp.toPx()))
                    drawCircle(Color(0xFF2F7FD6), lensR + 2.dp.toPx(), c, style = Stroke(1.5.dp.toPx()))
                    // a handle at the bottom right of the lens, like a magnifier's
                    val k = (lensR + 2.dp.toPx()) / 1.414f
                    drawLine(Color(0xFF2F7FD6), Offset(c.x + k, c.y + k), Offset(c.x + k + 28.dp.toPx(), c.y + k + 28.dp.toPx()), 7.dp.toPx(), cap = StrokeCap.Round)
                }
            }
            Row(Modifier.align(Alignment.BottomStart).padding(8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AssistChip(onClick = { soundEnabled = !soundEnabled; companionPrefs.edit().putBoolean("sound_enabled", soundEnabled).apply() }, label = { Text(if (soundEnabled) "🔊" else "🔇") })
                AssistChip(onClick = { startCleaning() }, label = { Text("🧹 Մաքրել") })
                AssistChip(onClick = { startDance() }, label = { Text("🎵 Պարել") })
                AssistChip(onClick = { startCoffee() }, label = { Text("☕ Ընկերուհու հետ") })
                AssistChip(onClick = {
                    if (floorNo != root.groundFloor) { vm.selectFloor(root.groundFloor); shown = root.groundFloor }
                    else { if (hasDog) { inside = false; followResident = false; renderer.followResident = false; renderer.focusDog() }; petDialog = "dog" }
                }, label = { Text("🐕 Կերակրել") })
                if (companionPrefs.getBoolean("cat", false)) AssistChip(onClick = { petDialog = "cat" }, label = { Text("🐈 Կատու") })
                if (movingItem != null) AssistChip(onClick = { movingItem = null; residentFeedback = "" }, label = { Text("✕") })
            }
            if (dogFeedingActive) DogFeedingView(dogEatingVisible, Modifier.align(Alignment.TopEnd).padding(top = 72.dp, end = 8.dp))
            if (residentFeedback.isNotBlank()) Surface(Modifier.align(Alignment.TopCenter).padding(8.dp), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface.copy(alpha = .94f)) {
                Text(residentFeedback, modifier = Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall)
            }
            if (root.floors.isNotEmpty() || root.basements.isNotEmpty())
                Row(Modifier.align(Alignment.TopStart).padding(8.dp).hScroll(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FloorChip(stringResource(R.string.whole_house), shown == null, null) { shown = null }
                    for (i in root.floorRange.reversed()) FloorChip(floorName(i, root), shown == i, null) { vm.selectFloor(i); shown = i }
                }
            if (!controlsExpanded) {
                Box(Modifier.size(0.dp)) { LiveWeather { w -> applyWeather(w); view.requestRender() } }
                AssistChip(onClick = { controlsExpanded = true }, label = { Text("⚙") }, modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp))
            }
            if (controlsExpanded) Surface(Modifier.align(Alignment.BottomCenter).padding(12.dp).fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f)) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    // what is shown: outer walls faint, and each system on or off
                    Row(Modifier.hScroll(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AssistChip(onClick = { controlsExpanded = false }, label = { Text("✕") })
                        LiveWeather { w -> applyWeather(w); view.requestRender() }
                        FilterChip(followResident, { followResident = !followResident }, label = { Text("👣 Следить") })
                        // the sun's season, and the photos round the plot
                        for ((d, icon) in listOf(-23.4 to "❄", 0.0 to "☀", 23.4 to "🌞"))
                            FilterChip(season == d, { season = d; renderer.declination = d; view.requestRender() }, label = { Text(icon) })
                        if (!inside) AssistChip(onClick = { photosOpen = true }, label = { Text("📷 " + stringResource(R.string.side_photos)) })
                        if (!inside) FilterChip(ghost, { ghost = !ghost; renderer.ghost = ghost; view.requestRender() }, label = { Text(stringResource(R.string.outer_walls) + " 10%") })
                        for ((l, name) in listOf(com.dawoyan.roomik.core.Layer.FURNITURE to R.string.tool_interior)) {
                            val on = l !in vm.hidden
                            FilterChip(on, { vm.hidden = if (on) vm.hidden + l else vm.hidden - l }, label = { Text(stringResource(name)) })
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.WbSunny, stringResource(R.string.sun), Modifier.size(20.dp))
                        val hr = 5.0 + 16.0 * sun
                        Text(String.format(java.util.Locale.US, "%d:%02d", hr.toInt(), ((hr % 1) * 60).toInt()), Modifier.padding(start = 4.dp), style = MaterialTheme.typography.labelMedium)
                        Slider(sun, { sun = it; renderer.sun = it; view.requestRender() }, Modifier.weight(1f).padding(horizontal = 8.dp))
                        if (inside) FilterChip(lightsOn, { lightsOn = !lightsOn; renderer.lightsOn = lightsOn; fadeToken++; view.requestRender() },
                            label = { Text(stringResource(R.string.lights)) }, leadingIcon = { Icon(Icons.Default.Lightbulb, null, Modifier.size(18.dp)) })
                        else FilterChip(cutaway, { cutaway = !cutaway; renderer.cutaway = cutaway; view.requestRender() },
                            label = { Text(stringResource(R.string.cutaway)) })
                        FilterChip(xray, {
                            xray = !xray
                            if (xray) {
                                val c = lensAt ?: Offset(view.width / 2f, view.height * 0.45f)
                                lensAt = c
                                renderer.lens = floatArrayOf(c.x, view.height - c.y, lensR)
                            } else renderer.lens = null
                            view.requestRender()
                        }, label = { Text(stringResource(R.string.xray)) }, modifier = Modifier.padding(start = 6.dp),
                            leadingIcon = { Icon(Icons.Default.Search, null, Modifier.size(18.dp)) })
                    }
                    if (inside) {
                        val switches = plan.points.filter { it.kind == com.dawoyan.roomik.core.PointKind.SWITCH && plan.points.any { lamp -> lamp.kind == com.dawoyan.roomik.core.PointKind.LAMP && lamp.switchId == it.id } }
                        if (switches.isNotEmpty()) Row(Modifier.hScroll(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            switches.forEachIndexed { index, sw ->
                                val on = switchOn[sw.id] != false
                                FilterChip(on, {
                                    // Only an explicit two-way pair shares a control state; cables alone never do.
                                    val next = !on
                                    switchOn[sw.id] = next
                                    sw.pairId?.takeIf { pid -> plan.points.firstOrNull { it.id == pid && it.kind == com.dawoyan.roomik.core.PointKind.SWITCH }?.pairId == sw.id }
                                        ?.let { switchOn[it] = next }
                                    renderer.switches = switchOn.toMap()
                                    fadeToken++
                                    view.requestRender()
                                }, label = { Text(stringResource(R.string.switch_) + " " + (index + 1)) }, leadingIcon = { Icon(Icons.Default.Lightbulb, null, Modifier.size(16.dp)) })
                            }
                        }
                    }
                    Text(if (xray) stringResource(R.string.hint_xray) else "Нажмите на пол, кровать или пылесос, чтобы позвать жителя. / Հպեք հատակին կամ իրին։", Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun DogFeedingView(eating: Boolean, modifier: Modifier = Modifier) {
    val transition = androidx.compose.animation.core.rememberInfiniteTransition(label = "dog-feed")
    val movement by transition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween(450), androidx.compose.animation.core.RepeatMode.Reverse),
        label = "dog-head"
    )
    Surface(modifier = modifier, shape = MaterialTheme.shapes.medium, color = Color(0xFFF2E8CF), shadowElevation = 4.dp) {
        Canvas(Modifier.size(width = 150.dp, height = 112.dp).padding(6.dp)) {
            val w = size.width; val h = size.height
            val fur = Color(0xFFB7773E); val dark = Color(0xFF714322)
            val dip = if (eating) movement * h * .05f else 0f
            drawOval(Color(0xFF91B675), topLeft = Offset(0f, h * .76f), size = androidx.compose.ui.geometry.Size(w, h * .22f))
            drawRoundRect(dark, topLeft = Offset(w * .22f, h * .56f), size = androidx.compose.ui.geometry.Size(w * .1f, h * .23f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * .04f))
            drawRoundRect(dark, topLeft = Offset(w * .55f, h * .56f), size = androidx.compose.ui.geometry.Size(w * .1f, h * .23f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * .04f))
            drawOval(fur, topLeft = Offset(w * .16f, h * .32f), size = androidx.compose.ui.geometry.Size(w * .52f, h * .35f))
            drawLine(dark, Offset(w * .2f, h * .40f), Offset(w * .08f, h * .22f), w * .05f, cap = StrokeCap.Round)
            drawCircle(fur, radius = w * .16f, center = Offset(w * .70f, h * .37f + dip))
            drawOval(dark, topLeft = Offset(w * .56f, h * .22f + dip), size = androidx.compose.ui.geometry.Size(w * .12f, h * .22f))
            drawCircle(Color.Black, radius = w * .016f, center = Offset(w * .76f, h * .33f + dip))
            drawOval(Color(0xFFE2B78C), topLeft = Offset(w * .73f, h * .39f + dip), size = androidx.compose.ui.geometry.Size(w * .17f, h * .12f))
            drawCircle(Color.Black, radius = w * .022f, center = Offset(w * .88f, h * .42f + dip))
            drawRoundRect(Color(0xFFBD4E37), topLeft = Offset(w * .65f, h * .78f), size = androidx.compose.ui.geometry.Size(w * .29f, h * .12f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * .04f))
            drawOval(Color(0xFF6C432D), topLeft = Offset(w * .68f, h * .77f), size = androidx.compose.ui.geometry.Size(w * .23f, h * .05f))
        }
    }
}

private class PlanGlView(context: Context, renderer: PlanRenderer) : GLSurfaceView(context) {
    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(Msaa())
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }
}

/** Asks for 4x anti-aliasing and falls back to none where the device has no such config. */
private class Msaa : GLSurfaceView.EGLConfigChooser {
    override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
        fun pick(samples: Int): EGLConfig? {
            val attrs = intArrayOf(
                EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_DEPTH_SIZE, 24,
                EGL10.EGL_RENDERABLE_TYPE, 4, EGL10.EGL_SAMPLE_BUFFERS, if (samples > 0) 1 else 0, EGL10.EGL_SAMPLES, samples, EGL10.EGL_NONE,
            )
            val n = IntArray(1)
            val out = arrayOfNulls<EGLConfig>(1)
            return if (egl.eglChooseConfig(display, attrs, out, 1, n) && n[0] > 0) out[0] else null
        }
        return pick(4) ?: pick(0) ?: error("no EGL config")
    }
}

/** Draws the plan mesh with an orbit camera: [yaw]/[pitch] in degrees around a target on the ground, [dist] metres away. */
class PlanRenderer(private var mesh: Mesh, private val plan: Plan, private val base: Float = 0f, private val cutBase: Float = base) : GLSurfaceView.Renderer {
    private data class ResidentCommand(val route: List<P>, val action: String, val objectAt: P?, val started: Long)
    @Volatile private var residentCommand: ResidentCommand? = null
    @Volatile var onActionComplete: ((String) -> Unit)? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var notifiedCommand: ResidentCommand? = null
    @Volatile var outfit: Int = 0
    @Volatile var showDog = false
    @Volatile var dogEating = false; private set
    @Volatile var dogHungry = false
        set(value) { if (field != value) { field = value; hungerChangedAt = android.os.SystemClock.elapsedRealtime() } }
    @Volatile private var hungerChangedAt = android.os.SystemClock.elapsedRealtime()
    private val exteriorDoor = ResidentNavigation.exteriorDoor(plan) ?: run {
        val points = Rooms.detect(plan).flatMap { it.polygon }
        if (points.isEmpty()) null else P(points.map { it.x }.average(), points.minOf { it.y } - 900.0) to P(0.0, -1.0)
    }
    fun hasPetModel(pet: String): Boolean = mesh.residentRoute.isNotEmpty() && mesh.petParts.getOrNull(if (pet == "dog") 0 else 1)?.isNotEmpty() == true
    fun focusDog() { exteriorDoor?.let { framed = true; inside = false; tx = (it.first.x / 1000).toFloat(); tz = (it.first.y / 1000).toFloat(); yaw = Math.toDegrees(kotlin.math.atan2(it.second.x, it.second.y)).toFloat(); dist = 4f; pitch = 40f } }
    @Volatile var showCat = false
    /** She is away (in the car or out of the gate): not drawn. */
    @Volatile var residentAway = false
    /** A car driving along [path] at [speed] m/s; cars in [carsAway] are gone from the yard. */
    private class Drive(val carId: Int, val path: List<P>, val started: Long, val speed: Double)
    @Volatile private var drive: Drive? = null
    @Volatile var carsAway: Set<Int> = emptySet()
    val cars get() = mesh.cars
    fun driveCar(carId: Int, path: List<P>, speed: Double) { drive = Drive(carId, path, android.os.SystemClock.elapsedRealtime(), speed) }
    /** Seconds the current drive takes. */
    fun driveSeconds(path: List<P>, speed: Double) = path.zipWithNext { u, v -> (v - u).len }.sum() / 1000.0 / speed

    private fun animateCars() {
        val d = drive
        val nowMs = android.os.SystemClock.elapsedRealtime()
        for (car in mesh.cars) {
            var pos = car.at; var turn = 0.0; var gone = car.id in carsAway
            if (d != null && d.carId == car.id && d.path.size > 1) {
                val lengths = d.path.zipWithNext { u, v -> (v - u).len }
                var left = (nowMs - d.started) / 1000.0 * d.speed * 1000.0
                pos = d.path.last(); var dir = d.path.last() - d.path[d.path.size - 2]
                for (i in lengths.indices) {
                    if (left <= lengths[i] && lengths[i] > 0) { pos = d.path[i] + (d.path[i + 1] - d.path[i]) * (left / lengths[i]); dir = d.path[i + 1] - d.path[i]; break }
                    left -= lengths[i]
                }
                // the car's length runs along its own left-of-width direction; turn it to face where it goes
                val r = Math.toRadians(car.rot.toDouble())
                val along = P(-sin(r), cos(r))
                turn = kotlin.math.atan2(dir.y, dir.x) - kotlin.math.atan2(along.y, along.x)
                gone = false
            }
            val c = cos(turn).toFloat(); val sn = sin(turn).toFloat()
            val ax = (car.at.x / 1000).toFloat(); val az = (car.at.y / 1000).toFloat()
            val px = (pos.x / 1000).toFloat(); val pz = (pos.y / 1000).toFloat()
            for (v in car.range) {
                val k = v * Mesh.STRIDE
                if (gone) { buffer.put(k + 1, base - 5f); continue }
                val lx = mesh.data[k] - ax; val lz = mesh.data[k + 2] - az
                buffer.put(k, px + lx * c - lz * sn)
                buffer.put(k + 1, mesh.data[k + 1])
                buffer.put(k + 2, pz + lx * sn + lz * c)
                buffer.put(k + 3, mesh.data[k + 3] * c - mesh.data[k + 5] * sn)
                buffer.put(k + 5, mesh.data[k + 3] * sn + mesh.data[k + 5] * c)
            }
        }
    }
    /** The pets live on their own: a walk along [path] in [mode] (sleep, hunt, wander, greet, wait) at [speed] m/s. */
    private class PetPlan(val path: List<P>, val mode: String, val started: Long, val speed: Double)
    private val petPlans = arrayOfNulls<PetPlan>(2)
    private val petPositions = arrayOfNulls<P>(2)
    private val petHeadings = DoubleArray(2)
    val catPosition: P? get() = petPositions[1]
    val dogPosition: P? get() = petPositions[0]
    @Volatile var onCatCaught: (() -> Unit)? = null
    private var caughtFor: PetPlan? = null
    fun catCommand(path: List<P>, mode: String, speed: Double) { petPlans[1] = PetPlan(path, mode, android.os.SystemClock.elapsedRealtime(), speed) }
    fun dogCommand(path: List<P>, mode: String, speed: Double) { petPlans[0] = PetPlan(path, mode, android.os.SystemClock.elapsedRealtime(), speed) }
    val dogMode: String get() = petPlans[0]?.mode ?: ""

    /** The dog (pet 0), the cat (pet 1) and the cat's mouse (pet 2): where their own plans have taken them. */
    private fun animateCat(pet: Int, ranges: List<IntRange>, resident: P, a: P) {
        val who = if (pet == 2) 1 else pet
        val plan = petPlans[who]
        val nowMs = android.os.SystemClock.elapsedRealtime()
        val sec = (nowMs - (plan?.started ?: nowMs)) / 1000.0
        val door = exteriorDoor
        var pos = petPositions[who] ?: if (who == 0) (door?.first ?: resident) else (resident + P(800.0, 0.0))
        var moving = false; var arrivedFor = 0.0
        if (plan != null && plan.path.isNotEmpty()) {
            val lengths = plan.path.zipWithNext { u, v -> (v - u).len }
            var left = sec * plan.speed * 1000.0
            pos = plan.path.last()
            for (i in lengths.indices) {
                if (left <= lengths[i] && lengths[i] > 0) {
                    pos = plan.path[i] + (plan.path[i + 1] - plan.path[i]) * (left / lengths[i])
                    val d = plan.path[i + 1] - plan.path[i]
                    if (pet != 2) petHeadings[who] = kotlin.math.atan2(d.x, d.y)
                    moving = true; break
                }
                left -= lengths[i]
            }
            if (!moving) arrivedFor = sec - lengths.sum() / 1000.0 / plan.speed
        }
        val mode = plan?.mode ?: "sleep"
        val hidden = mesh.residentRoute.isEmpty() || if (who == 0) !showDog || door == null else !showCat
        if (pet == 2) {
            // the mouse sits at the hunt's end, twitching, until the cat pounces
            val show = !hidden && mode == "hunt" && plan != null && plan.path.isNotEmpty() && arrivedFor < 0.5
            val at = plan?.path?.lastOrNull() ?: pos
            val jitter = sin(nowMs / 90.0) * 0.015
            for (range in ranges) for (v in range) {
                val k = v * Mesh.STRIDE
                buffer.put(k, if (show) (at.x / 1000 + jitter).toFloat() + mesh.data[k] - (a.x / 1000).toFloat() else (at.x / 1000).toFloat())
                buffer.put(k + 1, if (show) mesh.data[k + 1] else base - 5f)
                buffer.put(k + 2, if (show) (at.y / 1000).toFloat() + mesh.data[k + 2] - (a.y / 1000).toFloat() + .8f else (at.y / 1000).toFloat())
            }
            return
        }
        petPositions[who] = pos
        if (who == 1 && plan != null && mode == "hunt" && arrivedFor >= 0.5 && caughtFor !== plan) {
            caughtFor = plan
            if (!hidden) mainHandler.post { onCatCaught?.invoke() }
        }
        val waitingDog = who == 0 && residentCommand?.action == "feed_dog" && notifiedCommand !== residentCommand
        val feeding = if (who == 0) dogEating else feedingPet == 1 && nowMs < feedingUntil
        val bowlShown = feeding || who == 0 && (dogHungry || waitingDog)
        val sleeping = !moving && mode == "sleep" && !feeding
        val crouch = moving && mode == "hunt"
        val hop = if (who == 1 && mode == "hunt" && arrivedFor in 0.0..0.5) (sin(Math.PI * arrivedFor / 0.5) * .16).toFloat() else 0f
        val t = nowMs / 1000.0
        val scale = if (who == 0) 1.35f else 1f
        val lift = if (who == 0) mesh.groundY - base + .03f else 0f
        val ca = cos(petHeadings[who]).toFloat(); val sa = sin(petHeadings[who]).toFloat()
        ranges.forEachIndexed { part, range ->
            for (v in range) {
                val k = v * Mesh.STRIDE
                val y = mesh.data[k + 1]
                val bowl = part == ranges.lastIndex
                val leg = part in 2..5
                if (hidden || bowl && !bowlShown || sleeping && leg) {
                    buffer.put(k, (pos.x / 1000).toFloat()); buffer.put(k + 1, base - 5f); buffer.put(k + 2, (pos.y / 1000).toFloat()); continue
                }
                val lx = (mesh.data[k] - (a.x / 1000).toFloat() + if (who == 0) .8f else -.8f) * scale
                var lz = (mesh.data[k + 2] - (a.y / 1000).toFloat()) * scale
                if (moving && leg) lz += (sin(t * (if (crouch) 8.0 else 12.0) + (if (part % 2 == 0) 0.0 else Math.PI)) * .05).toFloat()
                val rx = lx * ca + lz * sa
                val rz = -lx * sa + lz * ca
                val yy = when {
                    sleeping -> base + (y - base) * .45f - .04f + (if (part == 0) (sin(t * 1.6) * .006).toFloat() else 0f)
                    crouch -> base + (y - base) * .78f
                    feeding && part == 1 -> y + (sin(t * 7) * .045).toFloat()
                    who == 0 && moving && !leg -> y + (kotlin.math.abs(sin(t * 9)) * .03).toFloat()
                    else -> y + if (!leg) hop else hop * .6f
                } + lift
                buffer.put(k, (pos.x / 1000).toFloat() + rx)
                buffer.put(k + 1, yy)
                buffer.put(k + 2, (pos.y / 1000).toFloat() + rz)
                buffer.put(k + 3, mesh.data[k + 3] * ca + mesh.data[k + 5] * sa)
                buffer.put(k + 5, -mesh.data[k + 3] * sa + mesh.data[k + 5] * ca)
            }
        }
    }
    @Volatile var feedingPet: Int = -1
    @Volatile var feedingUntil: Long = 0L
    val busy: Boolean get() = residentCommand?.let { notifiedCommand !== it } ?: false
    @Volatile var performingDance: Boolean = false; private set
    val currentAction: String? get() = residentCommand?.takeIf { notifiedCommand !== it }?.action
    @Volatile var residentPosition: P? = mesh.residentRoute.firstOrNull(); private set
    fun command(path: List<P>, action: String, objectAt: P?) {
        residentCommand = ResidentCommand(path, action, objectAt, android.os.SystemClock.elapsedRealtime())
    }
    fun saveSession(planHash: Int): String? {
        val p = residentPosition ?: return null
        val cmd = residentCommand
        val json = org.json.JSONObject().put("plan", planHash).put("x", p.x).put("y", p.y)
        if (cmd != null && notifiedCommand !== cmd && cmd.action != "arrange") {
            val points = org.json.JSONArray()
            cmd.route.forEach { points.put(org.json.JSONArray().put(it.x).put(it.y)) }
            json.put("route", points).put("action", cmd.action)
                .put("elapsed", (android.os.SystemClock.elapsedRealtime() - cmd.started).coerceAtLeast(0))
            cmd.objectAt?.let { json.put("objectX", it.x).put("objectY", it.y) }
        }
        return json.toString()
    }
    fun restoreSession(saved: String?, planHash: Int) {
        if (saved == null) return
        try {
            val json = org.json.JSONObject(saved)
            if (json.optInt("plan") != planHash) return
            val p = P(json.getDouble("x"), json.getDouble("y"))
            if (!p.x.isFinite() || !p.y.isFinite()) return
            val points = json.optJSONArray("route")
            val route = if (points == null) emptyList() else (0 until points.length().coerceAtMost(20000)).map { i ->
                val pair = points.getJSONArray(i); P(pair.getDouble(0), pair.getDouble(1))
            }
            val action = json.optString("action", "walk")
            val obj = if (json.has("objectX") && json.has("objectY")) P(json.getDouble("objectX"), json.getDouble("objectY")) else null
            val cmd = if ((route.size > 1 || route.size == 1 && action in setOf("dance", "feed_dog", "coffee")) && action in setOf("walk", "vacuum", "sleep", "eat", "wash", "change", "dance", "coffee", "feed_dog", "water", "harvest", "cook", "rest", "tv", "stroll", "swing", "laundry", "dishes"))
                ResidentCommand(route, action, obj, android.os.SystemClock.elapsedRealtime() - json.optLong("elapsed", 0L).coerceIn(0L, 86400000L))
            else ResidentCommand(listOf(p), "walk", null, android.os.SystemClock.elapsedRealtime())
            residentPosition = p
            residentCommand = cmd
            if (route.size <= 1 && action !in setOf("dance", "feed_dog", "coffee")) notifiedCommand = cmd
        } catch (_: Exception) { /* Ignore obsolete or incomplete session data. */ }
    }
    @Volatile var weatherSnow = false
    @Volatile var weatherNight = false
    @Volatile var weatherCloudy = false
    @Volatile var followResident = true
    private val residentRoute = mesh.residentRoute
    private val animationStart = android.os.SystemClock.elapsedRealtime()
    private var residentHeading = 0.0
    private val span = max(mesh.maxX - mesh.minX, mesh.maxZ - mesh.minZ)
    @Volatile private var yaw = 25f
    @Volatile private var pitch = 50f
    @Volatile private var dist = span * 1.3f + 4f
    @Volatile private var tx = (mesh.minX + mesh.maxX) / 2
    @Volatile private var tz = (mesh.minZ + mesh.maxZ) / 2
    fun startFollowing() { framed = true; dist = 5f; pitch = 22f; yaw = 15f }
    fun follow(p: P) { tx = (p.x / 1000).toFloat(); tz = (p.y / 1000).toFloat() }

    private var program = 0
    private var shadowProgram = 0
    private var shadowFbo = 0
    private var shadowTex = 0
    private var shadows = false
    @Volatile var sun = 0.45f
    @Volatile var lightsOn = true
    /** Requested switch positions. The render loop eases each lamp to its new brightness. */
    @Volatile var switches: Map<Int, Boolean> = emptyMap()
    /** Lamps the resident has turned on (the room she is in); null: she does not run the lights. */
    @Volatile var residentLamps: Set<Int>? = null
    @Volatile var residentSleeping = false; private set
    private val switchLevels = HashMap<Int, Float>()
    @Volatile var cutaway = true
    /** Outer walls drawn faint (10%), to see into the house from outside. */
    @Volatile var ghost = false
    /** A mesh to show instead, from the next frame (layers turned on or off); the camera stays where it is. */
    @Volatile private var nextMesh: Mesh? = null
    fun swap(m: Mesh) { nextMesh = m }
    private var aspect = 1f
    @Volatile private var framed = false
    private lateinit var buffer: FloatBuffer

    // Inside: eye at [eyeX], [eyeZ] (metres), looking along [lookYaw]/[lookPitch] degrees.
    @Volatile var inside = false
    /** Field of view inside, degrees: pinching out narrows it (zoom in), pinching in widens it (zoom out). */
    @Volatile var fov = 70f
    /** The X-ray lens: centre x, y in GL pixels (from the bottom) and radius; null when off. */
    @Volatile var lens: FloatArray? = null
    fun zoomInside(k: Float) { fov = (fov / k).coerceIn(30f, 115f) }
    @Volatile private var eyeX = 0f
    @Volatile private var eyeZ = 0f
    @Volatile private var lookYaw = 0f
    @Volatile private var lookPitch = -8f
    private var placed = false
    private val rooms = Rooms.detect(plan)
    @Volatile private var lastMvp: FloatArray? = null

    private fun mm(x: Float, z: Float) = P(x * 1000.0, z * 1000.0)

    /** Goes inside at [at] (a floor point, metres), or the biggest room's middle. False when [at] is in no room. */
    fun goInside(at: P?): Boolean {
        val target = when {
            // in a room, or anywhere near the walls: an open garage or a yard has no closed room
            at != null -> at.takeIf { p -> rooms.any { Geo.inside(mm(p.x.toFloat(), p.y.toFloat()), it.polygon) } ||
                (p.x >= mesh.minX - 3 && p.x <= mesh.maxX + 3 && p.y >= mesh.minZ - 3 && p.y <= mesh.maxZ + 3) } ?: return false
            placed -> null
            else -> rooms.maxByOrNull { it.area }?.let { roomy(it) } ?: P(tx.toDouble(), tz.toDouble())
        }
        if (target != null) {
            eyeX = target.x.toFloat(); eyeZ = target.y.toFloat()
            // Face the longest free view, so the first look is into the room, not at a wall.
            lookYaw = (0 until 16).map { it * 22.5f }.maxBy { freeView(target, it) }
        }
        placed = true
        inside = true
        return true
    }

    /** The point of [room] farthest from any wall, in metres. */
    private fun roomy(room: com.dawoyan.roomik.core.Room): P {
        val xs = room.polygon.map { it.x }; val ys = room.polygon.map { it.y }
        var best = room.anchor; var bestD = -1.0
        var x = xs.min()
        while (x <= xs.max()) {
            var y = ys.min()
            while (y <= ys.max()) {
                val q = P(x, y)
                if (Geo.inside(q, room.polygon)) {
                    // every wall counts, also partitions standing inside the room
                    val d = plan.walls.minOf { w ->
                        val wa = plan.pos(w.a); val wb = plan.pos(w.b)
                        if (wa == null || wb == null) Double.MAX_VALUE else Geo.distToSegment(q, wa, wb) - w.thickness / 2.0
                    }
                    if (d > bestD) { bestD = d; best = q }
                }
                y += 100.0
            }
            x += 100.0
        }
        return P(best.x / 1000, best.y / 1000)
    }

    /** How far one sees from [from] (metres) looking along [yawDeg] before a wall, up to 15 m. */
    private fun freeView(from: P, yawDeg: Float): Double {
        val y = Math.toRadians(yawDeg.toDouble())
        val d = P(-sin(y), -cos(y))
        var r = 0.2
        while (r < 15 && Interior.canWalk(plan, mm(from.x.toFloat(), from.y.toFloat()), mm((from.x + d.x * r).toFloat(), (from.y + d.y * r).toFloat()))) r += 0.2
        return r
    }

    fun look(dx: Float, dy: Float) { lookYaw += dx; lookPitch = (lookPitch + dy).coerceIn(-70f, 70f) }

    /** Moves the eye towards [to] (metres) as far as walls let it, stopping 30 cm short of anything in the way. */
    private fun moveTo(to: P) {
        val from = P(eyeX.toDouble(), eyeZ.toDouble())
        val d = to - from
        val n = (d.len / 0.05).toInt().coerceAtLeast(1)
        var ok = from
        for (i in 1..n) {
            val q = from + d * (i.toDouble() / n)
            val ahead = q + d.norm() * 0.3
            if (!Interior.canWalk(plan, mm(from.x.toFloat(), from.y.toFloat()), mm(ahead.x.toFloat(), ahead.y.toFloat()))) break
            ok = q
        }
        eyeX = ok.x.toFloat(); eyeZ = ok.y.toFloat()
    }

    fun walkTo(p: P) = moveTo(p)

    /** [forward] and [right] in metres, along the ground. */
    fun step(forward: Float, right: Float) {
        val y = Math.toRadians(lookYaw.toDouble())
        val f = P(-sin(y), -cos(y)); val r = P(cos(y), -sin(y))
        moveTo(P(eyeX.toDouble(), eyeZ.toDouble()) + f * forward.toDouble() + r * right.toDouble())
    }

    /** The floor point under a screen point given as shares of the view's width and height, in metres; null above the horizon. */
    fun floorAt(fx: Float, fy: Float, height: Float = 0f): P? {
        val m = lastMvp ?: return null
        val inv = FloatArray(16)
        if (!Matrix.invertM(inv, 0, m, 0)) return null
        fun un(z: Float): FloatArray {
            val o = FloatArray(4)
            Matrix.multiplyMV(o, 0, inv, 0, floatArrayOf(fx * 2 - 1, 1 - fy * 2, z, 1f), 0)
            return floatArrayOf(o[0] / o[3], o[1] / o[3], o[2] / o[3])
        }
        val a = un(-1f); val b = un(1f)
        // the floor of the storey being looked at
        if (a[1] - b[1] <= 1e-6f) return null
        val t = (a[1] - (base + height)) / (a[1] - b[1])
        if (t < 0) return null
        return P((a[0] + (b[0] - a[0]) * t).toDouble(), (a[2] + (b[2] - a[2]) * t).toDouble())
    }

    fun orbit(dYaw: Float, dPitch: Float) { yaw += dYaw; pitch = (pitch + dPitch).coerceIn(8f, 89f) }
    fun zoom(k: Float) { dist = (dist / k).coerceIn(1.5f, 200f) }

    /** [dx], [dy] are finger moves as a share of the view height; the ground follows the fingers. */
    fun pan(dx: Float, dy: Float) {
        val y = Math.toRadians(yaw.toDouble())
        val k = dist * 1.1f
        val rx = cos(y).toFloat(); val rz = -sin(y).toFloat()     // camera right on the ground
        val fx = -sin(y).toFloat(); val fz = -cos(y).toFloat()    // camera forward on the ground
        tx += (-dx * rx + dy * fx) * k
        tz += (-dx * rz + dy * fz) * k
    }

    private fun program(vs: String, fs: String): Int {
        val prog = GLES20.glCreateProgram()
        for ((type, src) in listOf(GLES20.GL_VERTEX_SHADER to vs, GLES20.GL_FRAGMENT_SHADER to fs)) {
            val sh = GLES20.glCreateShader(type)
            GLES20.glShaderSource(sh, src); GLES20.glCompileShader(sh)
            val ok = IntArray(1); GLES20.glGetShaderiv(sh, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) android.util.Log.e("Roomik", "shader: " + GLES20.glGetShaderInfoLog(sh))
            GLES20.glAttachShader(prog, sh)
        }
        listOf("aPos", "aNormal", "aColor", "aExtra").forEachIndexed { i, n -> GLES20.glBindAttribLocation(prog, i, n) }
        GLES20.glLinkProgram(prog)
        return prog
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // a new GL context: textures and programs of the old one are gone, and their numbers may now be others' (the shadow map)
        for (i in 0 until 4) photoTex[i] = 0
        photoProgram = 0
        photosChanged = true
        buffer = ByteBuffer.allocateDirect(mesh.data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(mesh.data); position(0) }
        program = program(VS, FS)
        shadowProgram = program(SHADOW_VS, SHADOW_FS)
        // Shadow map: depth packed into an RGBA texture, which every GLES 2 device can render to.
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0); shadowTex = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, shadowTex)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, SHADOW_SIZE, SHADOW_SIZE, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        for (pn in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, pn, GLES20.GL_NEAREST)
        for (pn in intArrayOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, pn, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glGenFramebuffers(1, ids, 0); shadowFbo = ids[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, shadowFbo)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, shadowTex, 0)
        GLES20.glGenRenderbuffers(1, ids, 0)
        GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, ids[0])
        GLES20.glRenderbufferStorage(GLES20.GL_RENDERBUFFER, GLES20.GL_DEPTH_COMPONENT16, SHADOW_SIZE, SHADOW_SIZE)
        GLES20.glFramebufferRenderbuffer(GLES20.GL_FRAMEBUFFER, GLES20.GL_DEPTH_ATTACHMENT, GLES20.GL_RENDERBUFFER, ids[0])
        shadows = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
    }

    private var width = 1
    private var height = 1

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        this.width = width; this.height = height
        GLES20.glViewport(0, 0, width, height)
        aspect = width.toFloat() / max(1, height)
        if (!framed) { // far enough to see the whole plan, also on a narrow portrait screen
            framed = true
            val t = Math.tan(Math.toRadians(22.5)).toFloat()
            dist = ((span / 2 + 1f) / (t * minOf(1f, aspect)) * 1.15f).coerceIn(3f, 200f)
        }
    }

    /** Where south is on the plan (degrees clockwise from its bottom), the season (sun's declination) and latitude. */
    @Volatile var south = 0
    @Volatile var declination = 0.0
    @Volatile var latitude = 40.2

    /** The hour of day [sun] stands for: 5:00 … 21:00. */
    fun hour(): Double = 5.0 + 16.0 * sun.coerceIn(0f, 1f)

    /** The sun's direction (towards it) at [hour], for the season and the plan's south (east in the morning, west at evening). */
    private fun sunDir(): FloatArray {
        val f = Math.toRadians(latitude); val d = Math.toRadians(declination); val h = Math.toRadians((hour() - 12.0) * 15.0)
        var el = Math.asin(sin(f) * sin(d) + cos(f) * cos(d) * cos(h))
        val az = Math.atan2(sin(h), cos(h) * sin(f) - Math.tan(d) * cos(f))   // from south, towards west
        el = el.coerceAtLeast(Math.toRadians(2.0))
        val s = Math.toRadians(south.toDouble())
        // on the plan (y down): south and west
        val sx = -sin(s); val sy = cos(s); val wx = -cos(s); val wy = -sin(s)
        val hx = sx * cos(az) + wx * sin(az); val hy = sy * cos(az) + wy * sin(az)
        return floatArrayOf((hx * cos(el)).toFloat(), sin(el).toFloat(), (hy * cos(el)).toFloat())
    }

    /** Photos of what is round the plot, looking north, east, south and west (index 0..3); loaded on the GL thread. */
    @Volatile var photos: Array<android.graphics.Bitmap?> = arrayOfNulls(4)
    @Volatile var photosChanged = false
    private val photoTex = IntArray(4)
    private val photoAspect = FloatArray(4)
    private var photoProgram = 0

    private fun loadPhotos() {
        photosChanged = false
        for (i in 0 until 4) {
            if (photoTex[i] != 0) { GLES20.glDeleteTextures(1, photoTex, i); photoTex[i] = 0 }
            val b = photos[i] ?: continue
            val ids = IntArray(1); GLES20.glGenTextures(1, ids, 0); photoTex[i] = ids[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            android.opengl.GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0)
            photoAspect[i] = b.width.toFloat() / b.height.coerceAtLeast(1)
        }
    }

    /**
     * The photos as one view all round: each covers its quarter (and blends into the next one at the seams). Its upper
     * half (the sky and what is far) stands up on a ring round the plot; its lower half (the near ground) lies on the
     * ground, coming in towards the house and fading into the grass, so the house stands in the picture.
     */
    private fun drawPhotos(mvp: FloatArray, eye: FloatArray) {
        if (photoTex.all { it == 0 }) return
        if (photoProgram == 0) {
            val prog = GLES20.glCreateProgram()
            for ((type, src) in listOf(GLES20.GL_VERTEX_SHADER to PHOTO_VS, GLES20.GL_FRAGMENT_SHADER to PHOTO_FS)) {
                val sh = GLES20.glCreateShader(type); GLES20.glShaderSource(sh, src); GLES20.glCompileShader(sh); GLES20.glAttachShader(prog, sh)
            }
            GLES20.glBindAttribLocation(prog, 0, "aPos"); GLES20.glBindAttribLocation(prog, 1, "aUv"); GLES20.glBindAttribLocation(prog, 2, "aA")
            GLES20.glLinkProgram(prog); photoProgram = prog
        }
        GLES20.glUseProgram(photoProgram)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(photoProgram, "uMvp"), 1, false, mvp, 0)
        GLES20.glDisableVertexAttribArray(3)
        val cx = (mesh.minX + mesh.maxX) / 2; val cz = (mesh.minZ + mesh.maxZ) / 2
        val half = max(mesh.maxX - mesh.minX, mesh.maxZ - mesh.minZ) / 2
        // the ring the pictures stand on, close round the plot; the near ground comes in to just off the house
        val ringR = half + max(8f, half * 0.7f)
        val nearR = half + 0.3f
        val s = Math.toRadians(south.toDouble())
        val dirs = listOf(floatArrayOf(sin(s).toFloat(), -cos(s).toFloat()), floatArrayOf(cos(s).toFloat(), sin(s).toFloat()),
            floatArrayOf(-sin(s).toFloat(), cos(s).toFloat()), floatArrayOf(-cos(s).toFloat(), -sin(s).toFloat()))
        val gy = mesh.groundY + 0.02f
        val span = 110.0                 // degrees each picture covers: 90 and 10 more each side to blend with the next
        val cols = 28; val groundRows = 10
        GLES20.glEnable(GLES20.GL_BLEND); GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDepthMask(false)
        for (i in 0 until 4) {
            if (photoTex[i] == 0) continue
            val d = dirs[i]; val ax = -d[1]; val az = d[0]
            val hasLeft = photoTex[(i + 3) % 4] != 0; val hasRight = photoTex[(i + 1) % 4] != 0
            val arc = (ringR * Math.toRadians(span)).toFloat()
            // a photo taken standing has its horizon a little under the middle: above it stands, below it lies down
            val hz = 0.6f
            val upH = arc / photoAspect[i].coerceAtLeast(0.3f) * hz
            val q = ArrayList<Float>(cols * (groundRows + 1) * 36)
            fun col(k: Int): FloatArray {
                val al = Math.toRadians(-span / 2 + span * k / cols)
                val dx = (d[0] * cos(al) + ax * sin(al)).toFloat(); val dz = (d[1] * cos(al) + az * sin(al)).toFloat()
                val u = k.toFloat() / cols
                // the seams: fade out where the next picture fades in (none there: the picture goes on to its edge)
                val deg = Math.toDegrees(al)
                val edge = if ((deg < 0 && hasLeft) || (deg > 0 && hasRight)) ((span / 2 - kotlin.math.abs(deg)) / 20.0).coerceIn(0.0, 1.0).toFloat() else 1f
                return floatArrayOf(dx, dz, u, edge)
            }
            fun put(c: FloatArray, r: Float, y: Float, v: Float, a: Float) { q += cx + c[0] * r; q += y; q += cz + c[1] * r; q += c[2]; q += v; q += a * c[3] }
            for (k in 0 until cols) {
                val c0 = col(k); val c1 = col(k + 1)
                // standing part: hidden where the camera is out past it on that side, so it never blocks the view
                val mx = (c0[0] + c1[0]) / 2; val mz = (c0[1] + c1[1]) / 2
                val ex = eye[0] - cx; val ez = eye[2] - cz
                val outside = ex * ex + ez * ez > ringR * ringR * 0.9f
                val stand = !(outside && ex * mx + ez * mz > 0f)
                if (stand) {
                    put(c0, ringR, gy + upH, 0f, 1f); put(c1, ringR, gy + upH, 0f, 1f); put(c1, ringR, gy, hz, 1f)
                    put(c0, ringR, gy + upH, 0f, 1f); put(c1, ringR, gy, hz, 1f); put(c0, ringR, gy, hz, 1f)
                    // the photo's sky goes on up, its top row stretched, fading out high above
                    val top = gy + upH * 3f
                    put(c0, ringR, top, 0.002f, 0f); put(c1, ringR, top, 0.002f, 0f); put(c1, ringR, gy + upH, 0.002f, 1f)
                    put(c0, ringR, top, 0.002f, 0f); put(c1, ringR, gy + upH, 0.002f, 1f); put(c0, ringR, gy + upH, 0.002f, 1f)
                }
                // lying part: from the ring in to near the house, fading to nothing at the house
                for (j in 0 until groundRows) {
                    val f0 = j.toFloat() / groundRows; val f1 = (j + 1).toFloat() / groundRows
                    val r0 = ringR - (ringR - nearR) * f0; val r1 = ringR - (ringR - nearR) * f1
                    val v0 = hz + (1 - hz) * f0; val v1 = hz + (1 - hz) * f1
                    // the picture's ground right up to the house, only its last stretch fading into the plain ground
                    fun fade(f: Float) = ((1f - f) / 0.3f).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
                    put(c0, r0, gy, v0, fade(f0)); put(c1, r0, gy, v0, fade(f0)); put(c1, r1, gy, v1, fade(f1))
                    put(c0, r0, gy, v0, fade(f0)); put(c1, r1, gy, v1, fade(f1)); put(c0, r1, gy, v1, fade(f1))
                }
            }
            val arr = q.toFloatArray()
            val fb = ByteBuffer.allocateDirect(arr.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(arr); position(0) }
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, photoTex[i])
            GLES20.glUniform1i(GLES20.glGetUniformLocation(photoProgram, "uTex"), 1)
            fb.position(0); GLES20.glEnableVertexAttribArray(0); GLES20.glVertexAttribPointer(0, 3, GLES20.GL_FLOAT, false, 24, fb)
            fb.position(3); GLES20.glEnableVertexAttribArray(1); GLES20.glVertexAttribPointer(1, 2, GLES20.GL_FLOAT, false, 24, fb)
            fb.position(5); GLES20.glEnableVertexAttribArray(2); GLES20.glVertexAttribPointer(2, 1, GLES20.GL_FLOAT, false, 24, fb)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, arr.size / 6)
        }
        GLES20.glDepthMask(true); GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisableVertexAttribArray(2)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    }

    private fun attribs() {
        val stride = Mesh.STRIDE * 4
        for (i in 0..3) {
            buffer.position(i * 3)
            GLES20.glEnableVertexAttribArray(i)
            GLES20.glVertexAttribPointer(i, if (i == 3) 4 else 3, GLES20.GL_FLOAT, false, stride, buffer)
        }
    }

    /** Uniforms both programs share: the wall cutaway. */
    private fun cutUniforms(prog: Int, eye: FloatArray) {
        val cx = (mesh.minX + mesh.maxX) / 2; val cz = (mesh.minZ + mesh.maxZ) / 2
        var dx = eye[0] - cx; var dz = eye[2] - cz
        val l = kotlin.math.sqrt(dx * dx + dz * dz).coerceAtLeast(1e-3f); dx /= l; dz /= l
        GLES20.glUniform4f(GLES20.glGetUniformLocation(prog, "uCut"), cx, cz, dx, dz)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "uCutOn"), if (cutaway && !inside) 1f else 0f, Math.round(cutBase * 10).toFloat())
    }

    override fun onDrawFrame(gl: GL10?) {
        nextMesh?.let { m ->
            nextMesh = null
            mesh = m
            buffer = ByteBuffer.allocateDirect(m.data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(m.data); position(0) }
        }
        val a = residentRoute.firstOrNull()
        if (a != null && mesh.residentParts.isNotEmpty()) {
            val command = residentCommand
            val seconds = (android.os.SystemClock.elapsedRealtime() - (command?.started ?: animationStart)) / 1000.0
            val path = command?.route ?: residentRoute
            val lengths = path.zipWithNext { u, v -> (v - u).len / 1000.0 }
            val distance = lengths.sum()
            val duration = (distance / if (command == null) .35 else 1.4).coerceAtLeast(.01)
            val period = 2 * duration + 8.0
            val cycle = if (command == null) seconds % period else seconds
            val moving = if (command != null) cycle < duration && distance > .05 else (cycle < duration || cycle >= duration + 4.0 && cycle < 2 * duration + 4.0) && distance > .1
            val t = if (command != null) (cycle / duration).coerceIn(0.0, 1.0) else when {
                cycle < duration -> cycle / duration
                cycle < duration + 4.0 -> 1.0
                cycle < 2 * duration + 4.0 -> 1.0 - (cycle - duration - 4.0) / duration
                else -> 0.0
            }
            var remaining = distance * t
            var current = path.firstOrNull() ?: a
            var direction: P? = null
            for (i in lengths.indices) {
                val length = lengths[i]
                if (remaining <= length && length > 0) { current = path[i] + (path[i + 1] - path[i]) * (remaining / length); direction = path[i + 1] - path[i]; break }
                remaining -= length; current = path[i + 1]
            }
            if (moving && direction != null && direction.len > 0.01) {
                val reversing = command == null && cycle >= duration + 4.0
                val d = if (reversing) direction * -1.0 else direction
                residentHeading = kotlin.math.atan2(d.x, d.y)
            }
            val sitting = command?.action in setOf("eat", "coffee") && !moving && seconds < duration + if (command?.action == "coffee") 18.0 else 5.0
            val sleeping = command?.action == "sleep" && !moving && seconds < duration + 5.0
            if (sitting && command?.objectAt != null) {
                current = command.objectAt
                plan.items.firstOrNull { it.kind in setOf("chair", "armchair", "sofa") && it.x.toDouble() == current.x && it.y.toDouble() == current.y }?.let {
                    residentHeading = Math.toRadians(it.rot.toDouble())
                }
            }
            residentSleeping = sleeping
            if (sleeping && command?.objectAt != null) current = command.objectAt
            residentPosition = current
            val dx = ((current.x - a.x) / 1000).toFloat()
            val dz = ((current.y - a.y) / 1000).toFloat()
            val acting = command != null && command.action != "walk" && !moving && seconds < duration + when (command.action) { "dance" -> 16.0; "coffee" -> 18.0; "feed_dog" -> 8.0; "water" -> 9.0; else -> 5.0 }
            val walk = if (moving || acting) sin(seconds * 4.0).toFloat() else 0f
            val dancing = command?.action == "dance" && acting
            performingDance = dancing
            val feedingDog = command?.action == "feed_dog" && acting
            dogEating = feedingDog && seconds - duration >= 3.5
            val bob = if (dancing) (kotlin.math.abs(sin(seconds * 6)) * .055).toFloat() else if (moving) kotlin.math.abs(walk) * .012f else (sin(seconds * 1.5) * .004).toFloat()
            if (feedingDog && command?.objectAt != null) {
                val toDog = command.objectAt - current
                if (toDog.len > 10.0) residentHeading = kotlin.math.atan2(toDog.x, toDog.y)
            }
            val ca = cos(residentHeading).toFloat(); val sa = sin(residentHeading).toFloat()
            animateCars()
            mesh.residentParts.forEachIndexed { index, range ->
                if (residentAway) { for (v in range) buffer.put(v * Mesh.STRIDE + 1, base - 5f); return@forEachIndexed }
                val angle = if (sitting) { if (index in 3..4) .9f + (sin(seconds * 2.0) * .12).toFloat() else 0f } else when (index) { 0, 4 -> walk * if (dancing) .65f else .38f; 1, 3 -> -walk * if (dancing) .65f else .38f; else -> 0f }
                val pivotY = base + if (index < 2) .72f else 1.30f
                for (v in range) {
                    val k = v * Mesh.STRIDE
                    if (index >= mesh.residentParts.size - 2 && (command?.action != "vacuum" || notifiedCommand === command)) {
                        buffer.put(k, (current.x / 1000).toFloat())
                        buffer.put(k + 1, base - 5f)
                        buffer.put(k + 2, (current.y / 1000).toFloat())
                        continue
                    }
                    val localX = mesh.data[k] - (a.x / 1000).toFloat() + if (dancing) (sin(seconds * 3) * .09).toFloat() else 0f
                    val originalZ = mesh.data[k + 2] - (a.y / 1000).toFloat()
                    val relativeY = mesh.data[k + 1] - pivotY
                    val legHeight = mesh.data[k + 1] - base
                    val localZ = if (sitting && index < 2) originalZ + if (legHeight > .38f) .75f - legHeight else .37f else originalZ * cos(angle) - relativeY * sin(angle)
                    val limbY = if (sitting && index < 2) base + if (legHeight > .38f) .48f else .10f + legHeight else pivotY + originalZ * sin(angle) + relativeY * cos(angle)
                    val rotatedX = localX * ca + localZ * sa
                    val rotatedZ = -localX * sa + localZ * ca
                    buffer.put(k, (a.x / 1000).toFloat() + dx + rotatedX)
                    buffer.put(k + 1, if (sleeping) base + .52f + (mesh.data[k + 2] - (a.y / 1000).toFloat()) * .35f else (if (index in 0..1 || index in 3..4) limbY else mesh.data[k + 1]) + (if (index >= 2) bob - if (sitting) .27f else 0f else 0f) + (if (dancing && index in 3..4) .15f + walk * .12f else if (feedingDog && index >= 2) (if (index == 3) -.33f else -.13f) else 0f))
                    buffer.put(k + 2, if (sleeping) (current.y / 1000).toFloat() + (mesh.data[k + 1] - base) * .8f - .65f else (a.y / 1000).toFloat() + dz + rotatedZ)
                    val normalZ = mesh.data[k + 5] * cos(angle) - mesh.data[k + 4] * sin(angle)
                    buffer.put(k + 3, mesh.data[k + 3] * ca + normalZ * sa)
                    buffer.put(k + 4, mesh.data[k + 5] * sin(angle) + mesh.data[k + 4] * cos(angle))
                    buffer.put(k + 5, -mesh.data[k + 3] * sa + normalZ * ca)
                    if (index == 2 && outfit != 0) {
                        buffer.put(k + 6, if (outfit == 1) .25f else .65f)
                        buffer.put(k + 7, if (outfit == 1) .5f else .28f)
                        buffer.put(k + 8, if (outfit == 1) .8f else .48f)
                    }
                }
            }
            // Visitors approach and join the resident for the duration of a social activity.
            val social = acting && (dancing || command?.action == "coffee") && !residentAway
            mesh.friendParts.forEachIndexed { friend, parts ->
                val guestSeat = if (sitting && command?.action == "coffee") plan.items.filter { it.kind in setOf("chair", "armchair", "sofa") && (P(it.x.toDouble(), it.y.toDouble()) - current).len > 400.0 }.minByOrNull { (P(it.x.toDouble(), it.y.toDouble()) - current).len } else null
                val visible = social && (dancing || friend == 0 && guestSeat != null)
                val arrival = ((seconds - duration - friend * .7) / 2.0).coerceIn(0.0, 1.0)
                val angle = friend * 2.0 * Math.PI / 3.0
                val radius = 1.0 + (1.0 - arrival) * 1.5
                val fx = if (guestSeat != null) guestSeat.x / 1000f else (current.x / 1000 + kotlin.math.cos(angle) * radius).toFloat()
                val fz = if (guestSeat != null) guestSeat.y / 1000f else (current.y / 1000 + kotlin.math.sin(angle) * radius).toFloat()
                parts.forEachIndexed { index, range -> for (v in range) {
                    val k = v * Mesh.STRIDE
                    val sway = if (dancing) (sin(seconds * 4 + friend) * .08).toFloat() else 0f
                    buffer.put(k, fx + mesh.data[k] - (a.x / 1000).toFloat() + sway)
                    val friendY = mesh.data[k + 1] + 5f
                    val legHeight = friendY - base
                    val seatedY = if (index < 2) base + if (legHeight > .38f) .48f else .10f + legHeight else friendY - .27f
                    val seatedZ = if (index < 2) if (legHeight > .38f) .75f - legHeight else .37f else 0f
                    buffer.put(k + 1, if (visible) if (guestSeat != null) seatedY else friendY + if (dancing) (kotlin.math.abs(sin(seconds * 5 + friend)) * .06).toFloat() else 0f else base - 5f)
                    buffer.put(k + 2, fz + mesh.data[k + 2] - (a.y / 1000).toFloat() + if (guestSeat != null) seatedZ else if (index < 2 && arrival < 1) (sin(seconds * 8 + index) * .08).toFloat() else 0f)
                } }
            }
            // the watering can: carried to the tree, then tipped while the water pours out
            val watering = command?.action == "water"
            val pouring = watering && acting
            mesh.wateringCan?.let { range ->
                for (v in range) {
                    val k = v * Mesh.STRIDE
                    if (!watering) { buffer.put(k, (current.x / 1000).toFloat()); buffer.put(k + 1, base - 5f); buffer.put(k + 2, (current.y / 1000).toFloat()); continue }
                    var lx = mesh.data[k] - (a.x / 1000).toFloat()
                    var lz = mesh.data[k + 2] - (a.y / 1000).toFloat()
                    var y = mesh.data[k + 1]
                    if (pouring) { val tip = .55f; val cy = base + .7f; val cz = .15f; val dy = y - cy; val dz = lz - cz
                        y = cy + dy * cos(tip) - dz * sin(tip); lz = cz + dy * sin(tip) + dz * cos(tip) }
                    val rotatedX = lx * ca + lz * sa
                    val rotatedZ = -lx * sa + lz * ca
                    buffer.put(k, (current.x / 1000).toFloat() + rotatedX); buffer.put(k + 1, y + bob); buffer.put(k + 2, (current.y / 1000).toFloat() + rotatedZ)
                }
            }
            mesh.waterDrops?.let { range ->
                val per = (range.last - range.first + 1) / 8
                for (v in range) {
                    val k = v * Mesh.STRIDE
                    if (!pouring || per <= 0) { buffer.put(k, (current.x / 1000).toFloat()); buffer.put(k + 1, base - 5f); buffer.put(k + 2, (current.y / 1000).toFloat()); continue }
                    val i = (v - range.first) / per
                    val phase = ((seconds * 1.6 + i / 8.0) % 1.0).toFloat()
                    val lx = mesh.data[k] - (a.x / 1000).toFloat()
                    val lz = mesh.data[k + 2] - (a.y / 1000).toFloat() + phase * .18f
                    val rotatedX = lx * ca + lz * sa
                    val rotatedZ = -lx * sa + lz * ca
                    buffer.put(k, (current.x / 1000).toFloat() + rotatedX)
                    buffer.put(k + 1, mesh.data[k + 1] - .1f - phase * phase * .6f)
                    buffer.put(k + 2, (current.y / 1000).toFloat() + rotatedZ)
                }
            }
            mesh.feedingFood?.let { range ->
                val bowl = command?.objectAt
                val progress = ((seconds - duration) / 3.5).coerceIn(0.0, 1.0)
                for (v in range) {
                    val k = v * Mesh.STRIDE
                    val lx = mesh.data[k] - (a.x / 1000).toFloat()
                    val lz = mesh.data[k + 2] - (a.y / 1000).toFloat()
                    val show = feedingDog && bowl != null
                    val x = if (show) current.x + (bowl!!.x - current.x) * progress else current.x
                    val z = if (show) current.y + (bowl!!.y - current.y) * progress else current.y
                    buffer.put(k, (x / 1000).toFloat() + lx)
                    buffer.put(k + 1, if (show) mesh.groundY + .08f + (1.0 - progress).toFloat() * .68f + (mesh.data[k + 1] - base) else base - 5f)
                    buffer.put(k + 2, (z / 1000).toFloat() + lz)
                }
            }
            mesh.petParts.forEachIndexed { pet, ranges ->
                animateCat(pet, ranges, current, a); return@forEachIndexed
                val visible = if (pet == 0) showDog else showCat
                val waitingDog = pet == 0 && command?.action == "feed_dog" && notifiedCommand !== command
                val feeding = (pet == 0 && dogEating) || (pet == 1 && feedingPet == pet && android.os.SystemClock.elapsedRealtime() < feedingUntil)
                ranges.forEachIndexed { part, range ->
                    for (v in range) {
                        val k = v * Mesh.STRIDE
                        val hidden = !visible || part == ranges.lastIndex && !feeding && !(pet == 0 && (dogHungry || waitingDog))
                        val px = mesh.data[k] - (a.x / 1000).toFloat()
                        val pz = mesh.data[k + 2] - (a.y / 1000).toFloat()
                        val door = exteriorDoor
                        val dogOutside = pet == 0 && door != null
                        val elapsed = android.os.SystemClock.elapsedRealtime() / 1000.0
                        val transition = ((android.os.SystemClock.elapsedRealtime() - hungerChangedAt) / 5000.0).coerceIn(0.0, 1.0)
                        val roam = if (feeding || waitingDog) 0.0 else if (dogHungry) 1.0 - transition else transition
                        val radius = roam * (1000.0 + 400.0 * sin(elapsed * .35))
                        val lateral = roam * 1000.0 * sin(elapsed * .55)
                        val dogX = if (dogOutside) (door!!.first.x + door.second.x * radius - door.second.y * lateral) / 1000.0 else current.x / 1000.0
                        val dogZ = if (dogOutside) (door!!.first.y + door.second.y * radius + door.second.x * lateral) / 1000.0 else current.y / 1000.0
                        buffer.put(k, if (hidden || pet == 0 && door == null) (current.x / 1000).toFloat() else (dogX + if (pet == 0) (px + .8) * 1.35 else px.toDouble()).toFloat())
                        buffer.put(k + 1, if (hidden || pet == 0 && door == null) base - 5f else mesh.data[k + 1] + (if (pet == 0) mesh.groundY - base + .03f else 0f) + if (feeding && part == 1) (sin(elapsed * 7) * .045).toFloat() else if (pet == 0 && !dogHungry && !feeding && part in 2..5) (kotlin.math.abs(sin(elapsed * 8 + part * 3.14)) * .10).toFloat() else 0f)
                        buffer.put(k + 2, if (hidden || pet == 0 && door == null) (current.y / 1000).toFloat() else (dogZ + if (pet == 0) pz * 1.35 else pz.toDouble()).toFloat())
                    }
                }
            }
            mesh.residentDoors.forEach { door ->
                val distance = (current - door.hinge).len
                val factor = ((distance - 800.0) / 500.0).coerceIn(0.0, 1.0)
                val turn = door.turnToClosed * factor
                val c = cos(turn).toFloat(); val sn = sin(turn).toFloat()
                val hx = (door.hinge.x / 1000).toFloat(); val hz = (door.hinge.y / 1000).toFloat()
                for (v in door.vertices) {
                    val k = v * Mesh.STRIDE
                    val x = mesh.data[k] - hx; val z = mesh.data[k + 2] - hz
                    buffer.put(k, hx + x * c - z * sn); buffer.put(k + 2, hz + x * sn + z * c)
                    buffer.put(k + 3, mesh.data[k + 3] * c - mesh.data[k + 5] * sn)
                    buffer.put(k + 5, mesh.data[k + 3] * sn + mesh.data[k + 5] * c)
                }
            }
            if (followResident && !inside) follow(P(a.x + dx * 1000, a.y + dz * 1000))
            if (command != null && !moving && !acting && notifiedCommand !== command) {
                notifiedCommand = command
                mainHandler.post { if (residentCommand === command) onActionComplete?.invoke(command.action) }
            }
        }
        val ghostOn = ghost && !inside
        val proj = FloatArray(16); val viewM = FloatArray(16); val mvp = FloatArray(16)
        val eye: FloatArray
        if (inside) {
            Matrix.perspectiveM(proj, 0, fov, aspect, 0.05f, 300f)
            val y = Math.toRadians(lookYaw.toDouble()); val p = Math.toRadians(lookPitch.toDouble())
            val eh = base + 1.6f
            eye = floatArrayOf(eyeX, eh, eyeZ)
            Matrix.setLookAtM(viewM, 0, eyeX, eh, eyeZ,
                eyeX - (sin(y) * cos(p)).toFloat(), eh + sin(p).toFloat(), eyeZ - (cos(y) * cos(p)).toFloat(), 0f, 1f, 0f)
        } else {
            Matrix.perspectiveM(proj, 0, 45f, aspect, 0.2f, 600f)
            val y = Math.toRadians(yaw.toDouble()); val p = Math.toRadians(pitch.toDouble())
            val ex = tx + dist * (cos(p) * sin(y)).toFloat()
            val ey = base + dist * sin(p).toFloat()
            val ez = tz + dist * (cos(p) * cos(y)).toFloat()
            eye = floatArrayOf(ex, ey, ez)
            Matrix.setLookAtM(viewM, 0, ex, ey, ez, tx, base, tz, 0f, 1f, 0f)
        }
        Matrix.multiplyMM(mvp, 0, proj, 0, viewM, 0)
        lastMvp = mvp
        if (photosChanged) loadPhotos()
        // with photos round the plot the ground is theirs: the plain ground under them grey, not grass
        run {
            val c = if (weatherSnow) 0xE8EEF0 else if (photoTex.any { it != 0 }) 0x8F8D88 else 0x9DB58E
            for (k in 0 until mesh.groundCount) {
                val o = k * Mesh.STRIDE + 6
                buffer.put(o, (c shr 16 and 255) / 255f); buffer.put(o + 1, (c shr 8 and 255) / 255f); buffer.put(o + 2, (c and 255) / 255f)
            }
        }
        val count = if (inside) mesh.vertexCount else mesh.openCount

        // 1. Shadow map from the sun.
        val sd = sunDir()
        val cx = (mesh.minX + mesh.maxX) / 2; val cz = (mesh.minZ + mesh.maxZ) / 2
        val r = max(mesh.maxX - mesh.minX, mesh.maxZ - mesh.minZ) / 2 + 3f
        val lp = FloatArray(16); val lv = FloatArray(16); val light = FloatArray(16)
        Matrix.orthoM(lp, 0, -r, r, -r, r, 0.1f, 4 * r + 20f)
        Matrix.setLookAtM(lv, 0, cx + sd[0] * (2 * r + 8), sd[1] * (2 * r + 8), cz + sd[2] * (2 * r + 8), cx, 0f, cz, 0f, 1f, 0f)
        Matrix.multiplyMM(light, 0, lp, 0, lv, 0)
        if (shadows) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, shadowFbo)
            GLES20.glViewport(0, 0, SHADOW_SIZE, SHADOW_SIZE)
            GLES20.glClearColor(1f, 1f, 1f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
            GLES20.glUseProgram(shadowProgram)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(shadowProgram, "uMvp"), 1, false, light, 0)
            cutUniforms(shadowProgram, eye)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(shadowProgram, "uGhost"), if (ghostOn) 1f else 0f)
            attribs()
            // The ground (first 6 vertices) casts nothing.
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 6, count - 6)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, width, height)
        }

        // 2. The scene.
        val day = sd[1].coerceIn(0f, 1f)
        if (weatherNight) GLES20.glClearColor(0.07f, 0.10f, 0.18f, 1f)
        else if (weatherCloudy) GLES20.glClearColor(0.56f, 0.61f, 0.65f, 1f)
        else GLES20.glClearColor(0.62f + 0.18f * day, 0.74f + 0.14f * day, 0.86f + 0.09f * day, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glUseProgram(program)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uMvp"), 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uLight"), 1, false, light, 0)
        GLES20.glUniform3f(GLES20.glGetUniformLocation(program, "uSun"), sd[0], sd[1], sd[2])
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uSunStrength"), 0.15f + 0.42f * kotlin.math.sqrt(day))
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uAmbient"), if (inside) (if (lightsOn) 0.5f else 0.42f) else 0.6f)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uShadows"), if (shadows) 1f else 0f)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uGlow"), if (inside) 1f else 0f)
        val ln = lens
        GLES20.glUniform3f(GLES20.glGetUniformLocation(program, "uLens"), ln?.get(0) ?: 0f, ln?.get(1) ?: 0f, ln?.get(2) ?: 0f)
        cutUniforms(program, eye)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, shadowTex)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uShadowMap"), 0)
        // Lamps, nearest to the eye first; only inside, and only while they are on.
        val lamps = if (inside) mesh.lights.sortedBy { (it.x - eye[0]) * (it.x - eye[0]) + (it.z - eye[2]) * (it.z - eye[2]) }.take(MAX_LAMPS) else emptyList()
        val lpos = FloatArray(MAX_LAMPS * 4)
        val levels = FloatArray(MAX_LAMPS)
        val ids = FloatArray(MAX_LAMPS)
        lamps.forEachIndexed { i, l ->
            val target = if (lightsOn && (l.switchId == null || switches[l.switchId] != false) && residentLamps?.contains(l.id) != false) 1f else 0f
            val key = l.switchId ?: -l.hashCode()
            val now = (switchLevels[key] ?: 1f) + (target - (switchLevels[key] ?: 1f)) * 0.1f
            switchLevels[key] = now
            lpos[i * 4] = l.x; lpos[i * 4 + 1] = l.y; lpos[i * 4 + 2] = l.z; lpos[i * 4 + 3] = (l.room + 1) + l.watts.coerceIn(1, 999) * 10000f
            levels[i] = now
            ids[i] = l.id.toFloat()
        }
        GLES20.glUniform4fv(GLES20.glGetUniformLocation(program, "uLamps"), MAX_LAMPS, lpos, 0)
        GLES20.glUniform1fv(GLES20.glGetUniformLocation(program, "uLampLevels"), MAX_LAMPS, levels, 0)
        GLES20.glUniform1fv(GLES20.glGetUniformLocation(program, "uLampIds"), MAX_LAMPS, ids, 0)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uLampCount"), lamps.size)
        attribs()
        val ghostLoc = GLES20.glGetUniformLocation(program, "uGhost")
        GLES20.glUniform1f(ghostLoc, if (ghostOn) 1f else 0f)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, count)
        if (ghostOn) {
            // the outer walls last, see-through, over what is inside
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glDepthMask(false)
            GLES20.glUniform1f(ghostLoc, 2f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, count)
            GLES20.glDepthMask(true)
            GLES20.glDisable(GLES20.GL_BLEND)
        }
        if (!inside) drawPhotos(mvp, eye)
    }

    private companion object {
        const val PHOTO_VS = """
            uniform mat4 uMvp; attribute vec3 aPos; attribute vec2 aUv; attribute float aA; varying vec2 vUv; varying float vA;
            void main() { gl_Position = uMvp * vec4(aPos, 1.0); vUv = aUv; vA = aA; }"""
        const val PHOTO_FS = """
            precision mediump float; uniform sampler2D uTex; varying vec2 vUv; varying float vA;
            void main() { gl_FragColor = vec4(texture2D(uTex, vUv).rgb, vA); }"""
        const val SHADOW_SIZE = 2048
        const val MAX_LAMPS = 12

        /** Lowers a wall vertex when its wall stands between the camera and the middle of the plan. */
        const val CUT = """
            uniform vec4 uCut; uniform vec2 uCutOn;
            attribute vec3 aPos; attribute vec3 aNormal; attribute vec3 aColor; attribute vec4 aExtra;
            // aExtra.z is the kind plus ten times the storey's base height in decimetres.
            float kindOf() { return aExtra.z - floor(aExtra.z / 10.0 + 0.001) * 10.0; }
            vec3 cutPos() {
                vec3 p = aPos;
                float k = kindOf();
                // every storey shown is cut, each to a metre over its own floor
                if (uCutOn.x > 0.5 && (abs(k - 1.0) < 0.5 || abs(k - 4.0) < 0.5)) {
                    float d = dot(aExtra.xy - uCut.xy, uCut.zw);
                    if (d > 0.3) p.y = min(p.y, floor(aExtra.z / 10.0 + 0.001) / 10.0 + 1.0);
                }
                return p;
            }"""

        const val SHADOW_VS = CUT + """
            uniform mat4 uMvp;
            varying float vDepth; varying float vKind;
            void main() { gl_Position = uMvp * vec4(cutPos(), 1.0); vDepth = gl_Position.z / gl_Position.w * 0.5 + 0.5; vKind = kindOf(); }"""
        const val SHADOW_FS = """
            precision highp float;
            varying float vDepth; varying float vKind;
            uniform float uGhost;
            void main() {
                if (uGhost > 0.5 && (abs(vKind - 4.0) < 0.5 || abs(vKind - 3.0) < 0.5)) discard;  // faint walls cast no shadow
                vec4 e = fract(vec4(1.0, 255.0, 65025.0, 16581375.0) * vDepth);
                e -= e.yzww * vec4(1.0 / 255.0, 1.0 / 255.0, 1.0 / 255.0, 0.0);
                gl_FragColor = e;
            }"""

        const val VS = CUT + """
            uniform mat4 uMvp; uniform mat4 uLight;
            varying vec3 vColor; varying vec3 vNormal; varying vec3 vPos; varying vec4 vShadow; varying float vRoom; varying float vKind; varying float vTag;
            void main() {
                vec3 p = cutPos();
                vColor = aColor; vNormal = aNormal; vPos = p; vRoom = aExtra.w; vKind = kindOf(); vTag = aExtra.x;
                vShadow = uLight * vec4(p + aNormal * 0.02, 1.0);
                gl_Position = uMvp * vec4(p, 1.0);
            }"""
        const val FS = """
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            uniform vec3 uSun; uniform float uSunStrength; uniform float uAmbient; uniform float uShadows; uniform float uGlow;
            uniform vec3 uLens; uniform float uGhost;
            uniform sampler2D uShadowMap;
            uniform vec4 uLamps[12]; uniform float uLampLevels[12]; uniform float uLampIds[12]; uniform int uLampCount;
            varying vec3 vColor; varying vec3 vNormal; varying vec3 vPos; varying vec4 vShadow; varying float vRoom; varying float vKind; varying float vTag;
            float unpack(vec4 c) { return dot(c, vec4(1.0, 1.0 / 255.0, 1.0 / 65025.0, 1.0 / 16581375.0)); }
            float lit() {
                if (uShadows < 0.5) return 1.0;
                vec3 s = vShadow.xyz / vShadow.w * 0.5 + 0.5;
                if (s.x < 0.0 || s.x > 1.0 || s.y < 0.0 || s.y > 1.0) return 1.0;
                float sum = 0.0;
                for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) {
                    float d = unpack(texture2D(uShadowMap, s.xy + vec2(float(i), float(j)) / 2048.0));
                    sum += s.z - 0.0015 > d ? 0.0 : 1.0;
                }
                return sum / 9.0;
            }
            void main() {
                // faint outer walls: left out of the first pass, drawn alone in the second
                // (from outside, the roofs are faint too: the ceilings are not drawn there)
                bool outer = abs(vKind - 4.0) < 0.5 || abs(vKind - 3.0) < 0.5;
                if (uGhost > 0.5 && uGhost < 1.5 && outer) discard;
                if (uGhost > 1.5 && !outer) discard;
                // the X-ray lens: walls (1), roofs and ceilings (3) are not drawn inside it
                if (uLens.z > 0.0 && (abs(vKind - 1.0) < 0.5 || abs(vKind - 3.0) < 0.5 || abs(vKind - 4.0) < 0.5) && distance(gl_FragCoord.xy, uLens.xy) < uLens.z) discard;
                vec3 n = normalize(vNormal);
                float sun = max(dot(n, normalize(uSun)), 0.0) * uSunStrength * lit();
                float sky = uAmbient * (0.8 + 0.2 * n.y);
                vec3 light = vec3(sky) + vec3(1.0, 0.97, 0.9) * sun;
                for (int i = 0; i < 12; i++) {
                    if (i >= uLampCount) break;
                    vec4 l = uLamps[i];
                    float w = floor(l.w / 10000.0);
                    if (abs(l.w - w * 10000.0 - (vRoom + 1.0)) > 0.5) continue;  // a lamp lights its own room only
                    vec3 d = l.xyz - vPos;
                    float k = 1.0 / (1.0 + 0.35 * dot(d, d));
                    light += vec3(1.0, 0.85, 0.65) * uLampLevels[i] * (w / 12.0) * k * (0.35 + 0.65 * max(dot(n, normalize(d)), 0.0));
                }
                if (abs(vKind - 2.0) < 0.5 && uGlow > 0.5) {
                    float glow = 0.0;
                    for (int i = 0; i < 12; i++) { if (i >= uLampCount) break; if (abs(vTag - uLampIds[i]) < 0.5) glow = uLampLevels[i]; }
                    gl_FragColor = vec4(mix(vColor * light, vec3(1.0, 0.95, 0.8), glow), 1.0); return;
                }
                gl_FragColor = vec4(min(vColor * light, vec3(1.0)), uGhost > 1.5 ? 0.1 : 1.0);
            }"""
    }
}

/** Photos of the plot's four sides, kept with the plan: what is seen looking north, east, south and west. */
object SidePhotos {
    fun file(context: Context, planId: String, side: Int) = java.io.File(java.io.File(context.filesDir, "photos").apply { mkdirs() }, "$planId-$side.jpg")
    /** The photo of [side], made small enough for the 3D view; null when there is none. */
    fun bitmap(context: Context, planId: String, side: Int): android.graphics.Bitmap? {
        val f = file(context, planId, side)
        if (!f.isFile) return null
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(f.absolutePath, o)
        var k = 1; while (maxOf(o.outWidth, o.outHeight) / k > 1024) k *= 2
        return android.graphics.BitmapFactory.decodeFile(f.absolutePath, android.graphics.BitmapFactory.Options().apply { inSampleSize = k })
    }
}

@Composable
private fun SidePhotosDialog(planId: String, onChanged: () -> Unit, onDismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var side by remember { mutableStateOf(0) }
    var tick by remember { mutableStateOf(0) }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching {
            context.contentResolver.openInputStream(uri)!!.use { input -> SidePhotos.file(context, planId, side).outputStream().use { input.copyTo(it) } }
            tick++; onChanged()
        }
    }
    val names = listOf(R.string.north, R.string.east, R.string.south, R.string.west)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("📷 " + stringResource(R.string.side_photos)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.side_photos_about), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for (i in 0 until 4) {
                    val bm = remember(tick, i) { SidePhotos.bitmap(context, planId, i) }
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(listOf("N", "E", "S", "W")[i] + " · " + stringResource(names[i]), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        if (bm != null) androidx.compose.foundation.Image(bm.asImageBitmap(), null, Modifier.size(64.dp, 40.dp))
                        TextButton(onClick = { side = i; picker.launch(arrayOf("image/*")) }) { Text(stringResource(if (bm != null) R.string.replace_model else R.string.add_photo)) }
                        if (bm != null) IconButton(onClick = { SidePhotos.file(context, planId, i).delete(); tick++; onChanged() }) { Icon(Icons.Default.Delete, stringResource(R.string.delete)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
    )
}
