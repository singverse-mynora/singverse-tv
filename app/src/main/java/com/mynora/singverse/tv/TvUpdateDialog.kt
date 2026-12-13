package com.mynora.singverse.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.launch

@Composable
internal fun TvUpdateDialog(updates: TvUpdateSession, release: ShipHubUpdate) {
    val downloading = updates.stage == TvUpdateStage.DOWNLOADING
    val verifying = updates.stage == TvUpdateStage.VERIFYING
    val canUpdate = !updates.busy && updates.stage != TvUpdateStage.WAITING_PERMISSION

    Modal(
        "发现 TV 新版本 ${release.latestVersion}",
        subtitle = if (release.forceUpdate) {
            release.minSupportedVersion?.let { "此更新为必装版本。最低支持版本 $it。" } ?: "此更新为必装版本。"
        } else {
            "下载并校验后，由 Android 系统确认安装。"
        },
        dismiss = updates::dismiss,
        wide = true,
        dismissible = updates.canDismiss,
        initialFocusKey = "shiphub-update",
    ) {
        UpdateNotes(release.changelog.ifBlank { "本版本暂未提供更新说明。" })
        if (downloading || verifying) {
            val downloaded by updates.downloadProgress.collectAsState()
            val fraction = (downloaded.toDouble() / release.asset.sizeBytes).coerceIn(0.0, 1.0).toFloat()
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    UpdateStatus(updates)
                    Text("${(fraction * 100).toInt()}%", color = Glass.champagneBright, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                }
                Box(
                    Modifier.fillMaxWidth().height(16.dp)
                        .clip(GlassShape.pill).background(Glass.surfaceStrong).progressSemantics(fraction),
                ) {
                    Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(Glass.champagneGold, GlassShape.pill))
                }
            }
        } else if (updates.stage != TvUpdateStage.AVAILABLE) {
            UpdateStatus(updates)
        }
        val primary = remember { FocusRequester() }
        LaunchedEffect(canUpdate) {
            if (canUpdate) {
                withFrameNanos { }
                withFrameNanos { }
                primary.requestFocus()
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Action(
                when {
                    updates.hasVerifiedPackage && !verifying -> "确认安装"
                    updates.stage == TvUpdateStage.FAILED -> "重试更新"
                    else -> "立即更新"
                },
                modifier = Modifier.heightIn(min = 48.dp).focusRequester(primary),
                selected = true,
                focusKey = "shiphub-update",
                textSize = 17.sp,
                enabled = canUpdate,
                onClick = updates::updateNow,
            )
            if (updates.canDismiss) {
                Action(
                    if (downloading) "取消下载" else "稍后再说",
                    Modifier.heightIn(min = 48.dp),
                    focusKey = "shiphub-defer",
                    textSize = 17.sp,
                    onClick = updates::dismiss,
                )
            }
        }
    }
}

@Composable
private fun UpdateStatus(updates: TvUpdateSession) {
    Text(
        updates.status,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = if (updates.stage == TvUpdateStage.FAILED) Danger else Paper,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    )
}

@Composable
private fun UpdateNotes(changelog: String) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    var focused by remember { mutableStateOf(false) }
    Text(
        changelog,
        modifier = Modifier.fillMaxWidth().heightIn(max = 144.dp)
            .tvFocus(focused)
            .focusProperties { canFocus = scroll.canScrollBackward || scroll.canScrollForward }
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent {
                if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val direction = when {
                    it.key == Key.DirectionUp && scroll.canScrollBackward -> -1
                    it.key == Key.DirectionDown && scroll.canScrollForward -> 1
                    else -> return@onPreviewKeyEvent false
                }
                scope.launch { scroll.scrollBy(direction * scroll.viewportSize * 0.7f) }
                true
            }
            .focusable()
            .verticalScroll(scroll)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        color = Paper,
        fontSize = 18.sp,
        lineHeight = 26.sp,
    )
}
