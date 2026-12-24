/*
 app/build.gradle.kts dependencies（另需啟用 Compose）：
   androidx.activity:activity-compose、androidx.compose.material3:material3
   androidx.navigation:navigation-compose、androidx.datastore:datastore-preferences
   androidx.lifecycle:lifecycle-viewmodel-compose
 AndroidManifest.xml 的 <manifest> 內加入（Android 11+ 語音需要）：
   <queries><intent><action android:name="android.intent.action.TTS_SERVICE"/></intent></queries>
*/
package com.example.youngqi

// 圖示：把 drawable-nodpi 資料夾放進 app/src/main/res/
import androidx.annotation.DrawableRes
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
// 照片功能需 minSdk 28；拍照使用系統相機，請勿在 Manifest 宣告 CAMERA 權限
import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

private val Context.store by preferencesDataStore("courage")
private val NAME = stringPreferencesKey("name")
private val LIKES = stringPreferencesKey("likes2")
private val SCENES = stringPreferencesKey("scenes")
private val TASKS = stringPreferencesKey("custom")
private val STARS = intPreferencesKey("stars")
private val GACHA = intPreferencesKey("gacha")

data class Profile(
    val name: String = "小明",
    val likes: List<Item> = defaultLikes,
    val tasks: String = "", // 照護者自訂任務
    val stars: Int = 0,
    val gacha: Int = 0,
    val scenes: List<Scene> = defaultScenes,
    val greet: List<Item> = defaultGreet,
    val medals: List<String> = emptyList(), // "2026-12|😄 微笑之心"
    val news: String = ""
)

// pic：表情符號、"ic:名稱"（內建圖示）或照片檔案路徑
data class Item(val pic: String, val label: String, val id: String = UUID.randomUUID().toString(), val say: String = "")
data class Scene(val title: String, val cards: List<Item>)

private val defaultGreet = listOf(
    Item("ic:wave", "哈囉！", say = "哈囉！我叫〇〇"), Item("ic:heart", "謝謝你"),
    Item("ic:shy", "有點害羞", say = "我有點害羞"), Item("ic:friends", "很高興認識你")
)
private val GREET = stringPreferencesKey("greet")
private val MONTH = stringPreferencesKey("month")
private val MEDALS = stringPreferencesKey("medals")
private val NEWS = stringPreferencesKey("news")
private const val HEART = "😄 微笑之心"
private const val MASTER = "🎁 扭蛋達人"
// 跨月時：頒發上次紀錄月份的勳章，再把次數歸零
private fun rollover(it: MutablePreferences) {
    val now = thisMonth()
    if (it[MONTH] == now) return
    it[MONTH]?.let { old ->
        val won = listOfNotNull(HEART.takeIf { _ -> (it[STARS] ?: 0) >= 30 }, MASTER.takeIf { _ -> (it[GACHA] ?: 0) >= 10 })
        it[MEDALS] = (listOfNotNull(it[MEDALS]) + won.map { n -> "$old|$n" }).filter { line -> line.isNotBlank() }.joinToString("\n")
        it[NEWS] = won.joinToString("\n")
    }
    it[MONTH] = now
    it[STARS] = 0
    it[GACHA] = 0
}
private fun thisMonth() = java.time.YearMonth.now().toString()
private val defaultLikes = listOf(Item("🎵", "小星星"), Item("🐶", "小狗"), Item("🔵", "藍色"), Item("🍮", "布丁"))
private val defaultScenes = listOf(
    Scene("在走廊遇到志工老師", listOf(Item("ic:wave", "老師好"), Item("😊", "笑一笑"), Item("ic:friends", "很高興認識你"), Item("ic:shy", "我有點害羞"))),
    Scene("午餐時有新同學坐旁邊", listOf(Item("ic:wave", "哈囉"), Item("🍱", "你喜歡吃什麼？"), Item("🪑", "一起坐吧"), Item("ic:shy", "我有點害羞"))),
    Scene("活動結束要跟來賓道別", listOf(Item("👋", "再見"), Item("ic:heart", "謝謝你"), Item("🌟", "下次再來"), Item("🤝", "很開心認識你")))
)
private fun itemsJson(list: List<Item>) = JSONArray(list.map { JSONObject().put("p", it.pic).put("l", it.label).put("s", it.say) })
private fun parseItems(a: JSONArray) = List(a.length()) { a.getJSONObject(it).let { o -> Item(o.getString("p"), o.getString("l"), say = o.optString("s")) } }
private fun scenesJson(list: List<Scene>) = JSONArray(list.map { JSONObject().put("t", it.title).put("c", itemsJson(it.cards)) })
private fun parseScenes(a: JSONArray) = List(a.length()) { a.getJSONObject(it).let { o -> Scene(o.getString("t"), parseItems(o.getJSONArray("c"))) } }

class CourageViewModel(app: Application) : AndroidViewModel(app) {
    private var tts: TextToSpeech? = null
    init { tts = TextToSpeech(app) { tts?.language = Locale.TAIWAN } }

    val profile = app.store.data.map {
        val d = Profile()
        Profile(it[NAME] ?: d.name, it[LIKES]?.let { j -> parseItems(JSONArray(j)) } ?: d.likes, it[TASKS] ?: d.tasks, if (it[MONTH] == thisMonth()) it[STARS] ?: 0 else 0,
            if (it[MONTH] == thisMonth()) it[GACHA] ?: 0 else 0,
            it[SCENES]?.let { j -> parseScenes(JSONArray(j)) } ?: d.scenes,
            it[GREET]?.let { j -> parseItems(JSONArray(j)) }  ?: d.greet,
            it[MEDALS]?.lines()?.filter { m -> m.isNotBlank() } ?: emptyList(),
            it[NEWS] ?: "")
    }.stateIn(viewModelScope, SharingStarted.Eagerly, Profile())

    private fun edit(block: (MutablePreferences) -> Unit) {
        viewModelScope.launch { getApplication<Application>().store.edit { block(it) } }
    }
    init { edit { rollover(it) } }
    fun clearNews() = edit { it[NEWS] = "" }
    fun say(text: String) { tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "say") }
    fun addStar(fromGacha: Boolean = false) = edit {
        rollover(it)
        it[STARS] = (it[STARS] ?: 0) + 1
        if (fromGacha) it[GACHA] = (it[GACHA] ?: 0) + 1
    }
    fun save(name: String, likes: List<Item>, tasks: String, scenes: List<Scene>, greet: List<Item>) = edit {
        it[GREET] = itemsJson(greet).toString()
        it[NAME] = name.ifBlank { "小明" }
        it[LIKES] = itemsJson(likes).toString()
        it[SCENES] = scenesJson(scenes).toString()
        it[TASKS] = tasks
    }
    private val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
    fun ding() { tone.startTone(ToneGenerator.TONE_PROP_ACK, 300) }
    override fun onCleared() { tts?.shutdown(); tone.release() }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { App() } }
    }
}

@Composable
fun App(vm: CourageViewModel = viewModel()) {
    val p by vm.profile.collectAsState()
    val nav = rememberNavController()
    if (p.news.isNotBlank()) AlertDialog(
        onDismissRequest = { vm.clearNews() },
        title = { Text("🏅 恭喜！頒發上個月的勳章") },
        text = { Text(p.news, fontSize = 24.sp) },
        confirmButton = { Button({ vm.clearNews() }) { Text("收下勳章") } }
    )
    var mood by remember { mutableIntStateOf(0) }
    val bg by animateColorAsState(listOf(Color(0xFFFFFBF1), Color(0xFFEEF6FC), Color(0xFFEFECF6))[mood], label = "bg")

    Scaffold(containerColor = bg, bottomBar = {
        NavigationBar {
            val current = nav.currentBackStackEntryAsState().value?.destination?.route
            listOf(Triple("home", R.drawable.ic_home, "打招呼"), Triple("practice", R.drawable.ic_practice, "練習室"), Triple("card", R.drawable.ic_card, "我的名片"))
                .forEach { (route, icon, label) ->
                    NavigationBarItem(current == route, { nav.navigate(route) { popUpTo("home"); launchSingleTop = true } },
                        icon = { Pic(icon, 32) }, label = { Text(label) })
                }
        }
    }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Pic(R.drawable.ic_mascot, 60)
                        Text("冰塊小夥伴", fontSize = 12.sp)
                    }
                    Column(Modifier.padding(start = 8.dp)) {
                        Text("勇氣小夥伴", fontSize = 28.sp, fontWeight = FontWeight.Bold)
                        Text("陪你勇敢打招呼", fontSize = 14.sp)
                    }
                }
                Text("🔒", fontSize = 30.sp, modifier = Modifier.pointerInput(Unit) {
                    detectTapGestures(onPress = {
                        // 按住超過 3 秒（逾時回傳 null）才進入
                        if (withTimeoutOrNull(3000) { tryAwaitRelease() } == null) nav.navigate("care")
                    })
                }.padding(12.dp))
            }
            NavHost(nav, "home") {
                composable("home") { Home(vm, p, mood) { mood = it } }
                composable("practice") { Practice(vm, p) }
                composable("card") { NameCard(vm, p) }
                composable("care") { Care(p) { n, l, t, sc, gr -> vm.save(n, l, t, sc, gr); nav.popBackStack() } }
            }
        }
    }
}

private fun spoken(card: String) = card.substringAfter(" ")

@Composable
fun Pic(@DrawableRes id: Int, size: Int) = Image(painterResource(id), null, Modifier.size(size.dp))

@Composable
fun PicCard(@DrawableRes icon: Int, label: String, fill: Long, edge: Long, modifier: Modifier, size: Int, onClick: () -> Unit) {
    Card(
        onClick = onClick, modifier = modifier, shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = Color(fill), contentColor = Color.Black),
        border = BorderStroke(4.dp, Color(edge))
    ) {
        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Pic(icon, size)
            Text(label, fontSize = if (size > 70) 20.sp else 13.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        }
    }
}

@Composable
fun Home(vm: CourageViewModel, p: Profile, mood: Int, onMood: (Int) -> Unit) {
    val hints = listOf("今天很想聊天", "可以慢慢認識", "先對我笑一笑就好")
    val weather = listOf(R.drawable.ic_sun to "太陽\n(想聊天)", R.drawable.ic_cloud to "多雲\n(慢慢認識)", R.drawable.ic_rain to "雨天\n(需要安靜)")
    var wave by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf(false) }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("今天的心情天氣", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            weather.forEachIndexed { i, (icon, label) ->
                PicCard(icon, label, if (mood == i) 0xFFFFF0B8 else 0xFFF7F3EA, if (mood == i) 0xFFFDD660 else 0xFFE8DDCF,
                    Modifier.weight(1f), 60) { onMood(i); vm.say(hints[i]) }
            }
        }
        Text("一鍵打招呼　🔊 語音播報", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        p.greet.chunked(2).forEachIndexed { row, pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEachIndexed { col, item ->
                    val n = (row * 2 + col) % 4
                    Card(
                        onClick = { vm.say(item.say.ifBlank { item.label }.replace("〇〇", p.name)); vm.addStar(); wave = true },
                        modifier = Modifier.weight(1f), shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(containerColor = Color(listOf(0xFFFFD45E, 0xFFE1F0FB, 0xFFFFCFC0, 0xFF98CF94)[n]), contentColor = Color.Black)
                    ) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            ItemPic(item.pic, 90)
                            Text(item.label, fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                        }
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        AnimatedVisibility(wave) {
            LaunchedEffect(Unit) { kotlinx.coroutines.delay(1500); wave = false }
            Pic(R.drawable.ic_wave, 64)
        }
        Text("雙人破冰扭蛋機", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Button({ open = true }, Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFD45E), contentColor = Color.Black)) {
            Pic(R.drawable.ic_gacha, 64)
            Column(Modifier.padding(start = 8.dp)) {
                Text("來轉扭蛋！雙人破冰任務", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text("和新朋友一起玩小任務", fontSize = 14.sp)
            }
        }
    }
    if (open) GachaDialog(vm, gachaPool(mood, p.tasks)) { open = false }
}

data class Gacha(val text: String, val options: List<String> = emptyList(), val countdown: Boolean = false)

// 1–4：螢幕二選一（不需肢體互動）
private val screenTasks = listOf(
    Gacha("一起選最好喝的飲料", listOf("🧋 珍珠奶茶", "🧃 蘋果汁")),
    Gacha("你比較喜歡哪個動物？", listOf("🐶 小狗", "🐱 小貓")),
    Gacha("一起選一個喜歡的顏色", listOf("🔵 藍色", "🟡 黃色")),
    Gacha("一起選一個點心", listOf("🍰 蛋糕", "🍓 水果"))
)
// 5–10：肢體小任務與觀察表達
private val activeTasks = listOf(
    Gacha("空中擊掌：對著空氣拍手喊「耶！」，也可以輕輕碰拳頭"),
    Gacha("對著對方比出大愛心或手指愛心"),
    Gacha("不說話，用動作比一個喜歡的動物，讓對方猜"),
    Gacha("同步比讚：倒數後一起比出大大的讚", countdown = true),
    Gacha("找找看，兩人身上有沒有一樣的顏色"),
    Gacha("一起選一個表情，做出同款鬼臉", listOf("😊 笑臉", "😝 吐舌頭", "😲 驚訝"))
)

// mood：0 太陽、1 多雲、2 需要安靜
fun gachaPool(mood: Int, custom: String): List<Gacha> =
    if (mood == 2) screenTasks
    else screenTasks + activeTasks + custom.lines().filter { it.isNotBlank() }.map { Gacha(it) }

@Composable
fun GachaDialog(vm: CourageViewModel, pool: List<Gacha>, close: () -> Unit) {
    var spins by remember { mutableIntStateOf(0) }
    var task by remember { mutableStateOf<Gacha?>(null) }
    var last by remember { mutableStateOf("") }
    var pick by remember { mutableStateOf("") }
    var counting by remember { mutableStateOf(false) }
    var count by remember { mutableStateOf("") }
    val angle by animateFloatAsState(spins * 720f, tween(900), label = "spin") {
        task = pool.filter { it.text != last }.random().also { last = it.text; vm.say(it.text) }
    }
    LaunchedEffect(Unit) { spins++ }
    LaunchedEffect(counting) {
        if (counting) for (step in listOf("3", "2", "1", "讚 👍")) {
            count = step
            vm.say(step)
            kotlinx.coroutines.delay(1000)
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(task?.text ?: "扭蛋轉動中…") },
        text = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("🔮", fontSize = 72.sp, modifier = Modifier.rotate(angle))
                task?.options?.forEach {
                    OutlinedButton({ pick = it; vm.say("我選" + spoken(it)) }, Modifier.fillMaxWidth()) {
                        Text(if (pick == it) "✅ $it" else it, fontSize = 24.sp)
                    }
                }
                if (task?.countdown == true) {
                    if (count.isEmpty()) Button({ counting = true }) { Text("開始倒數") }
                    else Text(count, fontSize = 48.sp)
                }
            }
        },
        confirmButton = {
            Button(
                { vm.addStar(fromGacha = true); vm.ding(); vm.say("太棒了"); close() },
                enabled = task != null && (task?.countdown != true || count == "讚 👍")
            ) { Text("完成囉！") }
        },
        dismissButton = {
            Row {
                TextButton(close) { Text("先休息") }
                TextButton(
                    { task = null; pick = ""; count = ""; counting = false; spins++ },
                    enabled = task != null
                ) { Text("換一顆") }
            }
        }
    )
}

@Composable
fun ItemPic(pic: String, size: Int = 80) {
    val icons = mapOf("ic:wave" to R.drawable.ic_wave, "ic:heart" to R.drawable.ic_heart,
        "ic:shy" to R.drawable.ic_shy, "ic:friends" to R.drawable.ic_friends)
    val photo = remember(pic) { if (pic.startsWith("/")) BitmapFactory.decodeFile(pic)?.asImageBitmap() else null }
    val icon = icons[pic]
    when {
        photo != null -> Image(photo, null, Modifier.size(size.dp), contentScale = ContentScale.Crop)
        icon != null -> Pic(icon, size)
        else -> Text(pic, fontSize = (size * 0.7f).sp)
    }
}

@Composable
fun ItemGrid(list: List<Item>, modifier: Modifier = Modifier, onClick: (Item) -> Unit) {
    LazyVerticalGrid(GridCells.Fixed(2), modifier,
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items(list, key = { it.id }) { item ->
            Card(onClick = { onClick(item) }) {
                Column(Modifier.fillMaxWidth().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    ItemPic(item.pic)
                    Text(item.label, fontSize = 20.sp, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
fun Practice(vm: CourageViewModel, p: Profile) {
    var i by remember { mutableIntStateOf(0) }
    val scene = p.scenes[i % p.scenes.size]
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("${scene.title}，你想說什麼？", fontSize = 22.sp)
        ItemGrid(scene.cards, Modifier.weight(1f)) { vm.say(it.label); vm.addStar() }
        OutlinedButton({ i++ }) { Text("換個情境") }
        Text("⭐ 本月 ${p.stars} 顆（每月重新累積）", fontSize = 18.sp)
        Text("😄 微笑之心 " + if (p.stars >= 30) "已達標！" else "${p.stars}/30", fontSize = 18.sp)
        Text("🎁 扭蛋達人 " + if (p.gacha >= 10) "已達標！" else "${p.gacha}/10", fontSize = 18.sp)
    }
}

@Composable
fun NameCard(vm: CourageViewModel, p: Profile) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("${p.name}喜歡的東西", fontSize = 22.sp)
        ItemGrid(p.likes, Modifier.weight(1f)) { vm.say("我最喜歡" + it.label) }
        Text("🏅 勳章累積", fontSize = 22.sp)
        Text(listOf(HEART, MASTER).joinToString("　") { n -> "$n ${p.medals.count { it.endsWith(n) }} 枚" }, fontSize = 18.sp)
        Column(Modifier.heightIn(max = 140.dp).verticalScroll(rememberScrollState())) {
            if (p.medals.isEmpty()) Text("下個月 1 日會頒發本月達成的勳章。")
            p.medals.reversed().forEach { Text(it.replace("|", "　")) }
        }
    }
}

private fun savePhoto(context: Context, bitmap: Bitmap): String {
    val file = File(context.filesDir, "pic_${UUID.randomUUID()}.jpg")
    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
    return file.absolutePath
}

@Composable
fun ItemEditor(item: Item, showSay: Boolean, onChange: (Item) -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) runCatching {
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
                d.setTargetSampleSize(maxOf(1, maxOf(info.size.width, info.size.height) / 480))
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            onChange(item.copy(pic = savePhoto(context, bitmap)))
        }
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap != null) onChange(item.copy(pic = savePhoto(context, bitmap)))
    }
    Card {
        Column(Modifier.fillMaxWidth().padding(8.dp)) {
            ItemPic(item.pic, 64)
            OutlinedTextField(item.label, { onChange(item.copy(label = it)) }, label = { Text("文字") })
            if (showSay) OutlinedTextField(item.say, { onChange(item.copy(say = it)) }, label = { Text("語音內容（〇〇代表姓名）") })
            val isEmoji = !item.pic.startsWith("/") && !item.pic.startsWith("ic:")
            OutlinedTextField(if (isEmoji) item.pic else "", { onChange(item.copy(pic = it)) }, label = { Text("表情圖示") })
            Row {
                TextButton({ picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text("上傳照片") }
                TextButton({ camera.launch(null) }) { Text("拍照") }
                TextButton(onDelete) { Text("刪除") }
            }
        }
    }
}

@Composable
fun Care(p: Profile, onSave: (String, List<Item>, String, List<Scene>, List<Item>) -> Unit) {
    var name by remember(p) { mutableStateOf(p.name) }
    var greet by remember(p) { mutableStateOf(p.greet) }
    var likes by remember(p) { mutableStateOf(p.likes) }
    var tasks by remember(p) { mutableStateOf(p.tasks) }
    var scenes by remember(p) { mutableStateOf(p.scenes) }
    var g by remember { mutableIntStateOf(-1) } // -2 是打招呼首頁，-1 是名片，其餘是情境編號
    val list = if (g == -2) greet else if (g < 0) likes else scenes[g].cards
    fun update(new: List<Item>) {
        if (g == -2) greet = new
        else if (g < 0) likes = new
        else scenes = scenes.mapIndexed { i, s -> if (i == g) s.copy(cards = new) else s }
    }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("照護者模式", fontSize = 22.sp)
        OutlinedTextField(name, { name = it }, label = { Text("住民姓名") })
        OutlinedTextField(tasks, { tasks = it }, label = { Text("自訂任務（一行一個，雨天不抽）") }, minLines = 2)
        FilterChip(g == -2, { g = -2 }, label = { Text("打招呼首頁") })
        FilterChip(g == -1, { g = -1 }, label = { Text("我的名片") })
        scenes.forEachIndexed { i, s -> FilterChip(g == i, { g = i }, label = { Text("練習：${s.title}") }) }
        OutlinedButton({ scenes = scenes + Scene("新情境", listOf(Item("ic:wave", "哈囉"))); g = scenes.lastIndex }) { Text("＋新增情境") }
        if (g >= 0) {
            OutlinedTextField(scenes[g].title, { t -> scenes = scenes.mapIndexed { i, s -> if (i == g) s.copy(title = t) else s } },
                label = { Text("情境名稱") })
            TextButton({ val old = g; g = -1; scenes = scenes.filterIndexed { i, _ -> i != old } }, enabled = scenes.size > 1) { Text("刪除這個情境") }
        }
        list.forEach { item ->
            key(item.id) {
                ItemEditor(item, g == -2, { new -> update(list.map { if (it.id == new.id) new else it }) },
                    { if (list.size > 1) update(list - item) })
            }
        }
        OutlinedButton({ update(list + Item("⭐", "")) }) { Text("＋新增圖卡") }
        Button({ onSave(name, likes, tasks, scenes, greet) }) { Text("儲存") }
    }
}