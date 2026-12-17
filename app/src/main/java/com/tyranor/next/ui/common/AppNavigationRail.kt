package com.tyranor.next.ui.common

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tyranor.next.R
import com.tyranor.next.core.settings.AppSettingsStore
import com.tyranor.next.theme.AppComponentCornerRadius
import com.tyranor.next.theme.AppComponentShape
import com.tyranor.next.theme.AppThemeColors
import com.tyranor.next.theme.FlowSurface
import com.tyranor.next.theme.GlassNavSurface
import com.tyranor.next.theme.NavRailSelectedSurface
import com.tyranor.next.theme.NavWhite
import com.tyranor.next.theme.TextColor
import com.tyranor.next.theme.UnselectedGrey
import com.tyranor.next.theme.glassBorder
import com.tyranor.next.ui.common.motion.MotionSprings

/** 侧栏展开宽度；二级页在平板横屏下的左右留白按它的一半取（合计 = 侧栏宽，不随折叠变化）。 */
internal val SideRailWidth = 200.dp

/** 侧栏收起（仅图标）时的宽度。 */
internal val SideRailCollapsedWidth = 72.dp

/**
 * 平板侧栏入口：按应用设置「侧边栏样式」分发。
 * - 收缩栏（默认）：贴边全高、可折叠的 [CollapsibleNavigationRail]；
 * - 固定栏：旧版悬浮卡片侧栏 [FixedNavigationRail]（应用户要求回归为可选项）。
 */
@Composable
internal fun AppNavigationRail(
    selectedIndex: Int,
    items: List<LiquidGlassNavItem>,
    onItemClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
    flushWithContent: Boolean = false,
) {
    val style by AppSettingsStore.sideRailStyleState.collectSettingAsState()
    if (style == AppSettingsStore.SIDE_RAIL_STYLE_FIXED) {
        FixedNavigationRail(
            selectedIndex = selectedIndex,
            items = items,
            onItemClick = onItemClick,
            modifier = modifier,
            flushWithContent = flushWithContent,
        )
    } else {
        CollapsibleNavigationRail(
            selectedIndex = selectedIndex,
            items = items,
            onItemClick = onItemClick,
            modifier = modifier,
        )
    }
}

/**
 * 收缩栏：贴合窗口起始侧的全高面板，条目自上而下左对齐，末项（设置）固定在底部。
 * 顶部折叠按钮切换「展开 / 仅图标」两态（状态持久化）；收起时隐藏文字与行尾计数，
 * 名称改由图标语义承载。选中行为中性圆角填充（不随主题色），图标填充动画与底栏共用 [NavigationTabIcon]。
 * 面板底色延伸到屏幕边缘，内容避开状态栏、导航栏与同侧系统栏。
 */
@Composable
private fun CollapsibleNavigationRail(
    selectedIndex: Int,
    items: List<LiquidGlassNavItem>,
    onItemClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val collapsed by AppSettingsStore.sideRailCollapsedState.collectSettingAsState()
    // 展开 / 收起过渡：宽度按「尺寸变化」弹簧过渡，图标位置与标签淡出共用同一个宽度进度。
    // 系统关闭动画时 Compose 动画瞬间完成。
    val animatedWidth by animateDpAsState(
        targetValue = if (collapsed) SideRailCollapsedWidth else SideRailWidth,
        animationSpec = MotionSprings.snappy(),
        label = "sideRailWidth",
    )
    val expandProgress = ((animatedWidth - SideRailCollapsedWidth) /
        (SideRailWidth - SideRailCollapsedWidth)).coerceIn(0f, 1f)
    // 约定主标签最后一项为「设置」，固定在面板底部。
    val pinnedIndex = items.lastIndex
    Surface(
        modifier = modifier
            .fillMaxHeight()
            .width(animatedWidth),
        shape = RectangleShape,
        // 面板材质跟随外观主题：复古玻璃用深色玻璃面，流光玻璃用 13% 白色薄膜，其余用卡片色。
        color = when {
            AppThemeColors.isGlass -> GlassNavSurface
            AppThemeColors.isFlowGlass -> FlowSurface
            else -> NavWhite
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                // 复古玻璃与流光玻璃绘制发丝描边（组件内部按外观风格判断：复古全周细线，流光上/下缘高光）。
                .glassBorder(RectangleShape)
                // 横屏三键导航可能位于侧面，顶部与底部避开系统栏。
                .windowInsetsPadding(
                    WindowInsets.systemBars.only(
                        WindowInsetsSides.Start + WindowInsetsSides.Vertical,
                    ),
                )
                .padding(horizontal = 8.dp)
                .selectableGroup()
                .semantics { isTraversalGroup = true },
        ) {
            Spacer(Modifier.height(12.dp))
            RailCollapseButton(
                collapsed = collapsed,
                expandProgress = expandProgress,
                onToggle = { AppSettingsStore.setSideRailCollapsed(context, !collapsed) },
            )
            Spacer(Modifier.height(2.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                items.forEachIndexed { index, item ->
                    if (index == pinnedIndex) return@forEachIndexed
                    RailItem(
                        item = item,
                        selected = index == selectedIndex,
                        collapsed = collapsed,
                        expandProgress = expandProgress,
                        onClick = { onItemClick(index) },
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            items.getOrNull(pinnedIndex)?.let { item ->
                RailItem(
                    item = item,
                    selected = pinnedIndex == selectedIndex,
                    collapsed = collapsed,
                    expandProgress = expandProgress,
                    onClick = { onItemClick(pinnedIndex) },
                )
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

/** 折叠 / 展开按钮：动作按钮（非 Tab），仅图标，名称由无障碍描述给出。 */
@Composable
private fun RailCollapseButton(
    collapsed: Boolean,
    expandProgress: Float,
    onToggle: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onToggle,
            )
            // 展开左 12 / 右 12；收起时图标在 56dp 行内居中（左 18 / 右 0）。
            .padding(
                start = 12.dp + 6.dp * (1f - expandProgress),
                end = 12.dp * expandProgress,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            painter = painterResource(
                if (collapsed) R.drawable.ic_sidebar_expand else R.drawable.ic_sidebar_collapse,
            ),
            contentDescription = stringResource(
                if (collapsed) R.string.nav_rail_expand else R.string.nav_rail_collapse,
            ),
            modifier = Modifier.size(20.dp),
            colorFilter = ColorFilter.tint(UnselectedGrey),
        )
    }
}

@Composable
private fun RailItem(
    item: LiquidGlassNavItem,
    selected: Boolean,
    collapsed: Boolean,
    expandProgress: Float,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clipToBounds()
            .background(
                color = if (selected) NavRailSelectedSurface else Color.Transparent,
                shape = AppComponentShape,
            )
            .selectable(
                selected = selected,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            )
            .padding(
                start = 12.dp + 6.dp * (1f - expandProgress),
                end = 12.dp * expandProgress,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NavigationTabIcon(
            iconRes = item.iconRes,
            // 收起时文字隐藏，名称改由图标语义承载（selectable 会合并后代语义）。
            contentDescription = if (collapsed) item.label else null,
            selected = selected,
            unselectedColor = UnselectedGrey,
            // 选中图标跟随主题色；文字与选中填充保持中性（不随主题色）。
            selectedColor = MaterialTheme.colorScheme.primary,
            size = 20.dp,
            animationLabel = "railIconFill${item.label}",
        )
        // 标签与行尾计数随宽度进度淡出；收起后清掉语义，避免与图标名称重复朗读。
        Row(
            modifier = Modifier
                .weight(1f)
                .graphicsLayer { alpha = expandProgress }
                .then(if (collapsed) Modifier.clearAndSetSemantics { } else Modifier),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.width(10.dp))
            Text(
                text = item.label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                color = if (selected) TextColor else UnselectedGrey,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            item.trailingText?.let { trailing ->
                Spacer(Modifier.width(8.dp))
                Text(
                    text = trailing,
                    style = MaterialTheme.typography.bodySmall,
                    color = UnselectedGrey,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * 固定栏：旧版悬浮卡片侧栏（平板侧栏改版前的实现原样回归），条目含图标与文字、垂直居中。
 * 复古玻璃使用独立的栏体底色与描边；[flushWithContent] 在书架卡片风格下去掉朝向内容区的外边距。
 */
@Composable
private fun FixedNavigationRail(
    selectedIndex: Int,
    items: List<LiquidGlassNavItem>,
    onItemClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
    flushWithContent: Boolean = false,
) {
    val cornerRadius = AppComponentCornerRadius
    val shape = RoundedCornerShape(topEnd = cornerRadius, bottomEnd = cornerRadius)
    val selectedColor = MaterialTheme.colorScheme.primary
    val unselectedColor = UnselectedGrey
    val itemColors = NavigationRailItemDefaults.colors(
        selectedIconColor = selectedColor,
        selectedTextColor = selectedColor,
        indicatorColor = Color.Transparent,
        unselectedIconColor = unselectedColor,
        unselectedTextColor = unselectedColor,
    )
    CompositionLocalProvider(LocalRippleConfiguration provides null) {
        Surface(
            modifier = modifier
                .fillMaxHeight()
                // 横屏三键导航可能位于侧面，栏体需避开起始侧系统栏。
                .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Start))
                .padding(top = 30.dp, end = if (flushWithContent) 0.dp else 12.dp, bottom = 30.dp),
            shape = shape,
            // 面板材质跟随外观主题：复古玻璃用深色玻璃面，流光玻璃用 13% 白色薄膜，其余用卡片色。
            color = when {
                AppThemeColors.isGlass -> GlassNavSurface
                AppThemeColors.isFlowGlass -> FlowSurface
                else -> NavWhite
            },
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(min = 80.dp)
                    .glassBorder(shape)
                    .padding(vertical = 4.dp)
                    .selectableGroup()
                    .semantics { isTraversalGroup = true },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
            ) {
                items.forEachIndexed { index, item ->
                    val selected = index == selectedIndex
                    NavigationRailItem(
                        selected = selected,
                        onClick = { onItemClick(index) },
                        icon = {
                            NavigationTabIcon(
                                iconRes = item.iconRes,
                                contentDescription = item.label,
                                selected = selected,
                                unselectedColor = unselectedColor,
                                selectedColor = selectedColor,
                                animationLabel = "railIconFill$index",
                            )
                        },
                        label = { Text(item.label) },
                        colors = itemColors,
                    )
                }
            }
        }
    }
}
