package com.tuffamogus.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LineStyle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.roundToInt
import kotlin.random.Random

private val FallbackDark = darkColorScheme(
    primary = Color(0xFFFFB951),
    onPrimary = Color(0xFF452B00),
    primaryContainer = Color(0xFF633F00),
    onPrimaryContainer = Color(0xFFFFDDB3),
    secondary = Color(0xFFFFB4AB),
    background = Color(0xFF141210),
    surface = Color(0xFF1D1A16)
)

private val FallbackLight = lightColorScheme(
    primary = Color(0xFF8B5000),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFDCBE),
    onPrimaryContainer = Color(0xFF2C1600)
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        SimStateStore.ensureLoaded(this)

        setContent {
            val darkTheme = isSystemInDarkTheme()
            val ctx = LocalContext.current
            val scheme = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                    if (darkTheme) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
                }
                darkTheme -> FallbackDark
                else -> FallbackLight
            }

            MaterialTheme(colorScheme = scheme) {
                TuffApp()
            }
        }
    }
}

@Composable
private fun TuffApp() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val settings by SimStateStore.settings.collectAsState()
    val isRunning by SimStateStore.isRunning.collectAsState()
    val countdownLeft by SimStateStore.countdownRemaining.collectAsState()
    val a11yLive by TuffAccessibilityService.isConnected.collectAsState()

    var tab by remember { mutableIntStateOf(0) }

    var hasOverlay by remember { mutableStateOf(HyperOsHelper.canOverlay(context)) }
    var hasA11y by remember {
        mutableStateOf(a11yLive || HyperOsHelper.isAccessibilityEnabled(context))
    }
    var hasBattery by remember {
        mutableStateOf(HyperOsHelper.isIgnoringBatteryOptimizations(context))
    }
    var hasFsi by remember { mutableStateOf(HyperOsHelper.canUseFullScreenIntent(context)) }
    var hasNotif by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= 33) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            } else true
        )
    }

    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { hasNotif = it }

    DisposableEffect(lifecycleOwner, a11yLive) {
        hasA11y = a11yLive || HyperOsHelper.isAccessibilityEnabled(context)
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasOverlay = HyperOsHelper.canOverlay(context)
                hasA11y = TuffAccessibilityService.isServiceConnected() ||
                    HyperOsHelper.isAccessibilityEnabled(context)
                hasBattery = HyperOsHelper.isIgnoringBatteryOptimizations(context)
                hasFsi = HyperOsHelper.canUseFullScreenIntent(context)
                if (Build.VERSION.SDK_INT >= 33) {
                    hasNotif = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) == PackageManager.PERMISSION_GRANTED
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    fun updateCfg(transform: (SimSettings) -> SimSettings) {
        SimStateStore.updateSettings(context, transform(settings))
        SimForegroundService.refreshIfRunning(context)
    }

    fun toggleRun() {
        if (isRunning) {
            SimForegroundService.stop(context)
            return
        }
        val a11yOk = TuffAccessibilityService.isServiceConnected() ||
            HyperOsHelper.isAccessibilityEnabled(context)
        if (!HyperOsHelper.canOverlay(context) && !a11yOk) {
            tab = 2
            Toast.makeText(context, "Cấp quyền trước", Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && !hasNotif) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        SimForegroundService.start(context, skipCountdown = false)
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Icon(Icons.Rounded.Home, null) },
                    label = { Text("Trang chủ") }
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    icon = { Icon(Icons.Rounded.Tune, null) },
                    label = { Text("Chỉnh") }
                )
                NavigationBarItem(
                    selected = tab == 2,
                    onClick = { tab = 2 },
                    icon = { Icon(Icons.Rounded.Security, null) },
                    label = { Text("Quyền") }
                )
            }
        }
    ) { padding ->
        when (tab) {
            0 -> HomeTab(
                padding = padding,
                settings = settings,
                isRunning = isRunning,
                countdownLeft = countdownLeft,
                hasOverlay = hasOverlay,
                hasA11y = hasA11y,
                onToggle = ::toggleRun,
                onOpenPerms = { tab = 2 },
                onUpdate = ::updateCfg
            )
            1 -> EditTab(
                padding = padding,
                settings = settings,
                onUpdate = ::updateCfg
            )
            2 -> PermsTab(
                padding = padding,
                hasOverlay = hasOverlay,
                hasA11y = hasA11y,
                hasNotif = hasNotif,
                hasFsi = hasFsi,
                hasBattery = hasBattery,
                onRequestNotif = {
                    if (Build.VERSION.SDK_INT >= 33) {
                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeTab(
    padding: PaddingValues,
    settings: SimSettings,
    isRunning: Boolean,
    countdownLeft: Int,
    hasOverlay: Boolean,
    hasA11y: Boolean,
    onToggle: () -> Unit,
    onOpenPerms: () -> Unit,
    onUpdate: ((SimSettings) -> SimSettings) -> Unit
) {
    val context = LocalContext.current

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Compact Hero Card
        item {
            ElevatedCard(
                shape = RoundedCornerShape(28.dp),
                colors = CardDefaults.elevatedCardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Image(
                            painter = painterResource(R.drawable.cover_lasus),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(76.dp)
                                .clip(RoundedCornerShape(22.dp))
                                .border(
                                    1.5.dp,
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                                    RoundedCornerShape(22.dp)
                                )
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "TUFF AMOGUS APP",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                StatusPill(
                                    text = BuildConfig.ROM_DISPLAY,
                                    container = MaterialTheme.colorScheme.secondaryContainer,
                                    content = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                StatusPill(
                                    text = when {
                                        isRunning && countdownLeft > 0 -> "${countdownLeft}s"
                                        isRunning -> "Đang bật"
                                        else -> "Sẵn sàng"
                                    },
                                    container = if (isRunning) {
                                        MaterialTheme.colorScheme.errorContainer
                                    } else {
                                        MaterialTheme.colorScheme.primaryContainer
                                    },
                                    content = if (isRunning) {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    } else {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    }
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = onToggle,
                            modifier = Modifier
                                .weight(1f)
                                .height(54.dp),
                            shape = RoundedCornerShape(18.dp),
                            colors = if (isRunning) {
                                ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError
                                )
                            } else {
                                ButtonDefaults.buttonColors()
                            }
                        ) {
                            Icon(
                                if (isRunning) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                                contentDescription = null
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                if (isRunning) "TẮT" else "BẬT",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        FilledTonalButton(
                            onClick = { HyperOsHelper.requestAddControlCenterTile(context) },
                            modifier = Modifier.height(54.dp),
                            shape = RoundedCornerShape(18.dp)
                        ) {
                            Icon(Icons.Rounded.GridView, null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Nút QS")
                        }
                    }
                }
            }
        }

        // Single concise permission warning if missing overlay or accessibility
        if (!hasA11y || !hasOverlay) {
            item {
                OutlinedCard(
                    shape = RoundedCornerShape(18.dp),
                    onClick = onOpenPerms,
                    colors = CardDefaults.outlinedCardColors(
                        containerColor = if (!hasA11y && !hasOverlay) {
                            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
                        } else {
                            MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.45f)
                        }
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            if (!hasA11y && !hasOverlay) Icons.Rounded.Warning else Icons.Rounded.Layers,
                            null,
                            tint = if (!hasA11y && !hasOverlay) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.tertiary
                            }
                        )
                        Text(
                            text = when {
                                !hasA11y && !hasOverlay -> "Chưa bật quyền"
                                !hasA11y -> "Bật Trợ năng để đè Control Center"
                                else -> "Thiếu quyền đè ứng dụng"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            "Mở",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // Compact timer + shuffle row
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(0 to "Ngay", 3 to "3s", 5 to "5s", 10 to "10s", 30 to "30s").forEach { (s, lbl) ->
                        FilterChip(
                            selected = settings.countdownSeconds == s,
                            onClick = { onUpdate { it.copy(countdownSeconds = s) } },
                            label = { Text(lbl) }
                        )
                    }
                }
                FilledTonalIconButton(
                    onClick = { onUpdate { it.copy(seed = Random.nextInt(1, 999_999)) } }
                ) {
                    Icon(Icons.Rounded.Casino, contentDescription = "Đổi vị trí")
                }
            }
        }

        // 2-Column Preset Grid
        item {
            Text(
                "Preset",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 2.dp)
            )
        }

        val rows = BUILTIN_PRESETS.chunked(2)
        items(rows.size) { rowIdx ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                for (preset in rows[rowIdx]) {
                    PresetGridCard(
                        preset = preset,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onUpdate { cur ->
                                preset.transform(cur).copy(seed = Random.nextInt(1, 999_999))
                            }
                            Toast.makeText(context, preset.title, Toast.LENGTH_SHORT).show()
                        }
                    )
                }
                if (rows[rowIdx].size == 1) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun PresetGridCard(
    preset: PresetItem,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val icon: ImageVector = when (preset.id) {
        "oled_green", "green_pink_mix" -> Icons.Rounded.LineStyle
        "ink_bleed_corner", "pure_ink_only" -> Icons.Rounded.BlurOn
        "drop_smash_zone_freeze" -> Icons.Rounded.BrokenImage
        "full_freeze_troll", "dying_panel_ghost" -> Icons.Rounded.TouchApp
        else -> Icons.Rounded.Layers
    }

    ElevatedCard(
        shape = RoundedCornerShape(20.dp),
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(34.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            icon,
                            null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        preset.badge,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
            Text(
                preset.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun EditTab(
    padding: PaddingValues,
    settings: SimSettings,
    onUpdate: ((SimSettings) -> SimSettings) -> Unit
) {
    val context = LocalContext.current

    // 0 = Đơn giản, 1 = Chi tiết
    var editMode by remember { mutableIntStateOf(0) }
    // Simple sub-tab: 0 = Sọc, 1 = Mực, 2 = Liệt
    var simpleTab by remember { mutableIntStateOf(0) }

    // Detail drawing studio state
    // 0 = Vẽ mực tự do, 1 = Cục mực, 2 = Sọc dọc, 3 = Sọc ngang, 4 = Nứt kính
    var drawTool by remember { mutableIntStateOf(0) }
    var drawColorMode by remember { mutableIntStateOf(settings.colorMode) }
    var drawLineThickness by remember { mutableIntStateOf(settings.lineThickness) }
    var inkBrushRadius by remember { mutableFloatStateOf(0.032f) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Fixed interactive Rust live preview
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(250.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color.Black)
                    .border(
                        1.5.dp,
                        MaterialTheme.colorScheme.outlineVariant,
                        RoundedCornerShape(24.dp)
                    )
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        RustRenderView(ctx, darkBackdrop = true).apply {
                            setOnTouchListener { v, ev ->
                                val w = v.width.coerceAtLeast(1).toFloat()
                                val h = v.height.coerceAtLeast(1).toFloat()
                                val nx = (ev.x / w).coerceIn(0.01f, 0.99f)
                                val ny = (ev.y / h).coerceIn(0.01f, 0.99f)

                                when (ev.actionMasked) {
                                    MotionEvent.ACTION_DOWN -> {
                                        v.parent?.requestDisallowInterceptTouchEvent(true)
                                        when (drawTool) {
                                            0 -> RustEngine.nativeBeginInkStroke(nx, ny, inkBrushRadius)
                                            1 -> RustEngine.nativeAddManualInk(nx, ny, (inkBrushRadius * 2.4f).coerceIn(0.03f, 0.25f))
                                            2 -> RustEngine.nativeAddManualLine(nx, false, drawColorMode, drawLineThickness)
                                            3 -> RustEngine.nativeAddManualLine(ny, true, drawColorMode, drawLineThickness)
                                            4 -> RustEngine.nativeAddManualCrack(nx, ny)
                                        }
                                        SimForegroundService.refreshIfRunning(context)
                                    }
                                    MotionEvent.ACTION_MOVE -> {
                                        if (drawTool == 0) {
                                            RustEngine.nativeAppendInkStroke(nx, ny, inkBrushRadius)
                                            SimForegroundService.refreshIfRunning(context)
                                        }
                                    }
                                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                        v.parent?.requestDisallowInterceptTouchEvent(false)
                                    }
                                }
                                true
                            }
                        }
                    }
                )

                // Floating Undo / Clear controls
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilledTonalIconButton(
                        onClick = {
                            RustEngine.nativeUndoManual()
                            SimForegroundService.refreshIfRunning(context)
                        },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Undo, "Hoàn tác", modifier = Modifier.size(18.dp))
                    }
                    FilledTonalIconButton(
                        onClick = {
                            RustEngine.nativeClearManual()
                            SimForegroundService.refreshIfRunning(context)
                        },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(Icons.Rounded.DeleteSweep, "Xóa", modifier = Modifier.size(18.dp))
                    }
                }

                // Subtle hint pill
                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.6f),
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(10.dp)
                ) {
                    Text(
                        text = when (drawTool) {
                            0 -> "Kéo tay vẽ mực"
                            1 -> "Chạm đặt cục mực"
                            2 -> "Chạm đặt sọc dọc"
                            3 -> "Chạm đặt sọc ngang"
                            else -> "Chạm tạo vết nứt"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        }

        // Mode switcher: Đơn giản | Chi tiết
        item {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = editMode == 0,
                    onClick = { editMode = 0 },
                    shape = SegmentedButtonDefaults.itemShape(0, 2)
                ) { Text("Đơn giản") }
                SegmentedButton(
                    selected = editMode == 1,
                    onClick = { editMode = 1 },
                    shape = SegmentedButtonDefaults.itemShape(1, 2)
                ) { Text("Chi tiết") }
            }
        }

        if (editMode == 0) {
            // Simple mode: 3 clean pills Sọc | Mực | Liệt
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "Sọc", 1 to "Mực", 2 to "Liệt").forEach { (id, lbl) ->
                        FilterChip(
                            selected = simpleTab == id,
                            onClick = { simpleTab = id },
                            label = { Text(lbl) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            item {
                ElevatedCard(shape = RoundedCornerShape(22.dp)) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        when (simpleTab) {
                            0 -> {
                                MiniSlider("Số sọc", "${settings.lineCount}", settings.lineCount.toFloat(), 0f..40f) { v ->
                                    onUpdate { it.copy(lineCount = v.roundToInt()) }
                                }
                                MiniSlider("Độ dày", "${settings.lineThickness}px", settings.lineThickness.toFloat(), 1f..8f) { v ->
                                    onUpdate { it.copy(lineThickness = v.roundToInt()) }
                                }
                                ColorSwatchRow(selectedMode = settings.colorMode) { m ->
                                    drawColorMode = m
                                    onUpdate { it.copy(colorMode = m) }
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf(0 to "Dọc", 1 to "Ngang", 2 to "Cả hai").forEach { (o, l) ->
                                        FilterChip(
                                            selected = settings.orientationMode == o,
                                            onClick = { onUpdate { it.copy(orientationMode = o) } },
                                            label = { Text(l) }
                                        )
                                    }
                                }
                                MiniSlider("Nháy PWM", "${settings.flickerIntensity}%", settings.flickerIntensity.toFloat(), 0f..100f) { v ->
                                    onUpdate { it.copy(flickerIntensity = v.roundToInt()) }
                                }
                            }
                            1 -> {
                                MiniSlider("Số đốm", "${settings.inkCount}", settings.inkCount.toFloat(), 0f..16f) { v ->
                                    onUpdate { it.copy(inkCount = v.roundToInt()) }
                                }
                                MiniSlider("Cỡ mực", "${settings.inkSizePermille}", settings.inkSizePermille.toFloat(), 30f..300f) { v ->
                                    onUpdate { it.copy(inkSizePermille = v.roundToInt()) }
                                }
                                MiniSlider("Loang", "${settings.inkSpreadSpeed}%", settings.inkSpreadSpeed.toFloat(), 0f..100f) { v ->
                                    onUpdate { it.copy(inkSpreadSpeed = v.roundToInt()) }
                                }
                                MiniSlider("Nứt kính", "${settings.crackCount}", settings.crackCount.toFloat(), 0f..6f) { v ->
                                    onUpdate { it.copy(crackCount = v.roundToInt()) }
                                }
                            }
                            else -> {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf(
                                        0 to "Tắt",
                                        3 to "Vùng hỏng",
                                        2 to "Nửa dưới",
                                        1 to "Toàn màn",
                                        4 to "Loạn"
                                    ).forEach { (m, l) ->
                                        FilterChip(
                                            selected = settings.touchFreezeMode == m,
                                            onClick = { onUpdate { it.copy(touchFreezeMode = m) } },
                                            label = { Text(l) }
                                        )
                                    }
                                }
                                HorizontalDivider()
                                CompactSwitch("Màn hình khóa", settings.showOnLockScreen) { c ->
                                    onUpdate { it.copy(showOnLockScreen = c) }
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf(60 to "1p", 180 to "3p", 300 to "5p", 0 to "Không tự tắt").forEach { (sec, l) ->
                                        FilterChip(
                                            selected = settings.autoStopSeconds == sec,
                                            onClick = { onUpdate { it.copy(autoStopSeconds = sec) } },
                                            label = { Text(l) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            // Detail Mode: Full custom drawing studio + advanced switches
            item {
                ElevatedCard(shape = RoundedCornerShape(22.dp)) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("Công cụ vẽ", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            listOf(
                                0 to "Vẽ mực",
                                1 to "Cục mực",
                                2 to "Sọc dọc",
                                3 to "Sọc ngang",
                                4 to "Nứt"
                            ).forEach { (id, lbl) ->
                                FilterChip(
                                    selected = drawTool == id,
                                    onClick = { drawTool = id },
                                    label = { Text(lbl) }
                                )
                            }
                        }

                        if (drawTool == 2 || drawTool == 3) {
                            Text("Màu sọc vẽ", style = MaterialTheme.typography.labelLarge)
                            ColorSwatchRow(selectedMode = drawColorMode) { drawColorMode = it }
                            MiniSlider("Cỡ sọc vẽ", "${drawLineThickness}px", drawLineThickness.toFloat(), 1f..8f) {
                                drawLineThickness = it.roundToInt()
                            }
                        } else if (drawTool == 0 || drawTool == 1) {
                            MiniSlider(
                                if (drawTool == 0) "Cỡ bút mực" else "Cỡ cục mực",
                                "${(inkBrushRadius * 1000).roundToInt()}",
                                inkBrushRadius,
                                0.012f..0.11f
                            ) { inkBrushRadius = it }
                        }
                    }
                }
            }

            item {
                ElevatedCard(shape = RoundedCornerShape(22.dp)) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Nâng cao", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        CompactSwitch("Cổ cáp COF (56 cột)", settings.flexCableRibbon) { c ->
                            onUpdate { it.copy(flexCableRibbon = c) }
                        }
                        if (settings.flexCableRibbon) {
                            MiniSlider("Vị trí cáp", "${settings.flexRibbonPosPermille / 10}%", settings.flexRibbonPosPermille.toFloat(), 80f..920f) { v ->
                                onUpdate { it.copy(flexRibbonPosPermille = v.roundToInt()) }
                            }
                        }
                        CompactSwitch("Sọc đứt đoạn", settings.brokenLines) { c ->
                            onUpdate { it.copy(brokenLines = c) }
                        }
                        CompactSwitch("Lan nặng dần", settings.progressiveSpread) { c ->
                            onUpdate { it.copy(progressiveSpread = c) }
                        }
                        CompactSwitch("Bóng chạm ma", settings.ghostTouchVisual) { c ->
                            onUpdate { it.copy(ghostTouchVisual = c) }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(0 to "Không ám", 1 to "Ám xanh", 2 to "Ám tím", 3 to "Sóng PWM").forEach { (id, l) ->
                                FilterChip(
                                    selected = settings.oledTintMode == id,
                                    onClick = { onUpdate { it.copy(oledTintMode = id) } },
                                    label = { Text(l) }
                                )
                            }
                        }
                        MiniSlider("Điểm chết", "${settings.deadPixelCount}", settings.deadPixelCount.toFloat(), 0f..200f) { v ->
                            onUpdate { it.copy(deadPixelCount = v.roundToInt()) }
                        }
                    }
                }
            }

            item {
                ElevatedCard(shape = RoundedCornerShape(22.dp)) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            "Khe Control Center (${BuildConfig.ROM_DISPLAY})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        MiniSlider("Ngang góc phải", "${settings.ccRightWidthDp}dp", settings.ccRightWidthDp.toFloat(), 32f..120f) { v ->
                            onUpdate { it.copy(ccRightWidthDp = v.roundToInt()) }
                        }
                        MiniSlider("Cao sát mép", "${settings.ccTopHeightDp}dp", settings.ccTopHeightDp.toFloat(), 12f..48f) { v ->
                            onUpdate { it.copy(ccTopHeightDp = v.roundToInt()) }
                        }
                        CompactSwitch("5 chạm góc trái tắt", settings.backupCornerTapStop) { c ->
                            onUpdate { it.copy(backupCornerTapStop = c) }
                        }
                        FilledTonalButton(
                            onClick = {
                                HyperOsHelper.applyLockScreenWallpaper(context) { ok ->
                                    Toast.makeText(
                                        context,
                                        if (ok) "Đã đặt hình nền khóa" else "Lỗi đặt hình nền",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.Wallpaper, null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Đặt làm hình nền khóa")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ColorSwatchRow(
    selectedMode: Int,
    onSelect: (Int) -> Unit
) {
    val items = listOf(
        Triple(0, "Xanh", Brush.linearGradient(listOf(Color(0xFF00FF0A), Color(0xFF00C853)))),
        Triple(1, "Hồng", Brush.linearGradient(listOf(Color(0xFFFF00BE), Color(0xFFD500F9)))),
        Triple(2, "X+H", Brush.linearGradient(listOf(Color(0xFF00FF0A), Color(0xFFFF00BE)))),
        Triple(3, "Trắng", Brush.linearGradient(listOf(Color(0xFFFFFFFF), Color(0xFFE0E0E0)))),
        Triple(4, "RGB", Brush.linearGradient(listOf(Color(0xFFFF1744), Color(0xFF00E676), Color(0xFF2979FF)))),
        Triple(5, "Đen", Brush.linearGradient(listOf(Color(0xFF111111), Color(0xFF000000))))
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        items.forEach { (mode, label, brush) ->
            val selected = selectedMode == mode
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.clickable { onSelect(mode) }
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(brush)
                        .border(
                            width = if (selected) 3.dp else 1.dp,
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                            shape = CircleShape
                        )
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                )
            }
        }
    }
}

@Composable
private fun PermsTab(
    padding: PaddingValues,
    hasOverlay: Boolean,
    hasA11y: Boolean,
    hasNotif: Boolean,
    hasFsi: Boolean,
    hasBattery: Boolean,
    onRequestNotif: () -> Unit
) {
    val context = LocalContext.current
    val isColorOs = remember { HyperOsHelper.isColorOsBuild() || HyperOsHelper.isColorOsDevice() }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text(
                text = if (isColorOs) "Quyền ColorOS 17" else "Quyền HyperOS 4",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.ExtraBold,
                modifier = Modifier.padding(start = 4.dp, bottom = 4.dp)
            )
        }

        item {
            PermRow(
                title = "Trợ năng (đè Control Center)",
                done = hasA11y,
                btnText = if (hasA11y) "Xong" else "Bật",
                secondaryBtn = "Mở App",
                onSecondary = { HyperOsHelper.openAppDetails(context) },
                onClick = { HyperOsHelper.openAccessibilitySettings(context) }
            )
        }

        item {
            PermRow(
                title = "Hiển thị trên app khác",
                done = hasOverlay,
                btnText = if (hasOverlay) "Xong" else "Bật",
                onClick = { HyperOsHelper.openOverlayPermission(context) }
            )
        }

        item {
            PermRow(
                title = "Nút Control Center (QS Tile)",
                done = null,
                btnText = "Thêm",
                onClick = { HyperOsHelper.requestAddControlCenterTile(context) }
            )
        }

        if (isColorOs) {
            item {
                PermRow(
                    title = "Tự khởi chạy (ColorOS)",
                    done = null,
                    btnText = "Mở",
                    onClick = { HyperOsHelper.openColorOsAutoLaunch(context) }
                )
            }
            item {
                PermRow(
                    title = "Hoạt động nền / Pin",
                    done = hasBattery,
                    btnText = if (hasBattery) "Xong" else "Mở",
                    onClick = { HyperOsHelper.openColorOsBattery(context) }
                )
            }
        } else {
            item {
                PermRow(
                    title = "Quyền khác (HyperOS)",
                    done = null,
                    btnText = "Mở",
                    onClick = { HyperOsHelper.openHyperOsOtherPermissions(context) }
                )
            }
            item {
                PermRow(
                    title = "Tự khởi chạy (HyperOS)",
                    done = null,
                    btnText = "Mở",
                    onClick = { HyperOsHelper.openHyperOsAutostart(context) }
                )
            }
            item {
                PermRow(
                    title = "Pin không hạn chế",
                    done = hasBattery,
                    btnText = if (hasBattery) "Xong" else "Bật",
                    onClick = { HyperOsHelper.requestBatteryUnrestricted(context) }
                )
            }
        }

        item {
            PermRow(
                title = "Thông báo & Màn khóa",
                done = hasNotif && hasFsi,
                btnText = if (hasNotif && hasFsi) "Xong" else "Bật",
                onClick = {
                    if (!hasNotif) onRequestNotif() else HyperOsHelper.openFullScreenIntentSettings(context)
                }
            )
        }
    }
}

@Composable
private fun PermRow(
    title: String,
    done: Boolean?,
    btnText: String,
    secondaryBtn: String? = null,
    onSecondary: (() -> Unit)? = null,
    onClick: () -> Unit
) {
    ElevatedCard(shape = RoundedCornerShape(18.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (done != null) {
                Icon(
                    if (done) Icons.Rounded.CheckCircle else Icons.Rounded.Layers,
                    null,
                    tint = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(20.dp)
                )
            }
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (secondaryBtn != null && onSecondary != null) {
                OutlinedButton(
                    onClick = onSecondary,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(secondaryBtn, style = MaterialTheme.typography.labelMedium)
                }
            }
            FilledTonalButton(
                onClick = onClick,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Text(btnText, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun StatusPill(text: String, container: Color, content: Color) {
    Surface(shape = CircleShape, color = container) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = content,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun MiniSlider(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(
                valueText,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(value = value, onValueChange = onValueChange, valueRange = valueRange)
    }
}

@Composable
private fun CompactSwitch(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
