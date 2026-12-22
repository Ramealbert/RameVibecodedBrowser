package com.example.carouselbrowser

/*
 * Screens.kt: the app shell and the secondary screens.
 *
 *  - App(): chooses between the page view, the tab view, settings, history and import.
 *  - Settings and its dialogs (search engine, translation, rotation, backups, site exceptions).
 *  - RecentlyClosedSheet and the undo notice.
 *  - Helpers shared by the cards: swipeToClose, rememberThumb, rememberFavicon, and entriesOf() which turns the
 *    tabs and groups into the list of carousel cards.
 */

import android.app.Activity
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import kotlinx.coroutines.delay
import android.graphics.Bitmap
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.UnfoldLess
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.absoluteValue
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun accentOf(g: TabGroup?) = g?.color ?: ThemeHolder.accent

internal sealed interface Entry { val key: Long }
internal class TabEntry(val tab: Tab) : Entry { override val key: Long get() = tab.id }
internal class GroupEntry(val group: TabGroup, val tabs: List<Tab>) : Entry { override val key: Long get() = group.id }

/** Top-level carousel: ungrouped tabs and group cards, in the order they first appear. */
internal fun entriesOf(s: BrowserState): List<Entry> {
    val out = ArrayList<Entry>()
    val seen = HashSet<Long>()
    for (t in s.tabs) {
        val gid = t.groupId
        val grp = if (gid == null) null else s.groups.firstOrNull { it.id == gid }
        when {
            grp == null -> out.add(TabEntry(t))
            seen.add(grp.id) -> out.add(GroupEntry(grp, s.tabs.filter { it.groupId == grp.id }))
        }
    }
    s.groups.filter { it.id !in seen }.forEach { out.add(GroupEntry(it, emptyList())) }
    return out
}

@Composable
fun rememberThumb(s: BrowserState, tab: Tab, small: Boolean = false): Bitmap? =
    produceState(
        tab.thumbnail ?: (if (small) s.cachedSmall(tab.id) else s.cachedThumb(tab.id)),
        tab.id, tab.thumbnail, small
    ) {
        value = tab.thumbnail ?: withContext(Dispatchers.IO) { if (small) s.loadSmall(tab.id) else s.loadThumb(tab.id) }
    }.value

@Composable
fun rememberFavicon(s: BrowserState, url: String): Bitmap? {
    val host = hostOf(url)
    return produceState(s.cachedFavicon(host), host, s.faviconVersion) {
        value = s.cachedFavicon(host) ?: withContext(Dispatchers.IO) { s.loadFavicon(host) }
    }.value
}

@Composable
internal fun Modifier.swipeToClose(key: Any, fly: Boolean = true, onClose: () -> Unit): Modifier {
    val offY = remember(key) { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val close by rememberUpdatedState(onClose)
    // pointer input first, so the finger is tracked in a frame that does not move with the card
    return this
        .pointerInput(key) {
            val tracker = VelocityTracker()
            detectVerticalDragGestures(
                onDragStart = { tracker.resetTracking() },
                onDragEnd = {
                    // closes only on a clear move: half the card's height, or a quick swipe up that has gone a fair way
                    val v = tracker.calculateVelocity().y
                    val half = size.height * 0.5f
                    val clear = offY.value < -half || (v < -2200f && offY.value < -size.height * 0.18f)
                    if (clear) scope.launch {
                        if (fly) { offY.animateTo(-1400f, tween(180)); close() }
                        else { offY.animateTo(0f, spring(stiffness = Spring.StiffnessMedium)); close() } // the card stays; the action asks first
                    }
                    else scope.launch { offY.animateTo(0f, spring(stiffness = Spring.StiffnessMedium)) }
                },
                onDragCancel = { scope.launch { offY.animateTo(0f) } }
            ) { change, d ->
                tracker.addPosition(change.uptimeMillis, change.position)
                scope.launch { offY.snapTo((offY.value + d).coerceAtMost(0f)) }
            }
        }
        .offset { IntOffset(0, offY.value.roundToInt()) }
        .graphicsLayer { alpha = 1f - (-offY.value / 900f).coerceIn(0f, 0.9f) }
}

@Composable
fun App(s: BrowserState) {
    val view = LocalView.current
    LaunchedEffect(Unit) { while (true) { s.expirePrivate(); delay(600_000) } } // private tabs close after a day
    LaunchedEffect(s.orientationMode) { s.applyOrientation() }
    LaunchedEffect(s.fullscreen) {
        val window = (view.context as? Activity)?.window ?: return@LaunchedEffect
        val c = WindowCompat.getInsetsController(window, view)
        if (s.fullscreen) {
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        } else c.show(WindowInsetsCompat.Type.systemBars())
    }
    BackHandler(s.switcherOpen) { s.switcherOpen = false } // back always returns to the last opened tab
    BackHandler(s.switcherOpen && s.selection.isNotEmpty()) { s.selection.clear() }
    BackHandler(!s.switcherOpen && s.current?.let { s.canBack(it) } == true) { s.current?.let { s.goBack(it) } }
    BackHandler(!s.switcherOpen && s.current?.let { it.openerId != null && !s.canBack(it) } == true) { s.closeToOpener() }
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().systemBarsPadding()) {
            BrowserPage(s)
            AnimatedVisibility(
                visible = s.switcherOpen,
                enter = fadeIn(tween(220)) + scaleIn(tween(260), initialScale = 0.94f),
                exit = fadeOut(tween(160)) + scaleOut(tween(200), targetScale = 0.94f)
            ) { TabSwitcher(s) }
            AnimatedVisibility(
                visible = s.settingsOpen,
                enter = slideInHorizontally(tween(260)) { it } + fadeIn(tween(200)),
                exit = slideOutHorizontally(tween(220)) { it } + fadeOut(tween(160))
            ) { SettingsScreen(s) }
            AnimatedVisibility(
                visible = s.historyOpen,
                enter = slideInHorizontally(tween(260)) { it } + fadeIn(tween(200)),
                exit = slideOutHorizontally(tween(220)) { it } + fadeOut(tween(160))
            ) { HistoryScreen(s) }
            AnimatedVisibility(
                visible = s.importOpen,
                enter = slideInHorizontally(tween(260)) { it } + fadeIn(tween(200)),
                exit = slideOutHorizontally(tween(220)) { it } + fadeOut(tween(160))
            ) { ImportScreen(s) }
            GroupDialogs(s)
            s.customView?.let { v ->
                // fullscreen video / game view requested by the page
                AndroidView(factory = { (v.parent as? android.view.ViewGroup)?.removeView(v); v }, modifier = Modifier.fillMaxSize().background(Color.Black))
            }
            UndoBar(s)
            OpenedBar(s)
            RotateButton(s)
        }
    }
    BackHandler(s.settingsOpen) { s.settingsOpen = false }
    BackHandler(s.historyOpen) { s.historyOpen = false }
    BackHandler(s.importOpen) { s.importOpen = false }
    BackHandler(s.customView != null) { s.exitCustomView() }
}

@Composable
fun TabCountButton(count: Int, onClick: () -> Unit) {
    // an icon button, so it has the same ripple as the other buttons of the bar, plus a glow that is drawn here and does not
    // depend on the ripple: it lights up at once on the press and fades out slowly after it
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val glow by animateFloatAsState(if (pressed) 1f else 0f, tween(if (pressed) 40 else 320), label = "tabButtonGlow")
    val onSurfaceGlow = LocalContentColor.current // the colour the other buttons' ripples take
    IconButton(onClick = onClick, interactionSource = source) {
        Box(
            Modifier.size(40.dp).drawBehind { drawCircle(onSurfaceGlow.copy(alpha = 0.10f * glow)) }, // as faint as the ripple of the other buttons
            contentAlignment = Alignment.Center
        ) {
            Box(
                Modifier.size(32.dp).border(2.dp, MaterialTheme.colorScheme.onSurface, RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) { Text("$count", style = MaterialTheme.typography.labelLarge) }
        }
    }
}

@Composable
private fun ClosedLeading(s: BrowserState, url: String?, title: String, color: Color, number: String?) {
    val fav = if (url != null) rememberFavicon(s, url) else null
    Box(Modifier.size(52.dp).background(if (fav != null) Color(0xEEFFFFFF) else color, CircleShape), contentAlignment = Alignment.Center) {
        if (fav != null) Image(fav.asImageBitmap(), null, Modifier.size(28.dp).clip(CircleShape))
        else Text(number ?: title.take(1).uppercase().ifEmpty { "•" }, color = Color(0xFF2B0B0D), fontSize = 20.sp)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecentlyClosedSheet(s: BrowserState, onDismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var expanded by remember { mutableStateOf(setOf<String>()) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    val dim = Color(0xFFB8A9AA)

    // closed groups stay as they are; single tabs of the same website are bundled into one row
    class ClosedRow(val key: String, val entries: List<Closed>, val site: String?)
    val rows = ArrayList<ClosedRow>()
    val seenSites = HashSet<String>()
    for (c in s.recent) {
        if (c.groupName != null) { rows.add(ClosedRow("g${c.id}", listOf(c), null)); continue }
        val site = hostOf(c.tabs[0].url)
        if (site.isEmpty()) rows.add(ClosedRow("t${c.id}", listOf(c), null))
        else if (seenSites.add(site)) {
            rows.add(ClosedRow("s$site", s.recent.filter { it.groupName == null && hostOf(it.tabs[0].url) == site }, site))
        }
    }
    fun toggle(k: String) { expanded = if (k in expanded) expanded - k else expanded + k }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = Color(0xFF1C1617), contentColor = Color.White) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Recently closed tabs", Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.Medium)
            IconButton(onClick = { s.recent.clear() }) { Icon(Icons.Default.Delete, "Clear all") }
        }
        if (rows.isEmpty()) Text("Nothing closed yet", Modifier.padding(20.dp), color = dim)
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 560.dp)) {
            items(rows, key = { it.key }) { row ->
                val first = row.entries[0]
                val isGroup = first.groupName != null
                val cluster = row.site != null && row.entries.size > 1
                val title = when { isGroup -> first.groupName; cluster -> row.site; else -> first.tabs[0].title }
                val sub = when { isGroup -> "${first.tabs.size} tabs"; cluster -> "${row.entries.size} tabs"; else -> first.tabs[0].url }
                Column {
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable {
                                if (cluster) toggle(row.key) else { s.restore(first); s.switcherOpen = false; onDismiss() }
                            }
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ClosedLeading(
                            s, if (isGroup) null else first.tabs[0].url, title,
                            if (isGroup) Color(first.groupColor ?: 0) else Color(0xFFF9D9D9), if (isGroup) "${first.tabs.size}" else null
                        )
                        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 17.sp)
                            Text(sub, maxLines = 1, overflow = TextOverflow.Ellipsis, color = dim, fontSize = 14.sp)
                        }
                        if (isGroup || cluster) IconButton(onClick = { toggle(row.key) }) {
                            Icon(Icons.Default.ExpandMore, "Show tabs", Modifier.graphicsLayer { rotationZ = if (row.key in expanded) 180f else 0f })
                        }
                        Box {
                            IconButton(onClick = { menuFor = row.key }) { Icon(Icons.Default.MoreVert, "More") }
                            DropdownMenu(expanded = menuFor == row.key, onDismissRequest = { menuFor = null }) {
                                DropdownMenuItem(
                                    text = { Text(if (cluster) "Restore all" else "Restore") },
                                    onClick = {
                                        menuFor = null
                                        row.entries.toList().forEach { s.restore(it) }
                                        s.switcherOpen = false; onDismiss()
                                    })
                                DropdownMenuItem(
                                    text = { Text(if (cluster) "Delete all" else "Delete") },
                                    onClick = { menuFor = null; row.entries.toList().forEach { s.recent.remove(it) } })
                            }
                        }
                    }
                    AnimatedVisibility((isGroup || cluster) && row.key in expanded) {
                        Column {
                            if (isGroup) {
                                first.tabs.forEachIndexed { i, ct ->
                                    Column(
                                        Modifier.fillMaxWidth()
                                            .clickable { s.restoreChild(first, i); s.switcherOpen = false; onDismiss() }
                                            .padding(start = 88.dp, end = 20.dp, top = 8.dp, bottom = 8.dp)
                                    ) {
                                        Text(ct.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp)
                                        Text(ct.url, maxLines = 1, overflow = TextOverflow.Ellipsis, color = dim, fontSize = 13.sp)
                                    }
                                }
                            } else {
                                row.entries.forEach { c ->
                                    Column(
                                        Modifier.fillMaxWidth()
                                            .clickable { s.restore(c); s.switcherOpen = false; onDismiss() }
                                            .padding(start = 88.dp, end = 20.dp, top = 8.dp, bottom = 8.dp)
                                    ) {
                                        Text(c.tabs[0].title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp)
                                        Text(c.tabs[0].url, maxLines = 1, overflow = TextOverflow.Ellipsis, color = dim, fontSize = 13.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

// ======================= settings =======================

@Composable
fun SettingsScreen(s: BrowserState) {
    var engineDialog by remember { mutableStateOf(false) }
    var langDialog by remember { mutableStateOf(false) }
    var trDialog by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    var restoreText by remember { mutableStateOf<String?>(null) }
    var autoList by remember { mutableStateOf(false) }
    var exDialog by remember { mutableStateOf(false) }
    var rotDialog by remember { mutableStateOf(false) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            val ok = runCatching { ctx.contentResolver.openOutputStream(uri)?.use { it.write(s.backupJson().toByteArray()) } }.isSuccess
            s.toast(if (ok) "Backup saved" else "Could not save the backup")
        }
    }
    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val t = runCatching { ctx.contentResolver.openInputStream(uri)?.use { String(it.readBytes(), Charsets.UTF_8) } }.getOrNull()
            if (t == null) s.toast("Could not read the file") else restoreText = t
        }
    }
    Surface(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { s.settingsOpen = false }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Text("Settings", Modifier.padding(start = 8.dp), fontSize = 22.sp)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                SectionTitle("Data")
                ClickRow("Add links", "Paste links or load a file: open tabs, bookmarks, history") { s.importOpen = true }
                ClickRow("Create backup file", "Save tabs, bookmarks, history and settings to a file") {
                    exportLauncher.launch("remi-backup-${java.time.LocalDate.now()}.json")
                }
                ClickRow("Restore from backup file", "Replaces your current data") { restoreLauncher.launch(arrayOf("*/*")) }
                ClickRow("Automatic backups", "${s.autoBackups().size} saved (daily, the last 7 are kept)") { autoList = true }

                SectionTitle("Search")
                ClickRow("Default search engine", s.engineName) { engineDialog = true }
                ClickRow("Translation language", ReaderTranslate.displayName(s.translateTarget.ifBlank { ReaderTranslate.defaultTarget() })) { langDialog = true }
                ClickRow("Translation engine", if (s.translateEngine == "deepl") "DeepL" else "On-device (ML Kit)") { trDialog = true }

                SectionTitle("Appearance")
                SwitchRow("OLED black interface", "Pure black backgrounds", s.oled) { s.oled = it }
                ThemeRow(s)
                SwitchRow("Force dark websites", "Turns light pages black", s.forceDark) {
                    s.forceDark = it; s.refreshDark(); s.current?.let { s.reload(it) }
                }
                SliderRow("Text size", "${s.textZoom}%", s.textZoom, 50..200) { s.textZoom = it; s.applyToAll() }
                SliderRow("Reader mode font size", "${s.readerFont}px", s.readerFont, 14..32) { s.readerFont = it }
                SwitchRow("Reader mode dark theme", "Off gives a light reading page", s.readerDark) { s.readerDark = it }

                SliderRow("Tab view scroll sensitivity", "${s.scrollSens}%", s.scrollSens, 20..500) { s.scrollSens = it }
                SliderRow("Tab view scroll inertia", "${s.swipeInertia}%", s.swipeInertia, 0..200) { s.swipeInertia = it }

                ClickRow("Screen rotation", listOf("Follow the system", "Rotate with the sensor", "Portrait", "Landscape", "Rotation button")[s.orientationMode.coerceIn(0, 4)]) { rotDialog = true }

                SectionTitle("Browsing")
                SwitchRow("Block ads and trackers", "${AdBlock.blocked.get()} requests blocked this session", s.adBlock) {
                    s.adBlock = it; s.current?.let { s.reload(it) }
                }
                SwitchRow("JavaScript", "Turning this off breaks many sites", s.javascript) {
                    s.javascript = it; s.applyToAll(); s.current?.let { s.reload(it) }
                }
                SwitchRow("Request desktop site", "Use the desktop version of pages", s.desktopSite) {
                    s.desktopSite = it; s.applyToAll(); s.current?.let { s.reload(it) }
                }
                SwitchRow("Block third-party cookies", "Reduces cross-site tracking", s.blockThirdParty) {
                    s.blockThirdParty = it; s.applyToAll()
                }

                SectionTitle("Privacy")
                ClickRow("Site exceptions", "${s.adExceptions.size} for ad block, ${s.darkExceptions.size} for force dark") { exDialog = true }
                ClickRow("Browsing history", "${s.history.size} pages") { s.historyOpen = true }
                SwitchRow("Debug log", "Records page loads, redirects, errors and blocked requests (no cookie values, no page text) to find problems", s.debugLog) { s.debugLog = it; DebugLog.enabled = it }
                if (s.debugLog) {
                    ClickRow("Copy the debug log", "${DebugLog.size()} lines to the clipboard") { s.copyDebugLog() }
                    ClickRow("Clear the debug log", "Starts a fresh one") { DebugLog.clear(); s.toast("Debug log cleared") }
                }
                ClickRow("Clear cookies and site data", "Signs you out of websites") { s.clearSiteData(); s.toast("Cookies and site data cleared") }
                ClickRow("Clear cache", "Frees up storage") { s.clearCache(); s.toast("Cache cleared") }
                ClickRow("Clear browsing history", "${s.history.size} pages") { s.history.clear(); s.toast("History cleared") }
                ClickRow("Clear recently closed tabs", "${s.recent.size} entries") { s.recent.clear(); s.toast("Cleared") }
                Spacer(Modifier.height(32.dp))
            }
        }
    }
    if (engineDialog) EngineDialog(s) { engineDialog = false }
    if (langDialog) TranslateDialog(s.translateTarget.ifBlank { ReaderTranslate.defaultTarget() }, { s.translateTarget = it }, { langDialog = false })
    if (trDialog) TranslateEngineDialog(s) { trDialog = false }
    if (autoList) AutoBackupDialog(s, onPick = { restoreText = it }) { autoList = false }
    if (exDialog) SiteExceptionsDialog(s) { exDialog = false }
    if (rotDialog) RotationDialog(s) { rotDialog = false }
    restoreText?.let { t ->
        AlertDialog(
            onDismissRequest = { restoreText = null },
            title = { Text("Restore backup?") },
            text = { Text("This replaces all current tabs, bookmarks, history and settings.") },
            confirmButton = {
                TextButton(onClick = {
                    val ok = s.restoreBackup(t)
                    s.toast(if (ok) "Backup restored" else "That is not a Browser backup")
                    restoreText = null
                }) { Text("Restore") }
            },
            dismissButton = { TextButton(onClick = { restoreText = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun SectionTitle(t: String) {
    Text(t, Modifier.padding(start = 20.dp, top = 20.dp, bottom = 4.dp), color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun ClickRow(title: String, sub: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp)) {
        Text(title, fontSize = 16.sp)
        Text(sub, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SwitchRow(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp)
            Text(sub, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun SliderRow(title: String, label: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Row {
            Text(title, Modifier.weight(1f), fontSize = 16.sp)
            Text(label, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(value = value.toFloat(), onValueChange = { onChange(it.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat())
    }
}

@Composable
private fun EngineDialog(s: BrowserState, onDismiss: () -> Unit) {
    var sel by remember { mutableStateOf(s.engineName) }
    var custom by remember { mutableStateOf(if (s.engineName == "Custom") s.engineUrl else "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Default search engine") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                (ENGINES.map { it.first } + "Custom").forEach { name ->
                    Row(Modifier.fillMaxWidth().clickable { sel = name }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = sel == name, onClick = null)
                        Text(name, Modifier.padding(start = 12.dp))
                    }
                }
                if (sel == "Custom") OutlinedTextField(
                    value = custom, onValueChange = { custom = it }, singleLine = true,
                    label = { Text("Search URL, %s = the query") },
                    placeholder = { Text("https://example.com/?q=%s") }
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (sel == "Custom") {
                    if (custom.isNotBlank()) {
                        s.engineName = "Custom"
                        s.engineUrl = if ("%s" in custom) custom.trim() else custom.trim() + "%s"
                    }
                } else {
                    s.engineName = sel
                    s.engineUrl = ENGINES.first { it.first == sel }.second
                }
                onDismiss()
            }) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}


private val PRESETS = listOf(
    "Opera" to 0xFFE08A90, "Ocean" to 0xFF64B5F6, "Forest" to 0xFF81C784, "Violet" to 0xFFBA68C8,
    "Amber" to 0xFFFFB74D, "Mint" to 0xFF4DB6AC, "Rose" to 0xFFF06292, "Graphite" to 0xFFB0BEC5
)

@Composable
private fun ThemeRow(s: BrowserState) {
    var picker by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Text("Theme color", Modifier.padding(horizontal = 20.dp), fontSize = 16.sp)
        Text("Tints the tab view, buttons and ungrouped tabs", Modifier.padding(horizontal = 20.dp), fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.padding(top = 10.dp)
        ) {
            items(PRESETS) { (name, argb) ->
                val c = Color(argb)
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { s.accent = c }) {
                    Box(Modifier.size(44.dp).background(c, CircleShape)
                        .then(if (s.accent == c) Modifier.border(3.dp, Color.White, CircleShape) else Modifier))
                    Text(name, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
            item {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { picker = true }) {
                    Box(Modifier.size(44.dp).background(s.accent, CircleShape).border(2.dp, Color.White, CircleShape),
                        contentAlignment = Alignment.Center) { Text("+", color = Color.Black, fontSize = 20.sp) }
                    Text("Custom", fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
    if (picker) ColorPickerDialog("Theme color", s.accent, { s.accent = it }) { picker = false }
}


@Composable
private fun TranslateEngineDialog(s: BrowserState, onDismiss: () -> Unit) {
    var engine by remember { mutableStateOf(s.translateEngine) }
    var key by remember { mutableStateOf(s.deeplKey) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Translation engine") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                listOf("mlkit" to "On-device (Google ML Kit)", "deepl" to "DeepL (online, needs an API key)").forEach { (id, label) ->
                    Row(Modifier.fillMaxWidth().clickable { engine = id }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = engine == id, onClick = null)
                        Text(label, Modifier.padding(start = 12.dp))
                    }
                }
                if (engine == "deepl") OutlinedTextField(
                    value = key, onValueChange = { key = it }, singleLine = true,
                    label = { Text("DeepL API key") },
                    supportingText = { Text("A free key (ends in :fx) comes with a free DeepL account. The page text is sent to DeepL.") }
                )
            }
        },
        confirmButton = { TextButton(onClick = { s.translateEngine = engine; s.deeplKey = key.trim(); onDismiss() }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}


@Composable
private fun AutoBackupDialog(s: BrowserState, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val files = s.autoBackups()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Automatic backups") },
        text = {
            if (files.isEmpty()) Text("No backups yet. One is saved each day you use the app.")
            else Column(Modifier.verticalScroll(rememberScrollState())) {
                files.forEach { f ->
                    Column(
                        Modifier.fillMaxWidth()
                            .clickable { runCatching { f.readText() }.getOrNull()?.let { onPick(it) }; onDismiss() }
                            .padding(vertical = 10.dp)
                    ) {
                        Text(f.name.removePrefix("auto-").removeSuffix(".json"), fontSize = 16.sp)
                        Text("${f.length() / 1024} KB · tap to restore", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}


@Composable
private fun SiteExceptionsDialog(s: BrowserState, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Site exceptions") },
        text = {
            if (s.adExceptions.isEmpty() && s.darkExceptions.isEmpty() && s.compatSites.isEmpty() && s.invertSites.isEmpty() && s.popupSites.isEmpty() && s.desktopSites.isEmpty())
                Text("No exceptions yet. Use the square with an X next to Ad block or Force dark in the site menu.")
            else Column(Modifier.verticalScroll(rememberScrollState())) {
                s.adExceptions.toList().forEach { h -> ExceptionRow("Ad block is off here", h) { s.adExceptions.remove(h) } }
                s.darkExceptions.toList().forEach { h -> ExceptionRow("Force dark is off here", h) { s.darkExceptions.remove(h); s.refreshDark() } }
                s.desktopSites.toList().forEach { h -> ExceptionRow("Desktop site is on here", h) { s.toggleDesktopSite(h) } }
                s.popupSites.toList().forEach { h -> ExceptionRow("New tabs are blocked here", h) { s.toggleBlockPopups(h) } }
                s.invertSites.toList().forEach { h -> ExceptionRow("Invert page is on here", h) { s.toggleInvert(h) } }
                s.compatSites.toList().forEach { h -> ExceptionRow("Compatibility mode is on here", h) { s.compatSites.remove(h); s.applyToAll(); s.refreshDark() } }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
private fun ExceptionRow(kind: String, host: String, onRemove: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(host, fontSize = 16.sp)
            Text(kind, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = onRemove) { Icon(Icons.Default.Close, "Remove exception") }
    }
}


@Composable
private fun RotationDialog(s: BrowserState, onDismiss: () -> Unit) {
    val options = listOf(
        "Follow the system" to "Uses the phone's auto-rotate setting",
        "Rotate with the sensor" to "Rotates even when auto-rotate is off",
        "Portrait" to "Always upright",
        "Landscape" to "Always sideways",
        "Rotation button" to "Stays as it is and shows a button when the phone is turned; ignores the system"
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Screen rotation") },
        text = {
            Column {
                options.forEachIndexed { i, (name, sub) ->
                    Row(Modifier.fillMaxWidth().clickable { s.orientationMode = i; onDismiss() }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = s.orientationMode == i, onClick = null)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(name)
                            Text(sub, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}


/** "Tab closed" with an undo button above the bottom bar; it goes away by itself. */
@Composable
fun BoxScope.UndoBar(s: BrowserState) {
    val info = s.undoInfo
    val lastHolder = remember { arrayOfNulls<UndoInfo>(1) }
    if (info != null) lastHolder[0] = info
    LaunchedEffect(info?.stamp) {
        if (info != null) {
            delay(6000)
            if (s.undoInfo?.stamp == info.stamp) s.undoInfo = null
        }
    }
    val pad = with(LocalDensity.current) { s.bottomBarPx.toDp() } + 12.dp
    AnimatedVisibility(
        visible = info != null,
        modifier = Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = 12.dp, bottom = pad),
        enter = slideInVertically(tween(180)) { it } + fadeIn(tween(160)),
        exit = slideOutVertically(tween(160)) { it } + fadeOut(tween(120))
    ) {
        val l = lastHolder[0]
        Surface(shape = RoundedCornerShape(12.dp), color = Color(0xFF2B2B2B), shadowElevation = 6.dp) {
            Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        l?.group != null -> "Group closed"
                        (l?.tabs?.size ?: 0) > 1 -> "${l?.tabs?.size} tabs closed"
                        else -> "Tab closed"
                    },
                    color = Color.White, fontSize = 15.sp
                )
                TextButton(onClick = { s.undoClose() }) { Text("UNDO", color = MaterialTheme.colorScheme.primary) }
            }
        }
    }
}


/** The notice after a link was opened in a new tab in the background: a button moves to that tab. */
@Composable
fun BoxScope.OpenedBar(s: BrowserState) {
    val info = s.openedNotice
    val lastHolder = remember { arrayOfNulls<OpenedNotice>(1) }
    if (info != null) lastHolder[0] = info
    LaunchedEffect(info?.stamp) {
        if (info != null) {
            delay(info.durationMs)
            if (s.openedNotice?.stamp == info.stamp) s.openedNotice = null
        }
    }
    // sits above the undo notice if both are showing
    val pad = with(LocalDensity.current) { s.bottomBarPx.toDp() } + 12.dp + (if (s.undoInfo != null) 56.dp else 0.dp)
    AnimatedVisibility(
        visible = info != null,
        modifier = Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = 12.dp, bottom = pad),
        enter = slideInVertically(tween(180)) { it } + fadeIn(tween(160)),
        exit = slideOutVertically(tween(160)) { it } + fadeOut(tween(120))
    ) {
        val l = lastHolder[0]
        Surface(shape = RoundedCornerShape(12.dp), color = Color(0xFF2B2B2B), shadowElevation = 6.dp) {
            Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(l?.text ?: "", color = Color.White, fontSize = 15.sp)
                TextButton(onClick = { l?.let { n -> if (n.action != null) { n.action.invoke(); s.openedNotice = null } else s.openTab(n.tabId) } }) { Text(l?.actionLabel ?: "OPEN", color = MaterialTheme.colorScheme.primary) }
            }
        }
    }
}


/**
 * The browser's own rotation button. It shows above the toolbar so it never covers it: in the lower left corner when the
 * phone is upright, and in the lower right corner in landscape (the same corner of the phone).
 */
@Composable
fun BoxScope.RotateButton(s: BrowserState) {
    val target = s.rotateTarget
    val landscape = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val above = with(LocalDensity.current) { s.bottomBarPx.toDp() } + 10.dp
    AnimatedVisibility(
        visible = target != null,
        modifier = Modifier.align(if (landscape) Alignment.BottomEnd else Alignment.BottomStart)
            .padding(start = 12.dp, end = 12.dp, bottom = above),
        enter = fadeIn(tween(150)) + scaleIn(tween(150), initialScale = 0.7f),
        exit = fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.7f)
    ) {
        Box(
            Modifier.size(48.dp).shadow(6.dp, CircleShape).background(Color.Black, CircleShape)
                .border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape).clip(CircleShape)
                .clickable { s.rotateNow() },
            contentAlignment = Alignment.Center
        ) { Icon(Icons.Default.ScreenRotation, "Rotate the screen", tint = Color.White) }
    }
}
