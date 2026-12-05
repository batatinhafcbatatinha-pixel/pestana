package io.github.batatinha.pestana.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.withStyle
import io.github.batatinha.pestana.AppState
import io.github.batatinha.pestana.R
import androidx.compose.ui.res.stringResource

@Composable
fun SettingsScreen(state: AppState) {
    val t = LocalReading.current
    val s = state.settings
    val ctx = LocalContext.current
    var cached by remember { mutableIntStateOf(state.db.cachedCount()) }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            ctx.contentResolver.openOutputStream(uri)!!.use { it.write(state.db.exportJson().toByteArray()) }
        }.onSuccess { state.toast = ctx.getString(R.string.toast_backup_saved) }.onFailure { state.toast = ctx.getString(R.string.toast_backup_failed) }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val json = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
            state.db.importJson(json)
        }.onSuccess { state.changed(); state.toast = ctx.resources.getQuantityString(R.plurals.toast_backup_restored, it, it) }
            .onFailure { state.toast = ctx.getString(if (it is io.github.batatinha.pestana.Db.NotBackup) R.string.error_not_backup else R.string.toast_invalid_file) }
    }

    Column(Modifier.fillMaxSize()) {
        TopBar(stringResource(R.string.settings), onBack = { state.back() })
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            SectionTitle(stringResource(R.string.instrument))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                io.github.batatinha.pestana.Instruments.all.forEach { (id, label) -> Pill(stringResource(label), s.instrument == id) { s.putInstrument(id) } }
            }
            Text(
                stringResource(R.string.instrument_help),
                color = t.muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )
            Column(Modifier.padding(horizontal = 20.dp)) {
                ToggleRow(stringResource(R.string.left_handed), s.leftHanded, stringResource(R.string.left_handed_sub)) { s.putLeftHanded(it) }
            }
            SectionTitle(stringResource(R.string.reading_theme))
            androidx.compose.runtime.CompositionLocalProvider(LocalChordColor provides s.chordColor) {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ThemeCard(null, s.theme == "auto") { s.putTheme("auto") }
                    Themes.all.forEach { th -> ThemeCard(th, s.theme == th.id) { s.putTheme(th.id) } }
                }
            }
            Column(Modifier.padding(horizontal = 20.dp)) {
                Stepper(stringResource(R.string.font_size), "${s.fontSize.toInt()}", { s.putFontSize(s.fontSize - 1) }, { s.putFontSize(s.fontSize + 1) })
                Stepper(stringResource(R.string.line_spacing), "%.2f".format(s.lineSpacing), { s.putLineSpacing(s.lineSpacing - 0.05f) }, { s.putLineSpacing(s.lineSpacing + 0.05f) })
            }
            SectionTitle(stringResource(R.string.chord_color))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChordColors.all.forEachIndexed { i, (name, _) -> Pill(stringResource(name), s.chordColor == i) { s.putChordColor(i) } }
            }
            SectionTitle(stringResource(R.string.lyric_color))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LyricColors.all.forEachIndexed { i, (name, _) -> Pill(stringResource(name), s.lyricColor == i) { s.putLyricColor(i) } }
            }
            SectionTitle(stringResource(R.string.sheets))
            Column(Modifier.padding(horizontal = 20.dp)) {
                ToggleRow(stringResource(R.string.show_tabs), s.showTabs, stringResource(R.string.show_tabs_sub)) { s.putShowTabs(it) }
                ToggleRow(stringResource(R.string.show_diagrams), s.showDiagrams) { s.putShowDiagrams(it) }
                ToggleRow(stringResource(R.string.keep_screen_on), s.keepScreenOn, stringResource(R.string.keep_screen_on_sub)) { s.putKeepScreenOn(it) }
                ToggleRow(stringResource(R.string.volume_keys), s.volumeKeys, stringResource(R.string.volume_keys_sub)) { s.putVolumeKeys(it) }
                Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.accidentals), color = t.text, modifier = Modifier.weight(1f))
                    Pill(stringResource(R.string.auto), s.accidentals == 0) { s.putAccidentals(0) }
                    Pill("♯", s.accidentals == 1) { s.putAccidentals(1) }
                    Pill("♭", s.accidentals == 2) { s.putAccidentals(2) }
                }
            }
            SectionTitle(stringResource(R.string.nav_tuner))
            Column(Modifier.padding(horizontal = 20.dp)) {
                Stepper(stringResource(R.string.a4_reference), "${s.a4.toInt()} Hz", { s.putA4(s.a4 - 1) }, { s.putA4(s.a4 + 1) })
            }
            SectionTitle(stringResource(R.string.your_data))
            ListRow(stringResource(R.string.backup), stringResource(R.string.backup_sub)) { exporter.launch("pestana-backup.json") }
            ListRow(stringResource(R.string.restore_backup), stringResource(R.string.restore_backup_sub)) { importer.launch(arrayOf("application/json", "text/plain", "*/*")) }
            ListRow(stringResource(R.string.offline_sheets), androidx.compose.ui.res.pluralStringResource(R.plurals.offline_sheets_sub, cached, cached)) {
                state.db.clearCache(); cached = 0; state.toast = ctx.getString(R.string.toast_cache_cleared)
            }
            ListRow(stringResource(R.string.clear_history), stringResource(R.string.clear_history_sub)) { state.db.clearRecents(); state.changed(); state.toast = ctx.getString(R.string.toast_history_cleared) }
            SectionTitle(stringResource(R.string.updates))
            val u = state.update
            val p = state.updateProgress
            ListRow(
                if (u != null) stringResource(R.string.update_to, u.version) else stringResource(R.string.check_updates),
                when {
                    p != null -> stringResource(R.string.update_downloading, (p * 100).toInt())
                    // The small line under the button: there is a new version.
                    u != null -> stringResource(R.string.update_available, u.version)
                    else -> stringResource(R.string.installed_version, io.github.batatinha.pestana.Updates.installedVersion(ctx))
                },
            ) { if (u != null) state.installUpdate() else state.checkUpdate(manual = true) }
            SectionTitle(stringResource(R.string.about))
            Text(
                stringResource(R.string.about_body),
                color = t.muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp),
            )
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun ThemeCard(th: ReadingTheme?, selected: Boolean, onClick: () -> Unit) {
    val cur = LocalReading.current
    val p = ChordColors.apply(th ?: Themes.resolve("auto"), LocalChordColor.current)
    Column(
        Modifier.width(118.dp).clip(RoundedCornerShape(14.dp)).background(p.bg)
            .border(if (selected) 2.dp else 1.dp, if (selected) cur.chord else cur.line, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick).padding(12.dp),
    ) {
        Text(
            androidx.compose.ui.text.buildAnnotatedString {
                val st = androidx.compose.ui.text.SpanStyle(
                    color = p.chord, fontWeight = FontWeight.ExtraBold,
                )
                withStyle(st) { append("G") }
                append("      ")
                withStyle(st) { append("D/F#") }
            },
            fontFamily = FontFamily.Monospace, fontSize = 12.sp,
        )
        Text(stringResource(R.string.theme_sample_lyric), color = p.text, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        Text(
            androidx.compose.ui.text.buildAnnotatedString {
                val line = androidx.compose.ui.text.SpanStyle(color = p.tab.copy(alpha = 0.75f))
                val note = androidx.compose.ui.text.SpanStyle(color = p.chord, fontWeight = FontWeight.Bold)
                withStyle(line) { append("e|--") }
                withStyle(note) { append("3") }
                withStyle(line) { append("--") }
                withStyle(note) { append("2h4") }
                withStyle(line) { append("-") }
            },
            fontFamily = FontFamily.Monospace, fontSize = 12.sp,
        )
        Spacer(Modifier.height(6.dp))
        Text(if (th != null) stringResource(th.name) else stringResource(R.string.theme_system), color = p.muted, fontSize = 11.sp, maxLines = 1)
    }
}

private val LocalChordColor = androidx.compose.runtime.compositionLocalOf { 0 }
