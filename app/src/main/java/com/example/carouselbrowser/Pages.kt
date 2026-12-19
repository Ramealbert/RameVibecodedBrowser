package com.example.carouselbrowser

/*
 * Pages.kt: the main screens drawn with Compose.
 *
 *  - BrowserPage: address bar (hides while scrolling), page area, bottom bar, the three-dots menu and the
 *    site menu that hangs from the site's logo.
 *  - NewTabPage: bookmarks and shortcuts.
 *  - TabSwitcher: the carousel of tab and group cards, the thumbnail strip, drag-to-reorder, multi-select,
 *    group folders, and the one shared scroll speed (scrubPages / glide) used by cards and strip alike.
 *  - HistoryScreen, dialogs, cover screens for loading and errors, the link long-press sheet.
 */

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.graphics.Bitmap
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextRange
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.Popup
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private data class StripItem(val key: Long, val tab: Tab?, val group: TabGroup?, val count: Int, val pageIndex: Int)

private val PRIVATE_COLOR = Color(0xFF9B6BFF)

/** A neighbour's slide into its new slot; ignored when it is old, so cards that come into view later do not replay it. */
private class Kick(val nonce: Int, val from: Float, val at: Long)

private fun Entry.holds(id: Long): Boolean = when (this) {
    is TabEntry -> tab.id == id
    is GroupEntry -> tabs.any { it.id == id }
}

/** One row of the menu panels that grow out of the bottom bars. */
@Composable
private fun PanelItem(leading: @Composable () -> Unit, label: String, trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(onClick = onClick).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { leading() }
        Text(label, Modifier.weight(1f).padding(start = 16.dp), fontSize = 16.sp)
        trailing?.invoke()
    }
}

@Composable
private fun Dot(c: Color) = Box(Modifier.size(14.dp).background(c, CircleShape))

// ======================= browser page + address bar =======================

/** A menu panel that sits directly on top of a bottom bar without moving the bar. */
@Composable
private fun BoxScope.BarMenu(visible: Boolean, barHeight: Dp, color: Color, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.align(Alignment.BottomCenter).padding(bottom = barHeight)) {
        // grows upwards out of the bar and is clipped to its own height, so it never overlaps the bar
        AnimatedVisibility(
            visible,
            enter = expandVertically(tween(180), expandFrom = Alignment.Bottom) + fadeIn(tween(140)),
            exit = shrinkVertically(tween(140), shrinkTowards = Alignment.Bottom) + fadeOut(tween(100))
        ) {
            Surface(Modifier.fillMaxWidth(), color = color, shape = RectangleShape) {
                Column {
                    HorizontalDivider(thickness = 0.5.dp, color = Color(0x22FFFFFF))
                    // never taller than about 45% of the screen; scrolls when longer (landscape!)
                    val maxH = (LocalConfiguration.current.screenHeightDp * 0.45f).dp
                    Column(Modifier.heightIn(max = maxH).verticalScroll(rememberScrollState())) { content() }
                }
            }
        }
    }
}

/** Equal-width slot so bar buttons stay evenly spaced and the middle one is truly centred. */
@Composable
private fun RowScope.Slot(content: @Composable () -> Unit) {
    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { content() }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun BrowserPage(s: BrowserState) {
    val tab = s.current ?: return
    val focusManager = LocalFocusManager.current
    val appCtx = LocalContext.current
    val clipboard = remember { appCtx.getSystemService(android.content.ClipboardManager::class.java) }
    val scope = rememberCoroutineScope()
    val shownUrl = if (tab.home) "" else tab.url
    // the state-based text field: it follows the dragged selection handle correctly (the older one jumped back to the start of the selection)
    val tfs = remember(tab.id) { TextFieldState(shownUrl) }
    var focused by remember(tab.id) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var backMenu by remember { mutableStateOf(false) }
    var siteMenu by remember(tab.id) { mutableStateOf(false) }
    var backItems by remember { mutableStateOf<List<Pair<Int, String>>>(emptyList()) }
    var findOpen by remember(tab.id) { mutableStateOf(false) }
    var findQuery by remember(tab.id) { mutableStateOf("") }
    var findIdx by remember(tab.id) { mutableIntStateOf(0) }
    var findTotal by remember(tab.id) { mutableIntStateOf(0) }
    var barH by remember { mutableIntStateOf(0) }
    val showTop = !s.fullscreen && !findOpen
    // the address bar starts shown (no enter animation), whatever state the page is composed in
    val barVisible = remember { androidx.compose.animation.core.MutableTransitionState(showTop) }
    barVisible.targetState = showTop
    val menuOpen by rememberUpdatedState(menu || backMenu || siteMenu)
    LaunchedEffect(tab.id) { s.touch(tab); menu = false; backMenu = false }
    LaunchedEffect(focused) { if (focused) { menu = false; backMenu = false; siteMenu = false } }
    LaunchedEffect(menu) { if (menu) siteMenu = false }
    BackHandler(enabled = siteMenu) { siteMenu = false }
    val barDp = with(LocalDensity.current) { barH.toDp() }
    SideEffect { if (!s.switcherOpen) s.bottomBarPx = if (s.fullscreen) 0 else barH }
    val dens = LocalDensity.current
    // the keyboard covers the toolbar instead of pushing it up; only the page above it shrinks
    val kbOverlap = (WindowInsets.ime.getBottom(dens) - WindowInsets.navigationBars.getBottom(dens)).coerceAtLeast(0)
    val keyPad = with(dens) { (kbOverlap - (if (s.fullscreen) 0 else barH)).coerceAtLeast(0).toDp() }
    val pageShift = remember { Animatable(0f) }
    LaunchedEffect(tab.id, shownUrl, focused) {
        if (!focused && tfs.text.toString() != shownUrl) tfs.edit { replace(0, length, shownUrl); placeCursorBeforeCharAt(0) }
    }

    // back closes the keyboard first (the system does that); when the keyboard goes away, leave the address bar too
    val imeOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var imeShown by remember(tab.id) { mutableStateOf(false) }
    LaunchedEffect(imeOpen, focused) {
        if (!focused) imeShown = false
        else if (imeOpen) imeShown = true
        else if (imeShown) { imeShown = false; focusManager.clearFocus() }
    }
    BackHandler(enabled = focused) { focusManager.clearFocus() }
    BackHandler(enabled = findOpen) { findOpen = false; tab.webView?.clearMatches() }

    val typed = tfs.text.toString()
    val editing = typed != shownUrl
    val q = if (editing) typed.trim() else ""
    val showSugg = focused
    val sugg = if (!showSugg) emptyList() else s.history.filter {
        q.isEmpty() || it.title.contains(q, ignoreCase = true) || it.url.contains(q, ignoreCase = true)
    }.take(6)

    // swipe the toolbar sideways to move to the neighbouring tab
    var arrowOn by remember { mutableStateOf(false) } // the arrow shows while leaving a tab, not while the next one slides in
    suspend fun finishSwipe(w: Float) {
        val dx = pageShift.value
        val dir = if (dx < -0.10f * w) 1 else if (dx > 0.10f * w) -1 else 0
        val list = entriesOf(s).flatMap { e -> when (e) { is TabEntry -> listOf(e.tab); is GroupEntry -> e.tabs } }
        val i = list.indexOfFirst { it.id == s.currentId }
        val target = if (dir == 0 || i < 0) null else list.getOrNull(i + dir)
        if (target == null) {
            pageShift.animateTo(0f, spring(stiffness = Spring.StiffnessMedium))
            arrowOn = false
        } else {
            pageShift.animateTo(if (dir > 0) -w else w, tween(150))
            arrowOn = false
            s.captureCurrent()
            s.currentId = target.id
            pageShift.snapTo(if (dir > 0) w else -w)
            pageShift.animateTo(0f, tween(240, easing = FastOutSlowInEasing))
        }
    }

    Box(Modifier.fillMaxSize()) {
        // while the toolbar is swiped, an arrow shows in the black that opens up beside the page; it grows clearer
        // the closer the swipe gets to the distance that changes the tab, and is fully clear when it is enough
        if (pageShift.value != 0f && arrowOn) {
            val wPx = with(LocalDensity.current) { LocalConfiguration.current.screenWidthDp.dp.toPx() }
            val dx = pageShift.value
            val strength = (abs(dx) / (0.10f * wPx)).coerceIn(0f, 1f)
            Box(Modifier.fillMaxSize().padding(horizontal = 18.dp), contentAlignment = if (dx > 0f) Alignment.CenterStart else Alignment.CenterEnd) {
                Icon(
                    if (dx > 0f) Icons.AutoMirrored.Filled.ArrowBack else Icons.AutoMirrored.Filled.ArrowForward, null,
                    Modifier.size(34.dp + 10.dp * strength), tint = Color.White.copy(alpha = 0.15f + 0.85f * strength)
                )
            }
        }
        Column(Modifier.fillMaxSize()) {
            Column(
                Modifier.weight(1f)
                    .then(if (pageShift.value != 0f) Modifier.graphicsLayer { translationX = pageShift.value } else Modifier)
                    .padding(bottom = keyPad)
            ) {
                if (findOpen) {
                    val focus = remember { FocusRequester() }
                    LaunchedEffect(Unit) { focus.requestFocus() }
                    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = findQuery,
                            onValueChange = { findQuery = it; tab.webView?.findAllAsync(it) },
                            singleLine = true, modifier = Modifier.weight(1f).focusRequester(focus),
                            placeholder = { Text("Find in page") }, shape = RoundedCornerShape(4.dp),
                            trailingIcon = {
                                Text(if (findTotal == 0) "0" else "$findIdx/$findTotal", Modifier.padding(end = 12.dp), fontSize = 13.sp)
                            },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { tab.webView?.findNext(true) })
                        )
                        IconButton(onClick = { tab.webView?.findNext(false) }) { Icon(Icons.Default.KeyboardArrowUp, "Previous match") }
                        IconButton(onClick = { tab.webView?.findNext(true) }) { Icon(Icons.Default.KeyboardArrowDown, "Next match") }
                        IconButton(onClick = { findOpen = false; tab.webView?.clearMatches() }) { Icon(Icons.Default.Close, "Close find") }
                    }
                }
                Box(Modifier.zIndex(1f)) {
                androidx.compose.animation.AnimatedVisibility(
                    barVisible,
                    enter = slideInVertically(tween(220)) { -it } + fadeIn(tween(200)),
                    exit = slideOutVertically(tween(200)) { -it } + fadeOut(tween(160))
                ) {
                OutlinedTextField(
                    state = tfs, lineLimits = TextFieldLineLimits.SingleLine,
                    modifier = Modifier.fillMaxWidth().padding(8.dp).filterTextContextMenuComponents { false } // no system menu: the buttons in the bar replace it
                    .onFocusChanged { st ->
                        focused = st.isFocused
                        // select the whole address on focus so typing replaces it
                        if (st.isFocused) scope.launch { delay(60); tfs.edit { selection = TextRange(0, length) } }
                    },
                    placeholder = { Text(if (tab.isPrivate) "Private tab: search or enter address" else "Search or enter address") },
                    shape = RoundedCornerShape(4.dp),
                    leadingIcon = {
                        val fav = rememberFavicon(s, tab.url)
                        if (tab.url.isNotEmpty() && !tab.home && !focused) {
                            // the site's logo: tap for the site menu
                            Box(Modifier.size(40.dp).clip(CircleShape).clickable { menu = false; backMenu = false; siteMenu = !siteMenu },
                                contentAlignment = Alignment.Center) {
                                if (fav != null) Image(fav.asImageBitmap(), "Site settings", Modifier.size(20.dp))
                                else Icon(Icons.Default.Tune, "Site settings")
                            }
                        } else Icon(Icons.Default.Search, null)
                    },
                    trailingIcon = {
                      Row(verticalAlignment = Alignment.CenterVertically) {
                        // the browser's own edit menu: always in the bar while it is focused, so nothing floats over the text or the handles
                        androidx.compose.animation.AnimatedVisibility(focused) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val sel = !tfs.selection.collapsed
                                fun selectedText() = tfs.text.subSequence(tfs.selection.min, tfs.selection.max).toString()
                                fun copy() = clipboard.setPrimaryClip(android.content.ClipData.newPlainText("address", selectedText()))
                                if (sel) EditButton(Icons.Default.ContentCut, "Cut") {
                                    copy()
                                    tfs.edit { val at = selection.min; replace(selection.min, selection.max, ""); selection = TextRange(at) }
                                }
                                if (sel) EditButton(Icons.Default.ContentCopy, "Copy") { copy() }
                                EditButton(Icons.Default.ContentPaste, "Paste") {
                                    val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(appCtx)?.toString().orEmpty()
                                    if (text.isNotEmpty()) tfs.edit { val at = selection.min; replace(selection.min, selection.max, text); selection = TextRange(at + text.length) }
                                }
                                EditButton(Icons.Default.SelectAll, "Select all") { tfs.edit { selection = TextRange(0, length) } }
                                if (!sel && tfs.text.isNotEmpty()) EditButton(Icons.Default.Close, "Clear") { tfs.edit { replace(0, length, "") } }
                            }
                        }
                        androidx.compose.animation.AnimatedVisibility(
                            tab.url.isNotEmpty() && !tab.home && !focused,
                            enter = fadeIn() + expandHorizontally(), exit = fadeOut() + shrinkHorizontally()
                        ) { Row {
                            if (!tab.reader) {
                                // the same button all the time, so it shows its press feedback also when translating starts
                                IconButton(onClick = { s.togglePageTranslate(tab) }, enabled = !tab.pageTranslating) {
                                    if (tab.pageTranslating) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                    else Icon(Icons.Default.GTranslate, "Translate page",
                                        tint = if (tab.pageTranslated) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                                }
                            }
                            if (tab.reader) {
                                IconButton(onClick = { s.toggleTranslate(tab) }, enabled = !tab.translating) {
                                    if (tab.translating) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                    else Icon(Icons.Default.Translate, "Translate page",
                                        tint = if (tab.translated) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                                }
                            }
                            if (tab.reader) IconButton(onClick = { s.toggleReaderDark(tab) }) {
                                Icon(if (s.readerDark) Icons.Default.LightMode else Icons.Default.DarkMode, "Reader theme")
                            }
                            IconButton(onClick = { s.toggleReader(tab) }) {
                                Icon(Icons.Default.Description, "Reader mode",
                                    tint = if (tab.reader) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                            }
                            val loading = tab.progress < 100
                            IconButton(onClick = { if (loading) tab.webView?.stopLoading() else s.reload(tab) }) {
                                Icon(if (loading) Icons.Default.Close else Icons.Default.Refresh, if (loading) "Stop" else "Reload")
                            }
                        } }
                      }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, keyboardType = KeyboardType.Uri),
                    onKeyboardAction = KeyboardActionHandler { s.load(tab, tfs.text.toString()); focusManager.clearFocus() }
                )
                }
                }
                if (tab.progress < 100 && tab.url.isNotEmpty())
                    LinearProgressIndicator(progress = { tab.progress / 100f }, modifier = Modifier.fillMaxWidth())
                Box(
                    // this observer is always installed (changing the modifier mid-touch could swallow the touch);
                    // it only watches: the touch itself still reaches the page, links and bookmarks
                    Modifier.weight(1f).fillMaxWidth()
                        .onGloballyPositioned { c ->
                            val p = c.positionInWindow()
                            s.pageRect = android.graphics.Rect(p.x.toInt(), p.y.toInt(), (p.x + c.size.width).toInt(), (p.y + c.size.height).toInt())
                        }
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                if (menuOpen) { menu = false; backMenu = false; siteMenu = false }
                            }
                        }
                        .pointerInput(tab.id) {
                            // a long press on a link opens our own menu; it is detected here, so site protections cannot block it
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                val slop = viewConfiguration.touchSlop
                                var cancelled = false
                                val timedOut = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis + 80) {
                                    while (!cancelled) {
                                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                                        val c = ev.changes.firstOrNull { it.id == down.id }
                                        if (c == null || c.changedToUpIgnoreConsumed() || (c.position - down.position).getDistance() > slop)
                                            cancelled = true
                                    }
                                } == null
                                if (timedOut) s.requestLinkMenu(tab)
                            }
                        }
                ) {
                  Box(Modifier.fillMaxSize()) {
                    if (tab.url.isEmpty() || tab.home) {
                        NewTabPage(s, tab)
                    } else key(tab.id) {
                        AndroidView(
                            factory = { _ -> s.webViewFor(tab).also { (it.parent as? ViewGroup)?.removeView(it) } },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    // something visible while a page loads, instead of a blank black screen
                    if (tab.url.isNotEmpty() && !tab.home && !tab.painted && tab.progress < 100 && tab.error == null) LoadingCover(tab)
                    if (tab.error != null && !tab.home) ErrorCover(s, tab)
                  }
                  if (!tab.home && tab.url.isNotEmpty()) PageScrollBar(s, Modifier.align(Alignment.CenterEnd))
                }
            }
            // flat bottom bar; its buttons sit in equal slots
            androidx.compose.animation.AnimatedVisibility(
                !s.fullscreen,
                enter = slideInVertically(tween(220)) { it } + fadeIn(tween(200)),
                exit = slideOutVertically(tween(200)) { it } + fadeOut(tween(160))
            ) { Surface(
                Modifier.fillMaxWidth().onSizeChanged { barH = it.height }
                    .drawWithContent { drawContent(); drawLine(Color(0x22FFFFFF), Offset(0f, 0f), Offset(size.width, 0f), 1f) }
                    .pointerInput(Unit) {
                        // a plain horizontal swipe on the toolbar moves to the neighbouring tab
                        detectHorizontalDragGestures(
                            onDragStart = { arrowOn = true },
                            onDragEnd = { scope.launch { finishSwipe(size.width.toFloat()) } },
                            onDragCancel = { scope.launch { finishSwipe(size.width.toFloat()) } }
                        ) { change, d -> change.consume(); menu = false; backMenu = false; scope.launch { pageShift.snapTo(pageShift.value + d) } }
                    },
                color = MaterialTheme.colorScheme.surface, shape = RectangleShape
            ) {
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Slot {
                        // tap = back, hold = the history of this tab
                        val canBack = s.canBack(tab)
                        // no page to go back to, but the tab came from another one (link, search, popup): Back returns there
                        val toOpener = !canBack && tab.openerId != null && s.tabs.any { it.id == tab.openerId }
                        // same size and ripple as the other buttons of the bar; a long press opens the history menu
                        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                            Box(
                                Modifier.size(40.dp).clip(CircleShape).combinedClickable(
                                    enabled = canBack || toOpener, // no ripple when there is nowhere to go back to, like the disabled forward arrow
                                    onClick = { if (canBack) s.goBack(tab) else if (toOpener) s.closeToOpener() },
                                    onLongClick = {
                                        val l = tab.webView?.copyBackForwardList()
                                        if (l != null) {
                                            val cur = l.currentIndex
                                            val start = cur - 1
                                            backItems = (start downTo 0).take(15).map { i ->
                                                val item = l.getItemAtIndex(i)
                                                (i - cur) to (if (item.url.startsWith(HOME_URL)) "Home" else item.title?.takeIf { t -> t.isNotBlank() } ?: item.url)
                                            }
                                            if (backItems.isNotEmpty()) { menu = false; backMenu = true }
                                        }
                                    }
                                ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back",
                                    tint = LocalContentColor.current.copy(alpha = if (canBack || toOpener) 1f else 0.38f))
                            }
                        }
                    }
                    Slot { IconButton(onClick = { s.goForward(tab) }, enabled = s.canForward(tab)) { Icon(Icons.AutoMirrored.Filled.ArrowForward, "Forward") } }
                    Slot { IconButton(onClick = { s.goHome(tab) }) { Icon(Icons.Default.Home, "Home") } }
                    Slot { TabCountButton(s.tabs.size) { s.openSwitcher() } }
                    Slot { IconButton(onClick = { backMenu = false; menu = !menu }) { Icon(Icons.Default.MoreVert, "Menu") } }
                }
            } }
        }
        if (showSugg && (sugg.isNotEmpty() || q.isNotEmpty())) {
            Column(Modifier.padding(top = 68.dp, start = 8.dp, end = 8.dp).fillMaxWidth()) {
                // the gap between the bar and the list is filled with black, so the list does not float over the page
                Box(Modifier.fillMaxWidth().height(36.dp).background(Color.Black))
                Surface(Modifier.fillMaxWidth(), shape = RectangleShape, color = Color.Black, tonalElevation = 0.dp, shadowElevation = 0.dp) {
                    Column {
                        if (q.isNotEmpty()) SuggestionRow(Icons.Default.Search, "Search for: $q", s.engineName) {
                            s.load(tab, q); focusManager.clearFocus()
                        }
                        sugg.forEach { h ->
                            SuggestionRow(Icons.Default.History, h.title, h.url) { s.load(tab, h.url); focusManager.clearFocus() }
                        }
                    }
                }
            }
        }
        if (s.fullscreen) IconButton(
            onClick = { s.fullscreen = false },
            modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).background(Color(0x66000000), CircleShape)
        ) { Icon(Icons.Default.FullscreenExit, "Exit fullscreen", tint = Color.White) }

        s.linkMenu?.let { LinkMenuSheet(s, it, tab) }
        // menus float over the page, flush with the top of the bar, so the bar itself never moves
        BarMenu(backMenu, barDp, MaterialTheme.colorScheme.surface) {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                backItems.forEach { (steps, label) ->
                    PanelItem({ Icon(Icons.Default.History, null) }, label) {
                        backMenu = false
                        if (steps != 0) tab.webView?.goBackOrForward(steps)
                    }
                }
            }
        }

        // a tap anywhere below the address bar closes the site menu (the address bar itself stays usable)
        if (siteMenu && showTop && !focused) {
            Box(Modifier.fillMaxSize().padding(top = 72.dp).pointerInput(Unit) { detectTapGestures { siteMenu = false } })
        }
        // site menu: opens from the site's logo in the address bar and hangs down from it; its toggles keep it open
        run {
            val siteHost = hostOf(tab.url)
            val adEx = siteHost in s.adExceptions
            val darkEx = siteHost in s.darkExceptions
            Box(Modifier.align(Alignment.TopCenter).padding(top = 72.dp)) {
                AnimatedVisibility(
                    siteMenu && showTop && !focused,
                    enter = expandVertically(tween(180), expandFrom = Alignment.Top) + fadeIn(tween(140)),
                    exit = shrinkVertically(tween(140), shrinkTowards = Alignment.Top) + fadeOut(tween(100))
                ) {
                    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface, shape = RectangleShape) {
                        Column {
                            Text(siteHost.ifEmpty { "This page" }, Modifier.padding(start = 20.dp, top = 12.dp, bottom = 4.dp),
                                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            PanelItem(
                                { Icon(Icons.Default.Block, null) },
                                "Ad block" + if (adEx) " · off for this site" else "",
                                {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        ExceptionButton(adEx, siteHost.isNotEmpty()) { s.toggleAdException(siteHost); s.reload(tab) }
                                        Switch(checked = s.adBlock, onCheckedChange = null)
                                    }
                                }
                            ) { s.adBlock = !s.adBlock; s.reload(tab) }
                            PanelItem(
                                { Icon(Icons.Default.Tab, null) },
                                "Block new tabs" + if (siteHost in s.popupSites) " · on for this site" else "",
                                { Switch(checked = siteHost in s.popupSites, onCheckedChange = null) }
                            ) { s.toggleBlockPopups(siteHost) }
                            PanelItem(
                                { Icon(Icons.Default.InvertColors, null) },
                                "Force dark" + if (darkEx) " · off for this site" else "",
                                {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        ExceptionButton(darkEx, siteHost.isNotEmpty()) { s.toggleDarkException(siteHost); s.reload(tab) }
                                        Switch(checked = s.forceDark, onCheckedChange = null)
                                    }
                                }
                            ) { s.forceDark = !s.forceDark; s.refreshDark(); s.reload(tab) }
                            PanelItem(
                                { Icon(Icons.Default.InvertColors, null) },
                                "Invert page" + if (siteHost in s.invertSites) " · on for this site" else "",
                                { Switch(checked = siteHost in s.invertSites, onCheckedChange = null) }
                            ) { s.toggleInvert(siteHost); s.reload(tab) }
                            PanelItem(
                                { Icon(Icons.Default.Build, null) },
                                "Compatibility mode" + if (siteHost in s.compatSites) " · on for this site" else "",
                                { Switch(checked = siteHost in s.compatSites, onCheckedChange = null) }
                            ) { s.toggleCompat(siteHost); s.reload(tab) }
                            // like Ad block and Force dark: the switch is the setting for all sites, the square is this site only (here: on)
                            val deskHere = siteHost in s.desktopSites
                            PanelItem(
                                { Icon(Icons.Default.Computer, null) },
                                "Desktop site" + if (deskHere) " · on for this site" else "",
                                {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        ExceptionButton(deskHere, siteHost.isNotEmpty(), check = true) { s.toggleDesktopSite(siteHost); s.reload(tab) }
                                        Switch(checked = s.desktopSite, onCheckedChange = null)
                                    }
                                }
                            ) { s.desktopSite = !s.desktopSite; s.applyToAll(); s.reload(tab) }
                            PanelItem({ Icon(Icons.Default.OpenInBrowser, null) }, "Open in Chrome") {
                                siteMenu = false
                                s.openInChrome(tab.url)
                            }
                            HorizontalDivider(thickness = 0.5.dp, color = Color(0x22FFFFFF))
                        }
                    }
                }
            }
        }
        BarMenu(menu, barDp, MaterialTheme.colorScheme.surface) {
            if (tab.url.isNotEmpty() && !tab.home) PanelItem({ Icon(Icons.Default.FindInPage, null) }, "Find in page") {
                menu = false
                findOpen = true
                tab.webView?.setFindListener { ord, total, _ -> findIdx = ord + 1; findTotal = total }
            }
            if (tab.url.isNotEmpty() && !tab.home) PanelItem({ Icon(Icons.Default.BookmarkAdd, null) }, "Add bookmark") {
                menu = false; s.addBookmark(tab.title, tab.url); s.toast("Bookmark added")
            }
            PanelItem({ Icon(Icons.Default.Fullscreen, null) }, "Fullscreen") { menu = false; s.fullscreen = true }
            PanelItem({ Icon(Icons.Default.History, null) }, "History") { menu = false; s.historyOpen = true }
            PanelItem({ Icon(Icons.Default.Settings, null) }, "Settings") { menu = false; s.settingsOpen = true }
        }
    }
}

@Composable
private fun LoadingCover(tab: Tab) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Text("Loading " + hostOf(tab.url).ifEmpty { "page" } + "…", Modifier.padding(top = 16.dp), fontSize = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ErrorCover(s: BrowserState, tab: Tab) {
    val ctx = LocalContext.current
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center
    ) {
        Text("This page could not be loaded", fontSize = 20.sp)
        Text(tab.error ?: "", Modifier.padding(top = 8.dp), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { tab.error = null; s.reload(tab) }) { Text("Retry") }
            OutlinedButton(onClick = { val h = hostOf(tab.url); if (!s.desktopFor(h)) s.toggleDesktopSite(h); tab.error = null; s.reload(tab) }) { Text("Retry as desktop site") }
        }
        OutlinedButton(
            onClick = { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(tab.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } },
            modifier = Modifier.padding(top = 8.dp)
        ) { Text("Open in another app") }
    }
}

/** What a long press on a link offers. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LinkMenuSheet(s: BrowserState, info: LinkInfo, tab: Tab) {
    val ctx = LocalContext.current
    val close = { s.linkMenu = null }
    fun copy(text: String, what: String) {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("link", text))
        s.toast("$what copied")
    }
    ModalBottomSheet(onDismissRequest = close, containerColor = MaterialTheme.colorScheme.surface) {
        Text(info.url, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
            fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        PanelItem({ Icon(Icons.Default.Add, null) }, "Open in new tab") {
            val nt = s.newBackgroundTab(info.url, tab, tab.isPrivate); s.openedNotice = OpenedNotice(nt.id, "Opened in a new tab"); close()
        }
        PanelItem({ Icon(Icons.Default.VisibilityOff, null) }, "Open in private tab") {
            val nt = s.newBackgroundTab(info.url, tab, true); s.openedNotice = OpenedNotice(nt.id, "Opened in a private tab"); close()
        }
        PanelItem({ Icon(Icons.Default.ContentCopy, null) }, "Copy link") { copy(info.url, "Link"); close() }
        if (info.text.isNotBlank()) PanelItem({ Icon(Icons.Default.TextFields, null) }, "Copy link text") { copy(info.text, "Text"); close() }
        Spacer(Modifier.height(24.dp))
    }
}

/** A black square next to a toggle; filled with an X when the option is switched off for this site only (or a check mark when it is switched on for this site only). */
@Composable
private fun ExceptionButton(active: Boolean, enabled: Boolean, check: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(4.dp)
    Box(Modifier.padding(end = 8.dp).size(40.dp).clickable(enabled = enabled, onClick = onClick), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(22.dp).clip(shape).background(if (active) Color.White else Color.Black)
                .border(1.5.dp, if (enabled) Color.White else Color(0x66FFFFFF), shape),
            contentAlignment = Alignment.Center
        ) {
            if (active) Icon(if (check) Icons.Default.Check else Icons.Default.Close, if (check) "On for this site" else "Off for this site", Modifier.size(16.dp), tint = Color.Black)
        }
    }
}

// ======================= new tab page with bookmarks =======================

private val TILE_COLORS = listOf(0xFFE57373, 0xFF64B5F6, 0xFF81C784, 0xFFFFB74D, 0xFFBA68C8, 0xFF4DB6AC, 0xFFF06292, 0xFFA1887F)

@Composable
private fun BookmarkTile(label: String, onClick: () -> Unit, onLong: (() -> Unit)?, icon: @Composable BoxScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().pointerInput(Unit) { detectTapGestures(onTap = { onClick() }, onLongPress = { onLong?.invoke() }) },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(Modifier.size(56.dp), contentAlignment = Alignment.Center, content = icon)
        Text(label, Modifier.padding(top = 6.dp), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun NewTabPage(s: BrowserState, tab: Tab) {
    var editing by remember { mutableStateOf<Bookmark?>(null) }
    var adding by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(top = 16.dp)) {
        if (tab.isPrivate) Text("Private tab: history is not saved and it closes by itself after a day",
            Modifier.padding(horizontal = 24.dp, vertical = 4.dp), fontSize = 13.sp, color = PRIVATE_COLOR)
        Text("Bookmarks", Modifier.padding(horizontal = 24.dp), fontSize = 18.sp, color = MaterialTheme.colorScheme.primary)
        LazyVerticalGrid(
            columns = GridCells.Fixed(4), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            gridItems(s.bookmarks, key = { it.id }) { b ->
                val c = Color(TILE_COLORS[abs(b.title.hashCode()) % TILE_COLORS.size])
                BookmarkTile(b.title, onClick = { s.load(tab, b.url) }, onLong = { editing = b }) {
                    val fav = rememberFavicon(s, b.url)
                    Box(Modifier.fillMaxSize().background(if (fav != null) Color(0xEEFFFFFF) else c, CircleShape), contentAlignment = Alignment.Center) {
                        if (fav != null) Image(fav.asImageBitmap(), null, Modifier.size(32.dp).clip(CircleShape))
                        else Text(b.title.trim().take(1).uppercase().ifEmpty { "•" }, color = Color.Black, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            item {
                BookmarkTile("Add", onClick = { adding = true }, onLong = null) {
                    Box(Modifier.fillMaxSize().border(2.dp, MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Add, "Add bookmark", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
    if (adding) BookmarkDialog(null, { adding = false }, { t, u -> s.addBookmark(t, u) }, null)
    editing?.let { b ->
        BookmarkDialog(b, { editing = null }, { t, u -> s.updateBookmark(b.id, t, u) }, { s.removeBookmark(b.id) })
    }
}

@Composable
private fun BookmarkDialog(initial: Bookmark?, onDismiss: () -> Unit, onSave: (String, String) -> Unit, onDelete: (() -> Unit)?) {
    var title by remember { mutableStateOf(initial?.title ?: "") }
    var url by remember { mutableStateOf(initial?.url ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Add bookmark" else "Edit bookmark") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = title, onValueChange = { title = it }, singleLine = true, label = { Text("Name") })
                OutlinedTextField(value = url, onValueChange = { url = it }, singleLine = true, label = { Text("Address") })
            }
        },
        confirmButton = { TextButton(onClick = { if (url.isNotBlank()) { onSave(title.trim(), url.trim()); onDismiss() } }) { Text("Save") } },
        dismissButton = {
            Row {
                if (onDelete != null) TextButton(onClick = { onDelete(); onDismiss() }) { Text("Delete") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}

@Composable
private fun SuggestionRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, sub: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.padding(start = 14.dp)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
            Text(sub, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun TranslateDialog(initial: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val langs = remember { ReaderTranslate.languages() }
    var sel by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Translation language") },
        text = {
            LazyColumn(Modifier.heightIn(max = 380.dp)) {
                items(langs) { (code, name) ->
                    Row(Modifier.fillMaxWidth().clickable { sel = code }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = sel == code, onClick = null)
                        Text(name, Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onPick(sel); onDismiss() }) { Text("Translate") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

// ======================= history screen =======================

@Composable
private fun FavIcon(fav: Bitmap?, label: String, size: Dp = 32.dp) {
    Box(
        Modifier.size(size).background(if (fav != null) Color(0xEEFFFFFF) else MaterialTheme.colorScheme.surfaceVariant, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        if (fav != null) Image(fav.asImageBitmap(), null, Modifier.size(size * 0.6f).clip(CircleShape))
        else Text(label.trim().take(1).uppercase().ifEmpty { "•" }, fontSize = 14.sp)
    }
}

@Composable
private fun HistoryRow(s: BrowserState, h: HistoryItem, indent: Int) {
    val fav = rememberFavicon(s, h.url)
    Row(
        Modifier.fillMaxWidth()
            .clickable { s.current?.let { s.load(it, h.url) }; s.historyOpen = false; s.settingsOpen = false }
            .padding(start = (20 + indent).dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        FavIcon(fav, h.title)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(h.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp)
            Text(h.url, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = { s.history.remove(h) }) { Icon(Icons.Default.Close, "Remove") }
    }
}

@Composable
fun HistoryScreen(s: BrowserState) {
    var q by remember { mutableStateOf("") }
    var open by remember { mutableStateOf(setOf<String>()) }
    val items = s.history.filter { q.isBlank() || it.title.contains(q, true) || it.url.contains(q, true) }
    val today = LocalDate.now()
    Surface(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { s.historyOpen = false }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Text("History", Modifier.weight(1f).padding(start = 8.dp), fontSize = 22.sp)
                IconButton(onClick = { s.history.clear() }) { Icon(Icons.Default.Delete, "Clear history") }
            }
            OutlinedTextField(
                value = q, onValueChange = { q = it }, singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                placeholder = { Text("Search history") }, leadingIcon = { Icon(Icons.Default.Search, null) },
                shape = RoundedCornerShape(4.dp)
            )
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                val byDay = items.groupBy { Instant.ofEpochMilli(it.time).atZone(ZoneId.systemDefault()).toLocalDate() }
                byDay.forEach { (d, list) ->
                    item(key = "h$d") {
                        Text(
                            when (d) { today -> "Today"; today.minusDays(1) -> "Yesterday"; else -> d.toString() },
                            Modifier.padding(start = 20.dp, top = 16.dp, bottom = 4.dp),
                            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge
                        )
                    }
                    // pages of the same website are bundled into one row per day
                    list.groupBy { hostOf(it.url) }.forEach { (host, entries) ->
                        if (host.isEmpty() || entries.size < 2) {
                            entries.forEach { h -> item(key = "$d|${h.url}") { HistoryRow(s, h, 0) } }
                        } else {
                            val gk = "$d|$host"
                            item(key = "g$gk") {
                                val fav = rememberFavicon(s, entries[0].url)
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clickable { open = if (gk in open) open - gk else open + gk }
                                        .padding(start = 20.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    FavIcon(fav, host)
                                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                        Text(host, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp)
                                        Text("${entries.size} pages", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    IconButton(onClick = { entries.toList().forEach { s.history.remove(it) } }) { Icon(Icons.Default.Close, "Remove all") }
                                    Icon(Icons.Default.ExpandMore, null, Modifier.padding(end = 12.dp).graphicsLayer { rotationZ = if (gk in open) 180f else 0f })
                                }
                            }
                            if (gk in open) entries.forEach { h -> item(key = "$gk|${h.url}") { HistoryRow(s, h, 28) } }
                        }
                    }
                }
            }
        }
    }
}

// ======================= dialogs (hosted at app level, outside the pager) =======================

private val SWATCHES = listOf(
    0xFFE57373, 0xFFF06292, 0xFFBA68C8, 0xFF9575CD, 0xFF64B5F6, 0xFF4DD0E1, 0xFF4DB6AC, 0xFF81C784,
    0xFFAED581, 0xFFFFD54F, 0xFFFFB74D, 0xFFFF8A65, 0xFFA1887F, 0xFFB0BEC5, 0xFFE08A90, 0xFF69D8A0
)

@Composable
internal fun ColorPickerDialog(title: String, initial: Color, onPick: (Color) -> Unit, onDismiss: () -> Unit) {
    var r by remember { mutableFloatStateOf(initial.red) }
    var g by remember { mutableFloatStateOf(initial.green) }
    var b by remember { mutableFloatStateOf(initial.blue) }
    val c = Color(r, g, b)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SWATCHES.chunked(4).forEach { row ->
                    Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        row.forEach { v ->
                            val sc = Color(v)
                            Box(Modifier.size(40.dp).background(sc, CircleShape).clickable { r = sc.red; g = sc.green; b = sc.blue })
                        }
                    }
                }
                Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(36.dp).background(c, CircleShape))
                    Text("Custom color", Modifier.padding(start = 12.dp))
                }
                Slider(value = r, onValueChange = { r = it })
                Slider(value = g, onValueChange = { g = it })
                Slider(value = b, onValueChange = { b = it })
            }
        },
        confirmButton = { TextButton(onClick = { onPick(c); onDismiss() }) { Text("Apply") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun NameDialog(title: String, initial: String, confirm: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton(onClick = { onConfirm(name.trim()); onDismiss() }) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun GroupDialogs(s: BrowserState) {
    val close = { s.groupDialog = null }
    when (val d = s.groupDialog) {
        null -> {}
        is GroupDialog.New -> NameDialog("New group", "", "Create", close) { name ->
            val g = s.newGroup(name)
            d.tabIds.forEach { id -> s.tabs.firstOrNull { it.id == id }?.groupId = g.id }
            s.selection.clear()
            s.openGroup = g.id
        }
        is GroupDialog.Rename -> {
            val g = s.groups.firstOrNull { it.id == d.id }
            if (g != null) NameDialog("Rename group", g.name, "Save", close) { name -> if (name.isNotBlank()) g.name = name }
        }
        is GroupDialog.Recolor -> {
            val g = s.groups.firstOrNull { it.id == d.id }
            if (g != null) ColorPickerDialog("Group color", g.color, { g.color = it }, close)
        }
        is GroupDialog.ConfirmClose -> {
            val g = s.groups.firstOrNull { it.id == d.id }
            if (g != null) {
                val n = s.tabs.count { it.groupId == g.id }
                AlertDialog(
                    onDismissRequest = close,
                    title = { Text("Close group?") },
                    text = { Text("\"${g.name}\" and its $n tabs will be closed. You can bring them back from recently closed tabs.") },
                    confirmButton = { TextButton(onClick = { s.closeGroup(g.id); close() }) { Text("Close group") } },
                    dismissButton = { TextButton(onClick = close) { Text("Cancel") } }
                )
            }
        }
    }
}

// ======================= tab switcher =======================

/** Progress bar showing where you are among the tabs; tap or drag it to jump. */
@Composable
private fun TabProgress(pager: PagerState, count: Int, color: Color, onSeek: (Int) -> Unit) {
    val last = (count - 1).coerceAtLeast(0)
    val pos = (pager.currentPage + pager.currentPageOffsetFraction).coerceIn(0f, last.toFloat())
    val frac = if (last == 0) 1f else pos / last
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.weight(1f).height(32.dp)
                .pointerInput(count) {
                    detectTapGestures { o -> onSeek(((o.x / size.width) * last).roundToInt().coerceIn(0, last)) }
                }
                .pointerInput(count) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        onSeek(((change.position.x / size.width) * last).roundToInt().coerceIn(0, last))
                    }
                },
            contentAlignment = Alignment.CenterStart
        ) {
            Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Color(0x33FFFFFF)))
            Box(Modifier.fillMaxWidth(frac).height(6.dp).clip(RoundedCornerShape(3.dp)).background(color))
        }
        Text("${pager.currentPage + 1} / $count", Modifier.padding(start = 14.dp), color = color, fontSize = 14.sp)
    }
}

@Composable
fun TabSwitcher(s: BrowserState) {
    var menu by remember { mutableStateOf(false) }
    var gMenu by remember { mutableStateOf(false) }
    var moveMenu by remember { mutableStateOf(false) }
    var showClosed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current

    var searchOpen by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val searching = searchOpen && query.isNotBlank()
    val open = if (searching) null else s.openGroup?.takeIf { id -> s.groups.any { it.id == id } }
    val group = s.groups.firstOrNull { it.id == open }
    val top = entriesOf(s)
    // while searching, the carousel shows the matching tabs as a flat list
    val searchResults: List<Entry> = if (!searching) emptyList() else {
        val q = query.trim()
        s.tabs.filter { t ->
            t.title.contains(q, true) || t.url.contains(q, true) ||
                (s.groups.firstOrNull { it.id == t.groupId }?.name?.contains(q, true) == true)
        }.map<Tab, Entry> { TabEntry(it) }
    }
    // flat page list: the open group is expanded into its tabs, so you can still scroll past it
    val pages: List<Entry> = if (searching) searchResults else top.flatMap { e ->
        if (e is GroupEntry && e.group.id == open) {
            if (e.tabs.isEmpty()) listOf<Entry>(e) else e.tabs.map<Tab, Entry> { TabEntry(it) }
        } else listOf<Entry>(e)
    }
    val pagesState = rememberUpdatedState(pages)
    val stripJob = remember { arrayOfNulls<Job>(1) }
    val startHolder = remember { IntArray(1) }
    val pager = key(open, searching) {
        val cur = pages.indexOfFirst { it.holds(s.currentId) }
        val idx = when {
            open == null && s.landOnGroup != null ->
                pages.indexOfFirst { it is GroupEntry && it.group.id == s.landOnGroup }.takeIf { it >= 0 } ?: cur
            open != null -> {
                val curIn = pages.getOrNull(cur).let { it is TabEntry && it.tab.groupId == open }
                if (curIn) cur else pages.indexOfFirst {
                    (it is TabEntry && it.tab.groupId == open) || (it is GroupEntry && it.group.id == open)
                }
            }
            else -> cur
        }.coerceAtLeast(0)
        startHolder[0] = idx
        rememberPagerState(initialPage = idx) { pages.size }
    }
    val entry = pages.getOrNull(pager.currentPage)
    val selTab = (entry as? TabEntry)?.tab
    val accent = accentOf(
        when (entry) {
            is TabEntry -> s.groups.firstOrNull { it.id == entry.tab.groupId }
            is GroupEntry -> entry.group
            null -> null
        }
    )
    val accentLight = lerpColor(accent, Color.White, 0.5f)
    val bg = if (s.oled) Color.Black else Color(0xFF16161A)
    val selecting = s.selection.isNotEmpty()
    val folderCount = pages.count { it is TabEntry && it.tab.groupId == open }
    // closing the last tab of a group keeps you in the (now empty) group
    LaunchedEffect(open, folderCount) {
        if (open != null && folderCount == 0) {
            val i = pagesState.value.indexOfFirst { it is GroupEntry && it.group.id == open }
            if (i >= 0) pager.animateScrollToPage(i)
        }
    }

    LaunchedEffect(pager.currentPage) { menu = false; gMenu = false }
    LaunchedEffect(pager.isScrollInProgress) { if (pager.isScrollInProgress) { menu = false; moveMenu = false; gMenu = false } }
    LaunchedEffect(selecting) { moveMenu = false }
    SideEffect { s.menuUp = menu || moveMenu; s.closeMenus = { menu = false; moveMenu = false } }

    // ----- sideways slide when a group opens or closes -----
    // info = [first page of the group, tabs in it, page you were on inside it]
    val info = remember { IntArray(3) { -1 } }
    if (open != null) {
        info[0] = pages.indexOfFirst { (it is TabEntry && it.tab.groupId == open) || (it is GroupEntry && it.group.id == open) }
        info[1] = folderCount
        info[2] = pager.currentPage
    }
    val composed = remember { IntArray(1) }
    val slideP = remember(open) {
        val skip = s.skipLandSlide
        s.skipLandSlide = false
        Animatable(if (composed[0]++ == 0 || skip) 1f else 0f) // no opening animation when the tab view itself opens
    }
    LaunchedEffect(open) { slideP.animateTo(1f, tween(380, easing = FastOutSlowInEasing)) }
    // closing a group plays the opening backwards: the cards fold back into the group's slot, then the closed view takes over
    val closeP = remember { Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    fun collapseNow() {
        if (closing || s.openGroup == null) return
        closing = true
        scope.launch {
            try {
                closeP.snapTo(0f)
                closeP.animateTo(1f, tween(140, easing = FastOutSlowInEasing))
                s.finishCollapse()
            } finally {
                closing = false
            }
        }
    }
    // closing the last tab of a group: stay inside the group instead of drifting to the tab after it
    LaunchedEffect(open, folderCount) {
        if (open != null && folderCount > 0 && info[0] >= 0) {
            val lo = info[0]
            val hi = lo + folderCount - 1
            val cur = pager.currentPage
            if (cur < lo || cur > hi) pager.animateScrollToPage(cur.coerceIn(lo, hi))
        }
    }

    fun pageStride() = (pager.layoutInfo.pageSize + pager.layoutInfo.pageSpacing).toFloat()

    /** Extra horizontal offset that makes pages slide from their old slot to the new one. */
    fun slideSlots(page: Int): Float {
        val p = if (closing) closeP.value else 1f - slideP.value
        if (p <= 0.001f) return 0f
        val gs = info[0]
        val n = info[1]
        if (gs < 0 || n <= 0) return 0f
        return if (open != null) {
            val c = if (closing) info[2] else startHolder[0]
            when {
                page < gs -> (c - gs) * p
                page < gs + n -> -(page - c) * p           // group tabs fan out from the group's slot
                else -> (c - gs - (n - 1)) * p              // pages after the group are pushed outwards
            }
        } else if (s.landOnGroup != null) {
            val oC = info[2]
            when {
                page < gs -> (gs - oC) * p
                page == gs -> 0f
                else -> (n - 1 + gs - oC) * p               // pages after the group slide back in
            }
        } else 0f
    }

    fun slideShift(page: Int): Float = slideSlots(page) * pageStride()

    // ----- drag to reorder -----
    var pagerOrigin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) } // the pager's place in the window
    var dragId by remember { mutableStateOf<Long?>(null) }
    var dragF by remember { mutableFloatStateOf(0f) } // finger offset from the centre slot, px
    val kicks = remember { mutableStateMapOf<Long, Kick>() }
    var kickNonce by remember { mutableIntStateOf(0) }
    // the dark folder behind a group's tabs is hidden at once while the tabs move (opening or closing), and fades in when they have
    // stopped: while they slide, the translucent boxes of neighbouring pages overlapped (a visible line) and corners were square
    val folderFade = remember { Animatable(0f) }
    LaunchedEffect(open, closing) {
        folderFade.snapTo(0f)
        if (!closing) {
            snapshotFlow { slideP.value }.first { it >= 0.999f }
            folderFade.animateTo(1f, tween(160))
        }
    }
    val folderAlpha = if (slideP.value < 0.999f || closing) 0f else folderFade.value

    // when a card closes, the cards to its right slide in to its place instead of just appearing there
    fun slideAfter(key: Long) {
        val ps = pagesState.value
        val i = ps.indexOfFirst { it.key == key }
        if (i < 0) return
        for (j in i + 1 until ps.size) kicks[ps[j].key] = Kick(++kickNonce, pageStride(), System.nanoTime())
    }
    DisposableEffect(Unit) {
        s.closingHook = { key -> slideAfter(key) }
        onDispose { s.closingHook = null }
    }

    fun trySwap(id: Long, dir: Int): Boolean {
        val ps = pagesState.value
        val i = ps.indexOfFirst { it.key == id }
        val me = ps.getOrNull(i) ?: return false
        val n = ps.getOrNull(i + dir) ?: return false
        if (me is TabEntry) {
            val tab = me.tab
            val ref: List<Tab> = when (n) {
                is TabEntry -> if (n.tab.groupId == tab.groupId) listOf(n.tab) else return false
                is GroupEntry -> if (tab.groupId != null) return false else n.tabs
            }
            if (ref.isEmpty()) return false
            s.moveTabNextTo(tab, ref, after = dir > 0)
        } else if (me is GroupEntry) {
            val ref: List<Tab> = when (n) {
                is TabEntry -> if (n.tab.groupId == null) listOf(n.tab) else return false
                is GroupEntry -> n.tabs
            }
            if (ref.isEmpty()) return false
            s.moveGroupNextTo(me.group.id, ref, after = dir > 0)
        }
        kicks[n.key] = Kick(++kickNonce, dir * pageStride(), System.nanoTime()) // the neighbour slides into the slot we left
        return true
    }

    fun endDrag() {
        val id = dragId ?: return
        val i = pagesState.value.indexOfFirst { it.key == id }
        val pos = pager.currentPage + pager.currentPageOffsetFraction
        kicks[id] = Kick(++kickNonce, dragF - (i - pos) * pageStride(), System.nanoTime()) // glide from the finger to the slot
        dragId = null
        if (i >= 0) scope.launch { pager.animateScrollToPage(i, animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) }
    }

    LaunchedEffect(dragId) {
        val id = dragId ?: return@LaunchedEffect
        var scrolling: Job? = null
        var edgeSince = 0L
        while (true) {
            withFrameNanos { }
            val iD = pagesState.value.indexOfFirst { it.key == id }
            if (iD < 0) break
            val stride = pageStride()
            if (stride <= 0f) continue
            val pos = pager.currentPage + pager.currentPageOffsetFraction
            // the card sits where the finger is; when it passes half a slot it swaps places with that neighbour
            // (the carousel itself stays still, so only the neighbour moves, one slot)
            val gap = dragF - (iD - pos) * stride
            val dir = if (gap > 0.5f * stride) 1 else if (gap < -0.5f * stride) -1 else 0
            if (dir != 0 && trySwap(id, dir)) {
                withFrameNanos { } // let the new order compose before checking again
                continue
            }
            // finger held at the very side of the screen for a moment: bring the next cards into view
            val sd = if (dragF > 0f) 1 else -1
            val away = (iD - pos) * sd // pages between the centre and the slot of the dragged card
            if (abs(dragF) > 0.58f * stride && away > 0.7f) {
                val now = System.nanoTime()
                if (edgeSince == 0L) edgeSince = now
                if (now - edgeSince > 350_000_000L && scrolling?.isActive != true && !pager.isScrollInProgress) {
                    val target = (pager.currentPage + sd).coerceIn(0, pagesState.value.lastIndex)
                    if (target != pager.currentPage) {
                        scrolling = launch { pager.animateScrollToPage(target, animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) }
                    }
                    edgeSince = now
                }
            } else edgeSince = 0L
        }
    }

    // ----- strip: one item per page -----
    val stripItems = pages.mapIndexed { i, e ->
        when (e) {
            is TabEntry -> StripItem(e.key, e.tab, null, 0, i)
            is GroupEntry -> StripItem(e.key, null, e.group, e.tabs.size, i)
        }
    }
    val stripState = rememberLazyListState()
    val density = LocalDensity.current
    var stripW by remember { mutableIntStateOf(0) }
    val gapPx = with(density) { 6.dp.toPx() }
    val itemPx = if (stripW > 0) (stripW - 10 * gapPx) / 11f else with(density) { 29.dp.toPx() } // 11 thumbnails across
    val stepPx = itemPx + gapPx
    val itemDp = with(density) { itemPx.toDp() }
    val edgePad = with(density) { ((stripW - itemPx) / 2f).coerceAtLeast(0f).toDp() } // lets the first and last tab reach the centre
    val sidePadPx = with(density) { 56.dp.toPx() }
    val sizeState = rememberUpdatedState(stripItems.size)
    val stepState = rememberUpdatedState(stepPx)

    // ----- one scroll speed for the whole tab view -----
    // Swiping the cards and scrubbing the thumbnail strip both move the carousel through these two functions, so the
    // sensitivity and inertia settings decide how fast the tab view moves, whichever way it is swiped.
    // pxPerPage is the finger travel that makes one page go by at 100 %: one card width, on the cards and on the strip alike.
    val cardStridePx = { (pager.layoutInfo.pageSize + pager.layoutInfo.pageSpacing).toFloat() }
    val glideAnim = remember { Animatable(0f) } // the glide in progress; its velocity is the carousel's speed
    val cardTracker = remember { VelocityTracker() }
    val stripTracker = remember { VelocityTracker() }
    fun scrubPages(dxPx: Float, pxPerPage: Float) {
        if (pxPerPage > 0f) pager.dispatchRawDelta(-dxPx / pxPerPage * cardStridePx() * (s.scrollSens / 100f))
    }
    fun glide(velocityX: Float, pxPerPage: Float) {
        if (pxPerPage <= 0f) return
        val inertia = s.swipeInertia / 100f
        // up to 50 % the damping falls in a straight line (3 -> 1.6); above that it keeps halving, so the range can go far higher
        val damping = if (inertia <= 0.5f) lerp(3f, 0.2f, inertia) else 1.6f * Math.pow(0.5, ((inertia - 0.5f) / 0.5f).toDouble()).toFloat()
        val stride = cardStridePx()
        val pos = pager.currentPage + pager.currentPageOffsetFraction
        val last = (pager.pageCount - 1).coerceAtLeast(0)
        // the carousel's speed in px/s: the finger's speed, the other way, scaled by the sensitivity setting
        val vFinger = -velocityX * (s.scrollSens / 100f)
        // a flick while the carousel is already moving adds to the speed it has; how much it adds depends on that speed,
        // not on how many flicks there have been
        val running = stripJob[0]?.isActive == true
        val vNow = if (running) glideAnim.velocity else 0f
        val vTotal = if (running && vNow * vFinger > 0f) vNow + vFinger else vFinger
        // fast flicks carry further than in proportion to their speed (the top speed of the glide)
        val boost = 1f + Math.pow((abs(vTotal) / 2500f).toDouble(), 2.5).toFloat().coerceAtMost(180f)
        val travelPx = vTotal / (4.2f * damping) * boost
        var tgt = (pos + travelPx / stride).roundToInt()
        // a quick short flick always turns at least one page
        if (tgt == pos.roundToInt() && abs(vFinger) > 700f) tgt += if (vFinger > 0f) 1 else -1
        tgt = tgt.coerceIn(0, last)
        val distancePx = (tgt - pos) * stride
        val dur = ((200 + 150 * Math.sqrt(Math.abs(tgt - pos).toDouble())) * (0.7f + 0.8f * inertia)).toInt().coerceIn(180, 2600)
        stripJob[0]?.cancel()
        // glide by feeding small scroll steps: animateScrollToPage jumps (teleports) when the distance is long
        stripJob[0] = scope.launch {
            glideAnim.snapTo(0f)
            var done = 0f
            glideAnim.animateTo(distancePx, tween(dur, easing = LinearOutSlowInEasing)) {
                pager.dispatchRawDelta(value - done)
                done = value
            }
            pager.animateScrollToPage(pager.currentPage, animationSpec = spring(stiffness = Spring.StiffnessMedium))
        }
    }
    LaunchedEffect(pager, stripState, stripW, stripItems.size) {
        snapshotFlow { Pair(pager.currentPage + pager.currentPageOffsetFraction, stripState.layoutInfo.viewportSize.width) }
            .collect { (p, vp) ->
                if (vp == 0 || sizeState.value == 0) return@collect
                val fl = floor(p)
                val idx = fl.toInt().coerceIn(0, sizeState.value - 1)
                stripState.scrollToItem(idx, ((p - fl) * stepState.value).roundToInt())
            }
    }

    var opening by remember { mutableStateOf(false) }
    fun openNewTab(priv: Boolean = false) {
        if (opening) return
        opening = true
        val centered = pagesState.value.getOrNull(pager.currentPage)
        val anchor = when (centered) { is TabEntry -> centered.tab; is GroupEntry -> centered.tabs.lastOrNull(); null -> null }
        val t = s.newTab(groupId = if (priv) null else open, after = anchor, priv = priv)
        scope.launch {
            // first slide to the new tab's slot on the right, then go inside it
            withFrameNanos { }; withFrameNanos { }
            val i = pagesState.value.indexOfFirst { it is TabEntry && it.tab.id == t.id }
            if (i >= 0) pager.animateScrollToPage(i, animationSpec = tween(227, easing = FastOutSlowInEasing)) // two thirds of the former 340 ms
            delay(60)
            s.switcherOpen = false
        }
    }

    fun newGroupIds(): List<Long> = if (s.selection.isNotEmpty()) s.selection.toList() else listOfNotNull(selTab?.id)

    var barH by remember { mutableIntStateOf(0) }
    var pagerW by remember { mutableIntStateOf(0) }
    SideEffect { s.bottomBarPx = barH }
    val kb = (WindowInsets.ime.getBottom(density) - WindowInsets.navigationBars.getBottom(density)).coerceAtLeast(0)
    val stripPx = with(density) { (itemDp * 1.75f + 20.dp).toPx() }
    val swKeyPad = with(density) { (kb - barH - stripPx).coerceAtLeast(0f).toDp() }
    Box(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(lerpColor(accent, bg, 0.65f), bg, bg)))
            .pointerInput(Unit) { detectTapGestures { } }
    ) {
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).padding(bottom = swKeyPad)) {
            if (searchOpen) {
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { focus.requestFocus() }
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).focusRequester(focus),
                    placeholder = { Text("Search tabs") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = { IconButton(onClick = { searchOpen = false; query = "" }) { Icon(Icons.Default.Close, "Close search") } },
                    shape = RoundedCornerShape(4.dp)
                )
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { TabProgress(pager, pages.size, accentLight) { i -> scope.launch { pager.scrollToPage(i) } } }
                    IconButton(onClick = { menu = false; moveMenu = false; searchOpen = true }) { Icon(Icons.Default.Search, "Search tabs", tint = Color.White) }
                    Spacer(Modifier.width(4.dp))
                }
            }

            if (pages.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { Text(if (searching) "No matching tabs" else "No tabs", color = Color.White) }
            } else {
                Box(Modifier.weight(1f).fillMaxWidth().onSizeChanged { pagerW = it.width }) {
                HorizontalPager(
                    state = pager, userScrollEnabled = false, // the swipe below moves the pager, at the shared speed
                    contentPadding = PaddingValues(horizontal = 56.dp), pageSpacing = 0.dp,
                    modifier = Modifier.fillMaxSize().onGloballyPositioned { pagerOrigin = it.positionInWindow() }.pointerInput(pager) {
                        // hold a card to pick it up, then drag; this runs before the pager so it can take the gesture over
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            // holding a card's title shows its whole name instead (see HoldableTitle); the card is not picked up
                            val atWindow = down.position + pagerOrigin
                            if (s.titleRects.values.any { it.contains(atWindow) }) return@awaitEachGesture
                            val slop = viewConfiguration.touchSlop
                            var cancelled = false
                            val timedOut = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                                while (!cancelled) {
                                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                                    val c = ev.changes.firstOrNull { it.id == down.id }
                                    if (c == null || c.changedToUpIgnoreConsumed() || (c.position - down.position).getDistance() > slop)
                                        cancelled = true
                                }
                            } == null
                            if (!timedOut) return@awaitEachGesture
                            val cur = pager.currentPage
                            val x = down.position.x
                            val hit = when { x < sidePadPx -> cur - 1; x > size.width - sidePadPx -> cur + 1; else -> cur }
                            val e = pagesState.value.getOrNull(hit) ?: return@awaitEachGesture
                            if (e is GroupEntry && e.group.id == open) return@awaitEachGesture
                            dragF = (hit - (cur + pager.currentPageOffsetFraction)) * pageStride()
                            dragId = e.key
                            if (e is TabEntry && e.tab.id !in s.selection) s.selection.add(e.tab.id) // groups are moved without picking tabs
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            var lastX = x
                            while (true) {
                                val ev = awaitPointerEvent(PointerEventPass.Initial)
                                val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                                c.consume()
                                if (!c.pressed) break
                                dragF += c.position.x - lastX
                                lastX = c.position.x
                            }
                            endDrag()
                        }
                    }.pointerInput(Unit) {
                        // watches every touch point from the first one, so even a very fast flick has enough points for its speed
                        awaitEachGesture {
                            val d = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            cardTracker.resetTracking(); cardTracker.addPosition(d.uptimeMillis, d.position)
                            do {
                                val ev = awaitPointerEvent(PointerEventPass.Initial)
                                ev.changes.forEach { cardTracker.addPosition(it.uptimeMillis, it.position) }
                            } while (ev.changes.any { it.pressed })
                        }
                    }.pointerInput(pager) {
                        // normal swipe on the cards: same speed and inertia as the thumbnail strip
                        detectHorizontalDragGestures(
                            onDragStart = { stripJob[0]?.cancel() },
                            onDragEnd = { glide(cardTracker.calculateVelocity().x, cardStridePx()) },
                            onDragCancel = { scope.launch { pager.animateScrollToPage(pager.currentPage) } }
                        ) { change, dx ->
                            change.consume()
                            scrubPages(dx, cardStridePx())
                        }
                    }
                ) { page ->
                    val e = pages.getOrNull(page)
                    val isCur = page == pager.currentPage
                    val scaleMod = Modifier // every card keeps the same size while scrolling
                    val extra: () -> Float = { slideShift(page) }
                    when (e) {
                        is TabEntry -> {
                            val tab = e.tab
                            val dragged = tab.id == dragId
                            val shift: () -> Float =
                                if (dragged) {
                                    { dragF - (page - (pager.currentPage + pager.currentPageOffsetFraction)) * pageStride() }
                                } else {
                                    { 0f }
                                }
                            if (group != null && tab.groupId == open) {
                                val first = (pages.getOrNull(page - 1) as? TabEntry)?.tab?.groupId != open
                                val last = (pages.getOrNull(page + 1) as? TabEntry)?.tab?.groupId != open
                                val z = if (dragged) 5f else (1f - (page - info[0]).coerceAtLeast(0) * 0.01f).coerceAtLeast(0.01f)
                                FolderPanel(first, last, folderAlpha, Modifier.zIndex(z), extra) {
                                    Spacer(Modifier.height(64.dp))
                                    Box(Modifier.weight(1f).fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) {
                                        TabCard(s, tab, tab.id == s.currentId, tab.id in s.selection, dragged, kicks[tab.id], shift, { 0f },
                                            scaleMod.padding(top = 4.dp))
                                    }
                                }
                            } else {
                                TabCard(s, tab, tab.id == s.currentId, tab.id in s.selection, dragged, kicks[tab.id], shift, extra,
                                    Modifier.padding(horizontal = 6.dp, vertical = 12.dp).then(scaleMod))
                            }
                        }
                        is GroupEntry -> if (e.group.id == open) {
                            FolderPanel(true, true, folderAlpha, Modifier.zIndex(0.5f), extra) {
                                Spacer(Modifier.height(64.dp))
                                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text("No tabs in this group", color = Color.White)
                                        TextButton(onClick = { s.deleteGroup(e.group.id) }) { Text("Delete group") }
                                    }
                                }
                            }
                        } else {
                            val gDragged = e.group.id == dragId
                            val gShift: () -> Float =
                                if (gDragged) {
                                    { dragF - (page - (pager.currentPage + pager.currentPageOffsetFraction)) * pageStride() }
                                } else {
                                    { 0f }
                                }
                            GroupCard(s, e, e.tabs.any { it.id == s.currentId }, gDragged, kicks[e.group.id], gShift, extra,
                                Modifier.padding(horizontal = 6.dp, vertical = 12.dp).then(scaleMod)
                            ) { if (s.menuUp) s.closeMenus?.invoke() else if (s.selection.isEmpty()) s.openGroup = e.group.id }
                        }
                        null -> {}
                    }
                }
                if (group != null) {
                    // one header for the whole folder: it stays put while you browse inside the group
                    // and slides away together with the folder at its ends
                    Box(
                        Modifier.fillMaxWidth().padding(top = 8.dp).layout { m, c ->
                            // the header spans the visible part of the folder, so it can be wider than one tab
                            val st = pageStride()
                            val pos = pager.currentPage + pager.currentPageOffsetFraction
                            val gs = info[0].coerceAtLeast(0)
                            val n = info[1].coerceAtLeast(1)
                            val lf = sidePadPx + (gs - pos) * st
                            val rf = sidePadPx + (gs + n - pos) * st
                            val margin = 8.dp.toPx()
                            val shift = slideShift(pos.roundToInt().coerceIn(gs, gs + n - 1))
                            val left = maxOf(lf, margin) + shift
                            val right = minOf(rf, c.maxWidth - margin) + shift
                            val w = (right - left).coerceAtLeast(0f).roundToInt()
                            val p = m.measure(androidx.compose.ui.unit.Constraints(minWidth = w, maxWidth = w, minHeight = 0, maxHeight = c.maxHeight))
                            layout(c.maxWidth, p.height) { p.placeRelative(left.roundToInt(), 0) }
                        }
                    ) {
                        GroupHeader(
                            group, folderCount, true, gMenu, { gMenu = it }, { collapseNow() },
                            {
                                // a random tab of this group (not the one already open, if there are others)
                                val inGroup = s.tabs.filter { it.groupId == group.id }
                                val pool = inGroup.filter { it.id != s.currentId }.ifEmpty { inGroup }
                                if (pool.isNotEmpty()) { s.currentId = pool.random().id; s.switcherOpen = false }
                            },
                            { s.groupDialog = GroupDialog.Rename(group.id) },
                            { s.groupDialog = GroupDialog.Recolor(group.id) },
                            { s.sortGroup(group.id) },
                            { s.deleteGroup(group.id) }, { s.groupDialog = GroupDialog.ConfirmClose(group.id) }
                        )
                    }
                }
                }
            }
        }

        // ----- thumbnail strip: drag along it to scrub through the carousel -----
        LazyRow(
            state = stripState, userScrollEnabled = false,
            contentPadding = PaddingValues(horizontal = edgePad), horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().height(itemDp * 1.75f + 20.dp).onSizeChanged { stripW = it.width }.pointerInput(Unit) {
                awaitEachGesture {
                    val d = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    stripTracker.resetTracking(); stripTracker.addPosition(d.uptimeMillis, d.position)
                    do {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        ev.changes.forEach { stripTracker.addPosition(it.uptimeMillis, it.position) }
                    } while (ev.changes.any { it.pressed })
                }
            }.pointerInput(pager) {
                detectHorizontalDragGestures(
                    onDragStart = { stripJob[0]?.cancel() },
                    onDragEnd = { glide(stripTracker.calculateVelocity().x, cardStridePx()) },
                    onDragCancel = { scope.launch { pager.animateScrollToPage(pager.currentPage) } }
                ) { change, dx ->
                    change.consume()
                    scrubPages(dx, cardStridePx())
                }
            }
        ) {
            itemsIndexed(stripItems, key = { _, item -> item.key }) { idx, item ->
                val isSel = idx == pager.currentPage
                // placement animation only: a fade-in here made items blink while the strip scrolled
                val sliding = slideP.value < 1f || closing
                val place = Modifier
                    .animateItem(
                        fadeInSpec = null, fadeOutSpec = null,
                        placementSpec = if (sliding) null
                        else spring<IntOffset>(stiffness = Spring.StiffnessMediumLow)
                    )
                    .graphicsLayer { translationX = slideSlots(idx) * stepPx } // same sideways slide as the carousel
                val t = item.tab
                if (t != null) {
                    val gc = s.groups.firstOrNull { it.id == t.groupId }?.color
                    val bmp = rememberThumb(s, t, small = true)
                    val picked = t.id in s.selection
                    Box(
                        place.width(itemDp).height(itemDp * 1.75f)
                            .clip(RoundedCornerShape(5.dp)).background(Color(0xFF1E1E1E))
                            .then(
                                if (picked) Modifier.border(2.dp, accentLight, RoundedCornerShape(5.dp))
                                else if (t.isPrivate) Modifier.border(1.dp, PRIVATE_COLOR, RoundedCornerShape(5.dp))
                                else if (gc != null) Modifier.border(1.dp, gc, RoundedCornerShape(5.dp))
                                else Modifier
                            )
                            .clickable { scope.launch { pager.animateScrollToPage(item.pageIndex) } }
                    ) {
                        if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(),
                            contentScale = WidthFirst, alignment = Alignment.TopCenter)
                    }
                } else {
                    val g = item.group!!
                    Box(
                        place.size(itemDp)
                            .clip(RoundedCornerShape(6.dp)).background(Color(0x33FFFFFF))
                            .clickable {
                                if (isSel && s.selection.isEmpty()) s.openGroup = g.id
                                else scope.launch { pager.animateScrollToPage(item.pageIndex) }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(Modifier.size(itemDp * 0.66f).background(g.color, CircleShape), contentAlignment = Alignment.Center) {
                            Text("${item.count}", fontSize = 9.sp, color = Color.Black, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // ----- bottom bar: flat, full width; buttons in equal slots so the + sits dead centre -----
        Surface(
            Modifier.fillMaxWidth().onSizeChanged { barH = it.height }
                .drawWithContent { drawContent(); drawLine(Color(0x22FFFFFF), Offset(0f, 0f), Offset(size.width, 0f), 1f) },
            shape = RectangleShape, color = MaterialTheme.colorScheme.surface
        ) {
            if (selecting) {
                Row(Modifier.padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { s.selection.clear() }) { Icon(Icons.Default.Close, "Cancel selection") }
                    Text("${s.selection.size} selected", Modifier.weight(1f).padding(start = 4.dp), fontSize = 16.sp)
                    TextButton(onClick = { moveMenu = !moveMenu }) { Text("Move to group") }
                    IconButton(onClick = { s.closeSelected() }) { Icon(Icons.Default.Delete, "Close selected tabs") }
                }
            } else {
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Slot { IconButton(onClick = { s.switcherOpen = false }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to page") } }
                    Slot { IconButton(onClick = { showClosed = true }) { Icon(Icons.Default.History, "Recently closed tabs") } }
                    Slot {
                        FloatingActionButton(
                            onClick = { openNewTab() },
                            containerColor = accentLight, contentColor = Color.Black
                        ) { Icon(Icons.Default.Add, "New tab") }
                    }
                    Slot { TabCountButton(s.tabs.size) { s.switcherOpen = false } }
                    Slot { IconButton(onClick = { menu = !menu }) { Icon(Icons.Default.MoreVert, "Menu") } }
                }
            }
        }
    }

    // menus float over the content, flush with the top of the bar, so the bar never moves
    val barDp = with(density) { barH.toDp() }
    val panelColor = MaterialTheme.colorScheme.surface
    BarMenu(menu && !selecting, barDp, panelColor) {
        Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
            PanelItem({ Icon(Icons.Default.VisibilityOff, null) }, "New private tab") { menu = false; openNewTab(priv = true) }
            PanelItem({ Icon(Icons.Default.Add, null) }, "New group") { menu = false; s.groupDialog = GroupDialog.New(newGroupIds()) }
            PanelItem({ Icon(Icons.Default.Settings, null) }, "Settings") { menu = false; s.settingsOpen = true }
        }
    }
    BarMenu(moveMenu && selecting, barDp, panelColor) {
        Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
            s.groups.forEach { g -> PanelItem({ Dot(g.color) }, g.name) { moveMenu = false; s.moveSelectedTo(g.id) } }
            PanelItem({ Icon(Icons.Default.Add, null) }, "New group…") { moveMenu = false; s.groupDialog = GroupDialog.New(newGroupIds()) }
            PanelItem({ Icon(Icons.Default.Close, null) }, "No group") { moveMenu = false; s.moveSelectedTo(null) }
        }
    }
    }

    if (showClosed) RecentlyClosedSheet(s) { showClosed = false }
}

/** Dark rounded "folder" behind the tabs of the open group; consecutive pages join up seamlessly. */
@Composable
private fun FolderPanel(first: Boolean, last: Boolean, bgAlpha: Float, modifier: Modifier, shift: () -> Float, content: @Composable ColumnScope.() -> Unit) {
    val r = 32.dp
    val shape = RoundedCornerShape(
        topStart = if (first) r else 0.dp, bottomStart = if (first) r else 0.dp,
        topEnd = if (last) r else 0.dp, bottomEnd = if (last) r else 0.dp
    )
    Column(
        modifier.fillMaxSize()
            .graphicsLayer { translationX = shift() }
            .padding(vertical = 8.dp)
            .background(Color.Black.copy(alpha = 0.333f * bgAlpha), shape), // drawn, not clipped, so a dragged card can leave the panel
        content = content
    )
}

@Composable
private fun GroupHeader(
    g: TabGroup, count: Int, visible: Boolean, menuOpen: Boolean, onMenu: (Boolean) -> Unit,
    onCollapse: () -> Unit, onRandom: () -> Unit, onRename: () -> Unit, onRecolor: () -> Unit, onSort: () -> Unit,
    onUngroup: () -> Unit, onCloseGroup: () -> Unit
) {
    if (visible) {
        Row(Modifier.fillMaxWidth().height(64.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).background(g.color, CircleShape), contentAlignment = Alignment.Center) {
                Text("$count", color = Color.Black, fontWeight = FontWeight.Bold)
            }
            Text(g.name, Modifier.weight(1f).padding(horizontal = 12.dp), color = Color.White, fontSize = 24.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconButton(onClick = onCollapse) {
                Icon(Icons.Default.UnfoldLess, "Collapse group", Modifier.graphicsLayer { rotationZ = 45f }, tint = Color.White)
            }
            IconButton(onClick = onRandom) { Icon(Icons.Default.Shuffle, "Open a random tab of the group", tint = Color.White) }
            Box {
                IconButton(onClick = { onMenu(true) }) { Icon(Icons.Default.MoreVert, "Group menu", tint = Color.White) }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { onMenu(false) }) {
                    DropdownMenuItem(text = { Text("Rename group") }, onClick = { onMenu(false); onRename() })
                    DropdownMenuItem(text = { Text("Change color") }, onClick = { onMenu(false); onRecolor() })
                    DropdownMenuItem(text = { Text("Sort by website") }, onClick = { onMenu(false); onSort() })
                    DropdownMenuItem(text = { Text("Ungroup tabs") }, onClick = { onMenu(false); onUngroup() })
                    DropdownMenuItem(text = { Text("Close group") }, onClick = { onMenu(false); onCloseGroup() })
                }
            }
        }
    } else {
        Spacer(Modifier.height(64.dp))
    }
}

@Composable
private fun TabCard(
    s: BrowserState, tab: Tab, isSel: Boolean, picked: Boolean, lifted: Boolean,
    kick: Kick?, dragShift: () -> Float, extra: () -> Float, modifier: Modifier
) {
    val group = s.groups.firstOrNull { it.id == tab.groupId }
    val acc = if (tab.isPrivate) PRIVATE_COLOR else accentOf(group)
    val container = if (isSel) lerpColor(acc, Color.White, 0.6f) else MaterialTheme.colorScheme.surfaceContainerHigh
    val onC = if (isSel) Color(0xFF2B0B0D) else Color.White
    val bmp = rememberThumb(s, tab)
    val fresh = kick != null && System.nanoTime() - kick.at < 400_000_000L
    val slide = remember(tab.id, kick) { Animatable(if (fresh) kick.from else 0f) }
    LaunchedEffect(kick) { if (fresh) slide.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMedium)) }
    Card(
        // translation is the OUTERMOST layer: the dimming layer inside it moves with the card instead of clipping it
        modifier = Modifier
            .graphicsLayer {
                translationX = slide.value + dragShift() + extra()
                val sc = if (lifted) 1.05f else 1f
                scaleX = sc; scaleY = sc
            }
            .zIndex(if (lifted) 5f else 0f)
            .then(modifier)
            .fillMaxSize()
            .swipeToClose(tab.id) { s.closeTabSliding(tab) }
            .pointerInput(tab.id) {
                detectTapGestures(onTap = {
                    if (s.menuUp) { s.closeMenus?.invoke(); return@detectTapGestures } // no opening tabs while a menu is up
                    if (s.selection.isNotEmpty()) {
                        if (tab.id in s.selection) s.selection.remove(tab.id) else s.selection.add(tab.id)
                    } else { s.currentId = tab.id; s.switcherOpen = false }
                })
            },
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = container),
        elevation = CardDefaults.cardElevation(defaultElevation = if (lifted) 16.dp else 0.dp),
        border = if (picked) BorderStroke(3.dp, Color.White) else null
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                val fav = rememberFavicon(s, if (tab.home) "" else tab.url)
                Box(
                    Modifier.size(24.dp).background(if (picked) Color.White else if (fav != null) Color(0xEEFFFFFF) else acc, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    if (picked) Icon(Icons.Default.Check, null, Modifier.size(16.dp), tint = Color.Black)
                    else if (fav != null) Image(fav.asImageBitmap(), null, Modifier.size(16.dp).clip(CircleShape))
                }
                HoldableTitle(
                    s, tab.id, (if (tab.isPrivate) "Private · " else "") + (if (tab.home) "New tab" else tab.title.ifBlank { tab.url.ifBlank { "New tab" } }),
                    onC, Modifier.weight(1f).padding(horizontal = 10.dp)
                )
                IconButton(onClick = { s.closeTabSliding(tab) }) { Icon(Icons.Default.Close, "Close tab", tint = onC) }
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(start = 6.dp, end = 6.dp, bottom = 6.dp)
                .clip(RoundedCornerShape(18.dp)).background(Color.Black)) {
                if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(),
                    contentScale = WidthFirst, alignment = Alignment.TopCenter)
                else Text(if (tab.url.isEmpty()) "New tab" else tab.url, Modifier.align(Alignment.Center).padding(16.dp), color = Color.White)
            }
        }
    }
}

/** A collapsed group in the top-level carousel: 2-column grid of its first tabs, "+N" for the rest. */
@Composable
private fun GroupCard(
    s: BrowserState, e: GroupEntry, isSel: Boolean, lifted: Boolean, kick: Kick?, dragShift: () -> Float,
    extra: () -> Float, modifier: Modifier, onOpen: () -> Unit
) {
    val g = e.group
    val container = if (isSel) lerpColor(g.color, Color.White, 0.6f) else MaterialTheme.colorScheme.surfaceContainerHigh
    val onC = if (isSel) Color(0xFF2B0B0D) else Color.White
    val fresh = kick != null && System.nanoTime() - kick.at < 400_000_000L
    val slide = remember(g.id, kick) { Animatable(if (fresh) kick.from else 0f) }
    LaunchedEffect(kick) { if (fresh) slide.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMedium)) }
    Card(
        modifier = Modifier
            .graphicsLayer {
                translationX = slide.value + dragShift() + extra()
                val sc = if (lifted) 1.05f else 1f
                scaleX = sc; scaleY = sc
            }
            .zIndex(if (lifted) 5f else 0f)
            .then(modifier)
            .fillMaxSize()
            .clip(RoundedCornerShape(24.dp)) // the press highlight is cut to the card's rounded shape
            .clickable(onClick = onOpen),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = container)
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(26.dp).background(g.color, CircleShape), contentAlignment = Alignment.Center) {
                    Text("${e.tabs.size}", fontSize = 12.sp, color = Color.Black, fontWeight = FontWeight.Bold)
                }
                HoldableTitle(s, g.id, g.name, onC, Modifier.weight(1f).padding(horizontal = 10.dp))
                IconButton(onClick = { s.groupDialog = GroupDialog.ConfirmClose(g.id) }) { Icon(Icons.Default.Close, "Close group", tint = onC) }
            }
            Column(Modifier.weight(1f).fillMaxWidth().padding(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(3) { r ->
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        repeat(2) { c ->
                            val i = r * 2 + c
                            val more = i == 5 && e.tabs.size > 6
                            Box(
                                Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(14.dp))
                                    .background(if (i < e.tabs.size && !more) Color.Black else Color(0x26FFFFFF)),
                                contentAlignment = Alignment.Center
                            ) {
                                if (more) Text("+${e.tabs.size - 5}", color = onC, fontSize = 20.sp)
                                else if (i < e.tabs.size) {
                                    val bmp = rememberThumb(s, e.tabs[i], small = true)
                                    if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(),
                                        contentScale = WidthFirst, alignment = Alignment.TopCenter)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}


/** A small icon button for the address bar's own edit menu. */
@Composable
private fun EditButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) { Icon(icon, label, Modifier.size(20.dp)) }
}


/**
 * The browser's own scroll bar. Normally only a thin line that shows while the page scrolls. After a fast scroll it grows into
 * a dark handle that can be grabbed and dragged to move through the page quickly, and shrinks back to the line when scrolling
 * stops. It works the same in the reader view, whose numbers come from the reader itself. Its length follows the visible
 * page area, so it does not change with anything else on the screen.
 */
@Composable
private fun PageScrollBar(s: BrowserState, modifier: Modifier) {
    val fade = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        snapshotFlow { s.sbStamp }.collectLatest {
            fade.snapTo(1f)
            delay(if (s.sbFast) 1800 else 700)
            if (s.sbDragging) return@collectLatest
            fade.animateTo(0f, tween(300))
            s.sbFast = false
        }
    }
    // 0 = the thin line, 1 = the handle; the change between them is animated
    val grow by animateFloatAsState(if (s.sbFast) 1f else 0f, tween(200, easing = FastOutSlowInEasing), label = "scrollbar")
    val density = LocalDensity.current
    val lineColor = MaterialTheme.colorScheme.onSurface
    val handleColor = Color.Black // the same OLED black as the rotation button
    BoxWithConstraints(modifier.fillMaxHeight().width(56.dp)) {
        val visible = with(density) { maxHeight.toPx() }
        val range = s.sbRange
        val extent = s.sbExtent
        val a = fade.value
        if (a > 0.01f && extent > 0f && range > extent * 1.05f) {
            val maxScroll = (range - extent).coerceAtLeast(1f)
            val fraction = (s.sbY / maxScroll).coerceIn(0f, 1f)
            val lineLen = (visible * extent / range).coerceIn(with(density) { 28.dp.toPx() }, visible)
            val handleLen = with(density) { 64.dp.toPx() }.coerceAtMost(visible)
            val len = lineLen + (handleLen - lineLen) * grow
            val top = fraction * (visible - len)
            Canvas(Modifier.matchParentSize()) {
                val lineW = 3.dp.toPx()
                val handleW = 26.dp.toPx()
                val w = lineW + (handleW - lineW) * grow
                val xLine = size.width - 6.dp.toPx()
                val xHandle = size.width - handleW - 2.dp.toPx()
                val x = xLine + (xHandle - xLine) * grow
                val radius = androidx.compose.ui.geometry.CornerRadius((1.5f + (13f - 1.5f) * grow).dp.toPx())
                val fill = androidx.compose.ui.graphics.lerp(lineColor.copy(alpha = a * 0.5f), handleColor.copy(alpha = 0.95f * a), grow)
                drawRoundRect(fill, androidx.compose.ui.geometry.Offset(x, top), androidx.compose.ui.geometry.Size(w, len), radius)
                if (grow > 0.02f) {
                    // a thin light edge, so the dark handle shows on dark pages too
                    drawRoundRect(Color.White.copy(alpha = 0.22f * a * grow), androidx.compose.ui.geometry.Offset(x, top),
                        androidx.compose.ui.geometry.Size(w, len), radius, style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
                    // three short lines on the handle: something to grab
                    for (i in -1..1) {
                        val y = top + len / 2 + i * 7.dp.toPx()
                        drawLine(Color.White.copy(alpha = 0.7f * a * grow), androidx.compose.ui.geometry.Offset(x + 7.dp.toPx(), y),
                            androidx.compose.ui.geometry.Offset(x + w - 7.dp.toPx(), y), 2.dp.toPx())
                    }
                }
            }
            if (s.sbFast) {
                val topNow by rememberUpdatedState(top)
                val visibleNow by rememberUpdatedState(visible)
                val lenNow by rememberUpdatedState(len)
                val maxScrollNow by rememberUpdatedState(maxScroll)
                // only the handle itself takes touches, so the page can still be touched everywhere else
                Box(
                    Modifier.align(Alignment.TopEnd).offset { IntOffset(0, top.roundToInt()) }
                        .size(48.dp, with(density) { len.toDp() })
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                s.sbDragging = true
                                s.sbFast = true
                                val grab = down.position.y
                                try {
                                    do {
                                        val ev = awaitPointerEvent()
                                        val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                                        // where the finger is in the track, minus where on the handle it took hold
                                        val wanted = c.position.y + topNow - grab
                                        val f = (wanted / (visibleNow - lenNow).coerceAtLeast(1f)).coerceIn(0f, 1f)
                                        s.scrollCurrentTo((f * maxScrollNow).toInt())
                                        c.consume()
                                    } while (ev.changes.any { it.pressed })
                                } finally {
                                    s.sbDragging = false
                                    s.sbStamp++
                                }
                            }
                        }
                )
            }
        }
    }
}


/**
 * How a thumbnail is fitted to its card: the width always fits exactly, so the picture never gets narrower or wider when the
 * card changes height (a search raises the tab view and shortens the cards). Too much height is cropped from the bottom; only if
 * the picture is too short to fill the card is it stretched, and only in height.
 */
private object WidthFirst : ContentScale {
    override fun computeScaleFactor(srcSize: androidx.compose.ui.geometry.Size, dstSize: androidx.compose.ui.geometry.Size): androidx.compose.ui.layout.ScaleFactor {
        val sx = dstSize.width / srcSize.width
        val sy = dstSize.height / srcSize.height
        return androidx.compose.ui.layout.ScaleFactor(sx, maxOf(sx, sy))
    }
}


/**
 * The name on a card. It is cut with "..." when it is too long. Hold it and the whole name shows in a small window under it, which
 * stays until you touch somewhere else (like the name that shows when the mouse rests on a tab in a desktop browser). While a
 * title is held the card is not picked up.
 */
@Composable
private fun HoldableTitle(s: BrowserState, key: Long, text: String, color: Color, modifier: Modifier) {
    var open by remember { mutableStateOf(false) }
    DisposableEffect(key) { onDispose { s.titleRects.remove(key) } }
    Box(
        modifier
            .onGloballyPositioned { c -> s.titleRects[key] = c.boundsInWindow() }
            .pointerInput(text) { detectTapGestures(onLongPress = { open = true }) }
    ) {
        Text(text, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
        if (open) {
            Popup(
                popupPositionProvider = object : PopupPositionProvider {
                    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
                        val x = anchorBounds.left.coerceIn(16, (windowSize.width - popupContentSize.width - 16).coerceAtLeast(16))
                        return IntOffset(x, anchorBounds.bottom + 10)
                    }
                },
                onDismissRequest = { open = false },
                properties = PopupProperties(focusable = true, dismissOnBackPress = true, dismissOnClickOutside = true)
            ) {
                Surface(shape = RoundedCornerShape(10.dp), color = Color.Black, border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)), shadowElevation = 6.dp) {
                    Text(text, color = Color.White, fontSize = 15.sp, modifier = Modifier.widthIn(max = 300.dp).padding(horizontal = 14.dp, vertical = 10.dp))
                }
            }
        }
    }
}
