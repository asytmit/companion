package tools.fmc.companion

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject

private const val PREFS = "fmc_notes_store"
private const val KEY_LIST = "notes_json"
private const val KEY_GLASS = "liquid_glass"
private const val WATCH_PKG = "notes"
private const val WATCH_MAX_BYTES = 16_000
private const val CHUNK_BYTES = 2_000
private const val MAX_CHUNKS = 8

data class NoteItem(
    val id: Long,
    val title: String,
    val body: String,
    val enabled: Boolean = true,
)

private object NoteRepo {
    fun load(context: Context): List<NoteItem> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_LIST, null) ?: return defaultNotes()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                NoteItem(
                    id = o.optLong("id", i.toLong() + 1),
                    title = o.optString("title", "Заметка"),
                    body = o.optString("body", ""),
                    enabled = o.optBoolean("enabled", true),
                )
            }
        }.getOrElse { defaultNotes() }
    }

    fun isGlass(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_GLASS, true)

    fun setGlass(context: Context, glass: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_GLASS, glass).apply()
    }

    fun saveAndSync(context: Context, items: List<NoteItem>): Int {
        val arr = JSONArray()
        items.forEach { n ->
            arr.put(JSONObject().apply {
                put("id", n.id)
                put("title", n.title)
                put("body", n.body)
                put("enabled", n.enabled)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LIST, arr.toString()).apply()

        val payload = buildWatchPayload(items)
        val chunks = splitUtf8Chunks(payload, CHUNK_BYTES, WATCH_MAX_BYTES)
        val store = appStorage(context)
        runCatching {
            chunks.forEachIndexed { idx, bytes ->
                store.put(WATCH_PKG, "${idx + 1}", bytes)
            }
            for (idx in (chunks.size + 1)..MAX_CHUNKS) {
                store.delete(WATCH_PKG, "$idx")
            }
        }
        return chunks.sumOf { it.size }
    }

    fun buildWatchPayload(items: List<NoteItem>): String =
        items.filter { it.enabled }.joinToString("\n\n") { n ->
            val t = n.title.trim().ifEmpty { "Заметка" }
            val b = n.body.trim()
            if (b.isEmpty()) "=== $t" else "=== $t\n$b"
        }

    private fun defaultNotes() = listOf(
        NoteItem(
            id = 1L,
            title = "Билет 1: Проверка",
            body = "Заметки теперь передаются с телефона по Bluetooth без интернета!\nДобавляй свои билеты и жми Обновить на часах.",
            enabled = true,
        )
    )
}

private fun splitUtf8Chunks(text: String, chunkMax: Int, totalMax: Int): List<ByteArray> {
    val all = text.toByteArray(Charsets.UTF_8)
    val limit = minOf(all.size, totalMax)
    if (limit == 0) return emptyList()
    val out = mutableListOf<ByteArray>()
    var pos = 0
    while (pos < limit && out.size < MAX_CHUNKS) {
        var end = minOf(pos + chunkMax, limit)
        while (end > pos && end < all.size && (all[end].toInt() and 0xC0) == 0x80) {
            end--
        }
        if (end == pos) end = minOf(pos + chunkMax, limit)
        out += all.copyOfRange(pos, end)
        pos = end
    }
    return out
}

private fun parseBatchImport(raw: String, baseId: Long): List<NoteItem> {
    val lines = raw.lines()
    val result = mutableListOf<NoteItem>()
    var curTitle: String? = null
    val buf = StringBuilder()
    var seq = 0L

    fun flush() {
        val body = buf.toString().trim()
        val title = curTitle?.trim()
        if (!title.isNullOrEmpty() || body.isNotEmpty()) {
            seq++
            result += NoteItem(
                id = baseId + seq,
                title = title?.ifEmpty { "Билет $seq" } ?: "Заметка $seq",
                body = body,
                enabled = true,
            )
        }
        buf.clear()
    }

    for (line in lines) {
        if (line.trimStart().startsWith("===")) {
            if (curTitle != null || buf.isNotBlank()) flush()
            curTitle = line.trimStart().removePrefix("===").trim()
        } else {
            if (buf.isNotEmpty()) buf.append('\n')
            buf.append(line)
        }
    }
    flush()
    return result
}

@Composable
fun NotesScreen(model: AppModel) {
    val context = LocalContext.current
    var glass by remember { mutableStateOf(NoteRepo.isGlass(context)) }
    var notes by remember { mutableStateOf(NoteRepo.load(context)) }
    var syncedBytes by remember { mutableStateOf(NoteRepo.saveAndSync(context, notes)) }
    var editing by remember { mutableStateOf<NoteItem?>(null) }
    var importing by remember { mutableStateOf(false) }
    var banner by remember { mutableStateOf<String?>(null) }

    val startServices = withBluetooth { model.switchServices(true) }

    fun persist(next: List<NoteItem>, msg: String? = null) {
        notes = next
        syncedBytes = NoteRepo.saveAndSync(context, next)
        if (msg != null) banner = msg
    }

    Box(Modifier.fillMaxSize()) {
        if (glass) {
            LiquidGlassBackdrop()
        } else {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            "Заметки",
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (glass) Color.White else MaterialTheme.colorScheme.onBackground,
                        )
                        SingleChoiceSegmentedButtonRow {
                            SegmentedButton(
                                selected = glass,
                                onClick = { glass = true; NoteRepo.setGlass(context, true) },
                                shape = SegmentedButtonDefaults.itemShape(0, 2),
                            ) { Text("Стекло", fontSize = 12.sp) }
                            SegmentedButton(
                                selected = !glass,
                                onClick = { glass = false; NoteRepo.setGlass(context, false) },
                                shape = SegmentedButtonDefaults.itemShape(1, 2),
                            ) { Text("Material 3", fontSize = 12.sp) }
                        }
                    }

                    if (!model.services) {
                        ThemedContainer(glass) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(Icons.Default.Warning, null, tint = Color(0xFFFFC700))
                                Text(
                                    "Фоновый Bluetooth-сервис выключен — часы не получат заметки.",
                                    color = if (glass) Color.White else MaterialTheme.colorScheme.onSurface,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            Button(
                                onClick = startServices,
                                modifier = Modifier.fillMaxWidth(),
                                shape = CircleShape,
                            ) { Text("Включить сервис") }
                        }
                    }

                    ThemedContainer(glass) {
                        val activeCount = notes.count { it.enabled }
                        val ratio = (syncedBytes.toFloat() / WATCH_MAX_BYTES).coerceIn(0f, 1f)
                        val over = syncedBytes > WATCH_MAX_BYTES
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Готово для часов: $activeCount шт",
                                fontWeight = FontWeight.SemiBold,
                                color = if (glass) Color.White else MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                "$syncedBytes / $WATCH_MAX_BYTES Б",
                                color = if (over) Fmc.danger else if (glass) Color(0xFFFFC700) else MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        LinearProgressIndicator(
                            progress = { ratio },
                            modifier = Modifier.fillMaxWidth().height(7.dp).clip(CircleShape),
                            color = if (over) Fmc.danger else Color(0xFFFF9500),
                            trackColor = if (glass) Color.White.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant,
                        )
                        banner?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (glass) Color(0xFF6EE7B7) else Fmc.success,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = { persist(notes, "Записано! Нажми «Обновить» на часах.") },
                                modifier = Modifier.weight(1f),
                                shape = CircleShape,
                                colors = if (glass) ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFFFF8A00),
                                    contentColor = Color.Black,
                                ) else ButtonDefaults.buttonColors(),
                            ) {
                                Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                                Spacer(Modifier.size(6.dp))
                                Text("На часы", fontWeight = FontWeight.SemiBold)
                            }
                            if (glass) {
                                OutlinedButton(
                                    onClick = { importing = true },
                                    shape = CircleShape,
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                                ) { Text("Импорт ===") }
                            } else {
                                FilledTonalButton(onClick = { importing = true }, shape = CircleShape) {
                                    Text("Импорт ===")
                                }
                            }
                        }
                    }
                }
            }

            if (notes.isEmpty()) {
                item {
                    ThemedContainer(glass) {
                        Text(
                            "Пока нет заметок. Нажми «+» внизу, чтобы создать билет, или «Импорт ===» для вставки целого конспекта.",
                            color = if (glass) Color.White.copy(alpha = 0.78f) else Fmc.secondary,
                        )
                    }
                }
            }

            items(notes, key = { it.id }) { item ->
                ThemedContainer(
                    glass = glass,
                    modifier = Modifier.clickable { editing = item },
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                item.title.ifBlank { "Без названия" },
                                fontWeight = FontWeight.Bold,
                                fontSize = 17.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = if (glass) Color.White else MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                item.body.ifBlank { "(пусто)" },
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (glass) Color.White.copy(alpha = 0.72f) else Fmc.secondary,
                            )
                        }
                        Switch(
                            checked = item.enabled,
                            onCheckedChange = { checked ->
                                persist(notes.map { if (it.id == item.id) it.copy(enabled = checked) else it })
                            },
                            colors = if (glass) SwitchDefaults.colors(
                                checkedThumbColor = Color.Black,
                                checkedTrackColor = Color(0xFFFFA726),
                                uncheckedThumbColor = Color.White,
                                uncheckedTrackColor = Color.White.copy(alpha = 0.2f),
                            ) else SwitchDefaults.colors(),
                        )
                        IconButton(onClick = {
                            persist(notes.filterNot { it.id == item.id })
                        }) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = "Удалить",
                                tint = if (glass) Color(0xFFFF6B6B) else Fmc.danger,
                            )
                        }
                    }
                }
            }
        }

        val fabBg = if (glass) Color(0xFFFF9500) else MaterialTheme.colorScheme.primary
        val fabFg = if (glass) Color.Black else MaterialTheme.colorScheme.onPrimary
        Surface(
            onClick = {
                editing = NoteItem(
                    id = System.currentTimeMillis(),
                    title = "",
                    body = "",
                    enabled = true,
                )
            },
            shape = CircleShape,
            color = fabBg,
            contentColor = fabFg,
            shadowElevation = 8.dp,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(20.dp)
                .size(58.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Add, contentDescription = "Новый билет", Modifier.size(28.dp))
            }
        }
    }

    editing?.let { current ->
        NoteEditorDialog(
            initial = current,
            glass = glass,
            onDismiss = { editing = null },
            onSave = { title, body ->
                val exists = notes.any { it.id == current.id }
                val updated = if (exists) {
                    notes.map { if (it.id == current.id) it.copy(title = title, body = body) else it }
                } else {
                    notes + current.copy(title = title, body = body)
                }
                persist(updated, "Сохранено! Нажми «Обновить» на часах.")
                editing = null
            },
        )
    }

    if (importing) {
        ImportBatchDialog(
            onDismiss = { importing = false },
            onImport = { raw, replaceAll ->
                val parsed = parseBatchImport(raw, System.currentTimeMillis())
                val updated = if (replaceAll) parsed else notes + parsed
                persist(updated, "Импортировано ${parsed.size} билетов!")
                importing = false
            },
        )
    }
}

@Composable
private fun LiquidGlassBackdrop() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF060A17))
    ) {
        Box(
            modifier = Modifier
                .size(280.dp)
                .offset(x = (-60).dp, y = (-30).dp)
                .blur(90.dp, BlurredEdgeTreatment.Unbounded)
                .background(
                    Brush.radialGradient(listOf(Color(0xFFFF7A18).copy(alpha = 0.55f), Color.Transparent)),
                    CircleShape,
                )
        )
        Box(
            modifier = Modifier
                .size(320.dp)
                .align(Alignment.CenterEnd)
                .offset(x = 80.dp, y = (-40).dp)
                .blur(100.dp, BlurredEdgeTreatment.Unbounded)
                .background(
                    Brush.radialGradient(listOf(Color(0xFF00C6FF).copy(alpha = 0.45f), Color.Transparent)),
                    CircleShape,
                )
        )
        Box(
            modifier = Modifier
                .size(300.dp)
                .align(Alignment.BottomStart)
                .offset(x = (-40).dp, y = 60.dp)
                .blur(95.dp, BlurredEdgeTreatment.Unbounded)
                .background(
                    Brush.radialGradient(listOf(Color(0xFF8E2DE2).copy(alpha = 0.48f), Color.Transparent)),
                    CircleShape,
                )
        )
    }
}

@Composable
private fun ThemedContainer(
    glass: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (glass) {
        val shape = RoundedCornerShape(24.dp)
        val fill = Brush.verticalGradient(
            listOf(
                Color.White.copy(alpha = 0.17f),
                Color.White.copy(alpha = 0.06f),
            )
        )
        val border = Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = 0.46f),
                Color.White.copy(alpha = 0.09f),
                Color(0xFFFFC700).copy(alpha = 0.28f),
            )
        )
        Column(
            modifier = modifier
                .fillMaxWidth()
                .clip(shape)
                .background(fill, shape)
                .border(1.dp, border, shape)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    } else {
        ElevatedCard(
            modifier = modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content,
            )
        }
    }
}

@Composable
private fun NoteEditorDialog(
    initial: NoteItem,
    glass: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit,
) {
    var title by remember { mutableStateOf(initial.title) }
    var body by remember { mutableStateOf(initial.body) }
    val bytes = title.toByteArray().size + body.toByteArray().size + 6

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = if (glass) Color(0xFF131A2C) else MaterialTheme.colorScheme.surface,
        title = {
            Text(
                if (initial.title.isEmpty() && initial.body.isEmpty()) "Новый билет" else "Редактировать",
                color = if (glass) Color.White else MaterialTheme.colorScheme.onSurface,
            )
        },
        text = {
            val fieldColors = if (glass) OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedBorderColor = Color(0xFFFF9500),
                unfocusedBorderColor = Color.White.copy(alpha = 0.3f),
                focusedLabelColor = Color(0xFFFF9500),
                unfocusedLabelColor = Color.White.copy(alpha = 0.7f),
                cursorColor = Color(0xFFFF9500),
            ) else OutlinedTextFieldDefaults.colors()

            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Заголовок (например: Билет 1)") },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = body,
                    onValueChange = { body = it },
                    label = { Text("Текст шпаргалки") },
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 300.dp),
                )
                Text(
                    "Размер билета: ~$bytes Б",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (glass) Color.White.copy(alpha = 0.65f) else Fmc.secondary,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(title, body) }) {
                Icon(Icons.Default.Check, null, Modifier.size(18.dp))
                Spacer(Modifier.size(4.dp))
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        },
    )
}

@Composable
private fun ImportBatchDialog(
    onDismiss: () -> Unit,
    onImport: (String, Boolean) -> Unit,
) {
    var raw by remember { mutableStateOf("") }
    var replaceAll by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Импорт конспекта") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Вставь текст — строки с «=== Название» автоматически разобьются на отдельные билеты.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Fmc.secondary,
                )
                OutlinedTextField(
                    value = raw,
                    onValueChange = { raw = it },
                    label = { Text("=== Билет 1\nТекст...") },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 280.dp),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Заменить старые билеты", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = replaceAll, onCheckedChange = { replaceAll = it })
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = raw.isNotBlank(),
                onClick = { onImport(raw, replaceAll) },
            ) { Text("Добавить") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        },
    )
}
