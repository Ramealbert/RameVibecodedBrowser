package com.example.carouselbrowser

/* ImportScreen: the "Add links" tool in Settings. Paste or pick a file, choose tabs, bookmarks or history, optionally a new group. */

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One tool for adding links in bulk: paste them or load a file, and choose what they become. */
@Composable
fun ImportScreen(s: BrowserState) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var target by remember { mutableStateOf("tabs") } // "bookmarks" | "tabs" | "history"
    var text by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var skipDup by remember { mutableStateOf(true) }
    var inGroup by remember { mutableStateOf(true) }
    var groupName by remember { mutableStateOf("Imported") }

    fun process(bytes: ByteArray) {
        scope.launch {
            busy = true
            result = when (target) {
                "bookmarks" -> {
                    val l = withContext(Dispatchers.Default) { Importer.bookmarks(bytes) }
                    "Added ${s.importBookmarks(l, skipDup)} bookmarks (${l.size} links found)"
                }
                "history" -> {
                    val l = withContext(Dispatchers.IO) { Importer.history(ctx, bytes) }
                    "Added ${s.importHistory(l)} history entries (${l.size} found)"
                }
                else -> {
                    val u = withContext(Dispatchers.Default) { Importer.urls(bytes) }
                    "Opened ${s.importTabs(u, if (inGroup) groupName.ifBlank { "Imported" } else null, skipDup)} tabs (${u.size} links found)"
                }
            }
            busy = false
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            val bytes = withContext(Dispatchers.IO) { Importer.read(ctx, uri) }
            busy = false
            if (bytes == null) result = "Could not read that file" else process(bytes)
        }
    }

    Surface(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { s.importOpen = false }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Text("Add links", Modifier.padding(start = 8.dp), fontSize = 22.sp)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
                Text(
                    "Paste links or load a file and every link in it is added. Plain lists, bookmark exports " +
                        "(HTML or the Opera/Chrome \"Bookmarks\" file), history databases and session files all work.",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text("Add them as", Modifier.padding(top = 16.dp, bottom = 4.dp), fontSize = 16.sp, color = MaterialTheme.colorScheme.primary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = target == "tabs", onClick = { target = "tabs" }, label = { Text("Open tabs") })
                    FilterChip(selected = target == "bookmarks", onClick = { target = "bookmarks" }, label = { Text("Bookmarks") })
                    FilterChip(selected = target == "history", onClick = { target = "history" }, label = { Text("History") })
                }
                if (target == "tabs") {
                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Switch(checked = inGroup, onCheckedChange = { inGroup = it })
                        Text("Open them in a new group", Modifier.padding(start = 12.dp))
                    }
                    if (inGroup) OutlinedTextField(
                        value = groupName, onValueChange = { groupName = it }, singleLine = true,
                        label = { Text("Group name") }, modifier = Modifier.padding(top = 4.dp)
                    )
                }
                if (target != "history") Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = skipDup, onCheckedChange = { skipDup = it })
                    Text("Skip links that already exist", Modifier.padding(start = 12.dp))
                }
                OutlinedTextField(
                    value = text, onValueChange = { text = it }, minLines = 5, maxLines = 12,
                    placeholder = { Text("Paste links here, one per line") },
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp)
                )
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
                        text = if (text.isBlank()) clip else text + "\n" + clip
                    }) { Text("Paste") }
                    Button(onClick = { process(text.toByteArray()); text = "" }, enabled = !busy && text.isNotBlank()) { Text("Add") }
                    OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !busy) { Text("From file…") }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 12.dp))
                if (result.isNotEmpty()) Text(result, Modifier.padding(vertical = 12.dp), fontSize = 15.sp)
                Spacer(Modifier.height(32.dp))
            }
        }
    }
}
