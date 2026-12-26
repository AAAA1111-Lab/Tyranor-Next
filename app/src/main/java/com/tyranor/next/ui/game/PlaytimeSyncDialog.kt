package com.tyranor.next.ui.game

import android.content.Context
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.tyranor.next.R
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.i18n.AppLocaleController
import com.tyranor.next.core.settings.AppSettingsStore
import com.tyranor.next.core.status.HikarinagiPlaytimeLimits
import com.tyranor.next.core.status.NextMoePlaytimeLimits
import com.tyranor.next.ui.common.AppAlertDialog
import com.tyranor.next.ui.common.AppNavItem
import com.tyranor.next.ui.common.AppSearchField
import com.tyranor.next.ui.common.DialogActionButton
import com.tyranor.next.ui.common.DialogActionRole
import com.tyranor.next.ui.common.NoIndication
import com.tyranor.next.ui.common.RefreshRuntimeModulePlaytime
import com.tyranor.next.ui.common.appDialogSecondaryTextColor
import com.tyranor.next.ui.common.formatPlaytimeMinutesExact
import com.tyranor.next.ui.common.formatPlaytimeMinutesWithTotal
import com.tyranor.next.ui.common.motion.BlurCrossfade
import com.tyranor.next.ui.common.motion.ExpandVisibility
import com.tyranor.next.ui.common.motion.breathing
import com.tyranor.next.ui.common.motion.rememberLastNonNull
import com.tyranor.next.ui.common.motion.shakeOnTrigger

private const val MAX_PLAYTIME_INPUT_CHARS = 32

/** 远端游玩时长读回状态：避免重建或未读回就绪时误显「未记录」并放行写入。 */
internal sealed interface PlaytimeRemoteReadState {
    data object Loading : PlaytimeRemoteReadState
    data class Failed(val message: String) : PlaytimeRemoteReadState
    data class Ready(val remoteMinutes: Int?) : PlaytimeRemoteReadState
}

private sealed interface PlaytimeInputFeedback {
    data class Error(val text: String) : PlaytimeInputFeedback
    data class Preview(val text: String) : PlaytimeInputFeedback
    data class RangeHint(val text: String) : PlaytimeInputFeedback
}

/** 当前支持远端游玩时长读写的来源（仅未萌 NextMoe 与 Hikarinagi 开放对应接口）。 */
internal fun supportsPlaytimeSync(source: String): Boolean =
    source == AppSettingsStore.COVER_SOURCE_HIKARINAGI ||
        source == AppSettingsStore.COVER_SOURCE_NEXTMOE

/** 校验三级时长同步弹窗与二级状态弹窗及条目绑定的一致性（须与 [pickSource] 同源且仍绑定）。 */
internal fun reconcilePlayStatusPlaytimeSource(
    game: ScanGame,
    pickSource: String?,
    playtimeSource: String?,
): String? = playtimeSource?.takeIf {
    it == pickSource && supportsPlaytimeSync(it) && boundIdForSource(game, it) != null
}

/** 纯映射（JVM 可测）：按上限截断输入且不切裂 UTF-16 代理对。 */
internal fun clampPlaytimeInputChars(raw: String, maxChars: Int = MAX_PLAYTIME_INPUT_CHARS): String {
    if (raw.length <= maxChars) return raw
    var end = maxChars
    if (end > 0 && Character.isHighSurrogate(raw[end - 1])) {
        end--
    }
    return raw.substring(0, end)
}

/**
 * 纯映射（JVM 可测）：计算未手动编辑时的默认预填分钟文本（读回未就绪时返回空串防闪变）。
 * - [preferRemoteValue] = true（Hikarinagi 单值字段）：优先预填远端值，缺失时回落本地统计；
 * - [preferRemoteValue] = false（未萌 NextMoe 跨应用聚合最大值）：远端聚合值仅用于展示，绝不自动预填
 *   以免用户未编辑直接提交时把其它应用的聚合最大值复制成 Tyranor Next 自身上报，仅预填本地统计时长。
 */
internal fun preferredPlaytimeInputText(
    readReady: Boolean,
    remoteMinutes: Int?,
    localPlaytimeMinutes: Int?,
    maxMinutes: Int,
    preferRemoteValue: Boolean = true,
): String {
    if (!readReady) return ""
    val localClamped = localPlaytimeMinutes?.coerceAtMost(maxMinutes)
    val preferred = if (preferRemoteValue) remoteMinutes ?: localClamped else localClamped
    return preferred?.toString().orEmpty()
}

/** 纯映射（JVM 可测）：解析游玩时长整数分钟输入；仅接受 ASCII 数字，非法、小数、溢出或越界返回 null。 */
internal fun parsePlaytimeMinutesInput(raw: String, minMinutes: Int, maxMinutes: Int): Int? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || !trimmed.all { it in '0'..'9' }) return null
    val parsed = trimmed.toLongOrNull() ?: return null
    if (parsed < minMinutes.toLong() || parsed > maxMinutes.toLong()) return null
    return parsed.toInt()
}

private fun formatRemoteSummaryText(
    context: Context,
    readState: PlaytimeRemoteReadState,
    remotePlaytimeMalformed: Boolean,
): String {
    val wrapped = AppLocaleController.wrap(context)
    return when (readState) {
        PlaytimeRemoteReadState.Loading -> wrapped.getString(R.string.common_loading)
        is PlaytimeRemoteReadState.Failed -> readState.message
        is PlaytimeRemoteReadState.Ready -> {
            val minutes = readState.remoteMinutes
            when {
                remotePlaytimeMalformed -> wrapped.getString(R.string.game_playtime_remote_malformed_hint)
                minutes != null -> wrapped.getString(
                    R.string.game_playtime_sync_remote_value,
                    formatPlaytimeMinutesWithTotal(context, minutes),
                )
                else -> wrapped.getString(R.string.game_playtime_sync_remote_empty)
            }
        }
    }
}

/**
 * 游玩时长 / 通关耗时同步弹窗（仅未萌 NextMoe 与 Hikarinagi）：
 * 支持查看远端当前值与本地统计值、一键填入本地统计时长、手动输入整数分钟并显式写入；
 * 仅在远端读回就绪后放行写入与清除；未萌 NextMoe 另提供「清除本应用上报」（仅删本应用行）。
 */
@Composable
internal fun PlaytimeSyncDialog(
    game: ScanGame,
    source: String,
    boundId: String,
    sessionEpoch: Long,
    readState: PlaytimeRemoteReadState,
    localPlaytimeMinutes: Int?,
    writing: Boolean,
    canDismiss: () -> Boolean,
    onDismiss: () -> Unit,
    onSubmit: (Int) -> Unit,
    onClearNextMoe: (() -> Unit)?,
    remotePlaytimeMalformed: Boolean = false,
    refreshRuntimePlaytime: Boolean = true,
) {
    if (refreshRuntimePlaytime) {
        RefreshRuntimeModulePlaytime(game)
    }
    val context = LocalContext.current
    val isNextMoe = source == AppSettingsStore.COVER_SOURCE_NEXTMOE
    val minMinutes = if (isNextMoe) NextMoePlaytimeLimits.MIN_MINUTES else HikarinagiPlaytimeLimits.MIN_MINUTES
    val maxMinutes = if (isNextMoe) NextMoePlaytimeLimits.MAX_MINUTES else HikarinagiPlaytimeLimits.MAX_MINUTES
    val readyState = readState as? PlaytimeRemoteReadState.Ready
    val remoteMinutes = readyState?.remoteMinutes
    val readReady = readyState != null
    val canSubmit = readReady && !remotePlaytimeMalformed
    val stateKey = "${game.uri}|$source|$boundId|$sessionEpoch"

    var inputText by rememberSaveable(stateKey) {
        mutableStateOf(
            preferredPlaytimeInputText(
                readReady = canSubmit,
                remoteMinutes = remoteMinutes,
                localPlaytimeMinutes = localPlaytimeMinutes,
                maxMinutes = maxMinutes,
                preferRemoteValue = !isNextMoe,
            ),
        )
    }
    var userEdited by rememberSaveable(stateKey) { mutableStateOf(false) }
    var showValidationError by rememberSaveable(stateKey) { mutableStateOf(false) }
    var rejectCount by remember(stateKey) { mutableIntStateOf(0) }
    val latestWriting by rememberUpdatedState(writing)
    val latestCanSubmit by rememberUpdatedState(canSubmit)

    // 用户尚未手动编辑且远端读回已确认可写时，同步默认预填（未萌不自动采用跨应用聚合最大值，仅用本地统计）
    LaunchedEffect(stateKey, canSubmit, remoteMinutes, localPlaytimeMinutes, isNextMoe) {
        if (!userEdited && canSubmit) {
            inputText = preferredPlaytimeInputText(
                readReady = true,
                remoteMinutes = remoteMinutes,
                localPlaytimeMinutes = localPlaytimeMinutes,
                maxMinutes = maxMinutes,
                preferRemoteValue = !isNextMoe,
            )
        }
    }

    val parsedMinutes = parsePlaytimeMinutesInput(inputText, minMinutes, maxMinutes)

    fun submit() {
        if (latestWriting || !latestCanSubmit) return
        val value = parsePlaytimeMinutesInput(inputText, minMinutes, maxMinutes)
        if (value == null) {
            showValidationError = true
            rejectCount++
            return
        }
        showValidationError = false
        onSubmit(value)
    }

    val inputError = if (showValidationError) {
        AppLocaleController.wrap(context).getString(
            R.string.game_playtime_input_invalid,
            minMinutes,
            maxMinutes,
        )
    } else {
        null
    }
    val remoteLine = formatRemoteSummaryText(context, readState, remotePlaytimeMalformed)
    val remoteLineIsError = readState is PlaytimeRemoteReadState.Failed
    val remoteLoading = readState is PlaytimeRemoteReadState.Loading
    val shownLocalMinutes = rememberLastNonNull(localPlaytimeMinutes)
    val feedback: PlaytimeInputFeedback = when {
        !inputError.isNullOrBlank() -> PlaytimeInputFeedback.Error(inputError)
        parsedMinutes != null && !isNextMoe && parsedMinutes == 0 -> PlaytimeInputFeedback.Preview(
            stringResource(R.string.game_playtime_hikarinagi_zero_preview),
        )
        parsedMinutes != null && parsedMinutes >= 60 -> PlaytimeInputFeedback.Preview(
            stringResource(
                R.string.game_playtime_input_preview,
                formatPlaytimeMinutesExact(context, parsedMinutes),
            ),
        )
        else -> PlaytimeInputFeedback.RangeHint(
            stringResource(R.string.game_playtime_input_range_hint, minMinutes, maxMinutes),
        )
    }

    AppAlertDialog(
        onDismissRequest = onDismiss,
        onLockDismiss = onDismiss,
        dismissEnabled = !writing,
        dismissEnabledNow = canDismiss,
        textScrollEnabled = true,
        title = {
            Text(
                stringResource(
                    if (isNextMoe) R.string.game_playtime_sync_nextmoe_title else R.string.game_playtime_sync_hikarinagi_title,
                ),
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            val secondaryColor = appDialogSecondaryTextColor()
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                BlurCrossfade(
                    targetState = Triple(remoteLine, remoteLineIsError, remoteLoading),
                    label = "playtimeRemoteStatus",
                ) { (line, isError, isLoading) ->
                    Text(
                        line,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isError) MaterialTheme.colorScheme.error else secondaryColor,
                        modifier = Modifier.breathing(active = isLoading),
                    )
                }
                ExpandVisibility(visible = localPlaytimeMinutes != null, label = "playtimeLocalInfo") {
                    shownLocalMinutes?.let { localMinutes ->
                        val clampedLocal = localMinutes.coerceAtMost(maxMinutes)
                        val localExact = formatPlaytimeMinutesExact(context, localMinutes)
                        val localWithTotal = formatPlaytimeMinutesWithTotal(context, localMinutes)
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                stringResource(
                                    R.string.game_playtime_sync_local_value,
                                    localWithTotal,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = secondaryColor,
                            )
                            AppNavItem(
                                title = stringResource(R.string.game_playtime_fill_local),
                                summary = if (localMinutes > maxMinutes) {
                                    stringResource(R.string.game_playtime_fill_local_clamped, localExact, maxMinutes)
                                } else {
                                    localWithTotal
                                },
                                summaryMaxLines = Int.MAX_VALUE,
                                onClick = if (writing || !canSubmit) null else ({
                                    userEdited = true
                                    inputText = clampedLocal.toString()
                                    showValidationError = false
                                }),
                                leadingIcon = R.drawable.ic_sheet_play_status,
                                indication = null,
                                showArrow = false,
                            )
                        }
                    }
                }
                Text(
                    if (isNextMoe) {
                        stringResource(R.string.game_playtime_sync_nextmoe_hint, minMinutes, maxMinutes)
                    } else {
                        stringResource(R.string.game_playtime_sync_hikarinagi_hint)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = secondaryColor,
                )
                CompositionLocalProvider(LocalIndication provides NoIndication) {
                    AppSearchField(
                        query = inputText,
                        onQueryChange = { raw ->
                            userEdited = true
                            inputText = clampPlaytimeInputChars(raw)
                            showValidationError = false
                        },
                        onSearch = { submit() },
                        imeAction = ImeAction.Done,
                        keyboardType = KeyboardType.Number,
                        leadingIcon = painterResource(R.drawable.ic_sheet_play_status),
                        iconContentDescription = stringResource(
                            if (isNextMoe) {
                                R.string.game_playtime_input_minutes_label
                            } else {
                                R.string.game_playtime_input_hikarinagi_label
                            },
                        ),
                        textStyle = MaterialTheme.typography.bodyMedium,
                        enabled = !writing && canSubmit,
                        modifier = Modifier.shakeOnTrigger(rejectCount, amplitude = 6.dp),
                    )
                }
                BlurCrossfade(targetState = feedback, label = "playtimeInputFeedback") { state ->
                    when (state) {
                        is PlaytimeInputFeedback.Error -> Text(
                            state.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        is PlaytimeInputFeedback.Preview -> Text(
                            state.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = secondaryColor,
                        )
                        is PlaytimeInputFeedback.RangeHint -> Text(
                            state.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = secondaryColor,
                        )
                    }
                }
                ExpandVisibility(visible = writing, label = "playtimeSyncProgress") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp))
                    }
                }
            }
        },
        actions = buildList {
            add(
                DialogActionButton(
                    text = stringResource(R.string.game_playtime_sync_submit),
                    role = DialogActionRole.Primary,
                    enabled = !writing && canSubmit,
                    onClick = { submit() },
                ),
            )
            if (isNextMoe && onClearNextMoe != null) {
                // 聚合时长子块畸形时仍允许清除本应用自身上报，避免用户失去撤销入口
                val clearVisible = readReady && (remoteMinutes != null || remotePlaytimeMalformed)
                add(
                    DialogActionButton(
                        text = stringResource(R.string.game_playtime_nextmoe_clear),
                        role = DialogActionRole.Danger,
                        visible = clearVisible,
                        enabled = !writing && clearVisible,
                        leadingIcon = R.drawable.ic_sheet_delete,
                        onClick = onClearNextMoe,
                    ),
                )
            }
            add(
                DialogActionButton(
                    text = stringResource(R.string.common_cancel),
                    role = DialogActionRole.Cancel,
                    enabled = !writing,
                    enabledNow = canDismiss,
                    onClick = onDismiss,
                ),
            )
        },
    )
}
