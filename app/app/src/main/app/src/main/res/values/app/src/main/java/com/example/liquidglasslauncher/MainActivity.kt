package com.example.liquidglasslauncher

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.WindowCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.ceil

// ==========================================
// 1. DATA MODEL สำหรับเก็บข้อมูลแอป
// ==========================================
data class AppInfo(
    val label: String,
    val packageName: String,
    val iconBitmap: ImageBitmap
)

// ==========================================
// 2. AGSL SHADER สำหรับ LIQUID GLASS (iOS 26 Style)
// ==========================================
private const val LIQUID_REFRACTION_SHADER = """
    uniform shader content;
    uniform float2 resolution;
    uniform float time;

    half4 main(float2 fragCoord) {
        float2 uv = fragCoord / resolution;
        
        // คำนวณระยะห่างจากขอบเพื่อทำเอฟเฟกต์ความโค้งนูนของเลนส์หยดน้ำ (Edge Refraction)
        float2 edgeDist = min(uv, 1.0 - uv);
        float edgeFactor = smoothstep(0.0, 0.15, min(edgeDist.x, edgeDist.y));
        
        // บิดเบือนพิกัดแสงเล็กน้อยบริเวณขอบกระจก (Chromatic & Liquid Distortion)
        float2 centerOffset = uv - 0.5;
        float2 distortedCoord = fragCoord - (centerOffset * (1.0 - edgeFactor) * 14.0);
        
        // แยกสี RGB เล็กน้อยที่ขอบกระจก (Chromatic Aberration แบบเลนส์แก้วจริง)
        float shift = (1.0 - edgeFactor) * 2.2;
        half r = content.eval(distortedCoord + float2(shift, 0.0)).r;
        half g = content.eval(distortedCoord).g;
        half b = content.eval(distortedCoord - float2(shift, 0.0)).b;
        half a = content.eval(distortedCoord).a;

        // เพิ่มประกายแสงสะท้อน (Specular Sheen) เคลื่อนไหวเบาๆ
        float sheen = sin((uv.x + uv.y) * 4.0 + time) * 0.03 * (1.0 - edgeFactor);
        
        return half4(r + sheen, g + sheen, b + sheen, a);
    }
"""

// ==========================================
// 3. CUSTOM MODIFIER: LIQUID GLASS SURFACE
// ==========================================
fun Modifier.liquidGlassCard(
    cornerRadius: Dp = 28.dp,
    glassOpacity: Float = 0.20f,
    enableShader: Boolean = true
): Modifier = composed {
    val shape = RoundedCornerShape(cornerRadius)
    var sizePx by remember { mutableStateOf(Offset(1f, 1f)) }

    // อนิเมชันแสงสะท้อนบนผิวกระจกแบบนุ่มนวล
    val infiniteTransition = rememberInfiniteTransition(label = "liquidShimmer")
    val shimmerTime by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 6.28f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 7000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "shimmerTime"
    )

    // ไล่สีพื้นผิวกระจกแบบ iOS Liquid Glass
    val surfaceBrush = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = glassOpacity + 0.16f),
            Color.White.copy(alpha = glassOpacity * 0.45f),
            Color(0xFFB8E2FF).copy(alpha = glassOpacity * 0.75f)
        ),
        start = Offset(0f, 0f),
        end = Offset(sizePx.x, sizePx.y)
    )

    // ขอบสะท้อนแสง Specular Rim (สว่างมุมบนซ้าย & มุมล่างขวา)
    val rimBrush = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.85f),
            Color.White.copy(alpha = 0.18f),
            Color.White.copy(alpha = 0.08f),
            Color(0xFFDDF0FF).copy(alpha = 0.55f)
        ),
        start = Offset(0f, 0f),
        end = Offset(sizePx.x, sizePx.y)
    )

    this
        .onSizeChanged {
            sizePx = Offset(it.width.toFloat().coerceAtLeast(1f), it.height.toFloat().coerceAtLeast(1f))
        }
        .shadow(
            elevation = 18.dp,
            shape = shape,
            ambientColor = Color.Black.copy(alpha = 0.30f),
            spotColor = Color.Black.copy(alpha = 0.30f)
        )
        .clip(shape)
        .then(
            if (enableShader && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Modifier.graphicsLayer {
                    val shader = RuntimeShader(LIQUID_REFRACTION_SHADER)
                    shader.setFloatUniform("resolution", sizePx.x, sizePx.y)
                    shader.setFloatUniform("time", shimmerTime)
                    renderEffect = RenderEffect
                        .createRuntimeShaderEffect(shader, "content")
                        .asComposeRenderEffect()
                }
            } else Modifier
        )
        .background(brush = surfaceBrush)
        .border(width = 1.3.dp, brush = rimBrush, shape = shape)
        // เพิ่ม Inner Highlight ด้านบนให้ดูนูนเหมือนหยดน้ำ
        .drawWithContent {
            drawContent()
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.35f),
                        Color.Transparent
                    ),
                    startY = 0f,
                    endY = size.height * 0.35f
                ),
                cornerRadius = CornerRadius(cornerRadius.toPx(), cornerRadius.toPx()),
                style = Stroke(width = 2.dp.toPx())
            )
        }
}

// ==========================================
// 4. MAIN ACTIVITY (ตั้งค่าระบบ & 120Hz)
// ==========================================
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // แสดงผลแบบเต็มจอ Edge-to-Edge บน S24 FE
        WindowCompat.setDecorFitsSystemWindows(window, false)

        // เปิดใช้งาน Window-level Blur ให้เบลอทะลุเห็น Wallpaper จริง
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.attributes.blurBehindRadius = 45
        }

        // บังคับโหมด 120Hz บนจอ Dynamic AMOLED 2X ของ S24 FE
        setHighRefreshRate()

        setContent {
            MaterialTheme {
                LiquidGlassLauncherRoot()
            }
        }
    }

    private fun setHighRefreshRate() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.supportedModes?.maxByOrNull { it.refreshRate }?.let { maxMode ->
                val params = window.attributes
                params.preferredDisplayModeId = maxMode.modeId
                window.attributes = params
            }
        }
    }
}

// ==========================================
// 5. หน้าจอหลักของ LAUNCHER
// ==========================================
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LiquidGlassLauncherRoot() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var allApps by remember { mutableStateOf<List<AppInfo>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var isSearchOpen by remember { mutableStateOf(false) }
    var selectedAppForMenu by remember { mutableStateOf<AppInfo?>(null) }

    // โหลดแอปทั้งหมดและอัปเดตอัตโนมัติเมื่อมีการติดตั้งหรือลบแอป
    LaunchedEffect(Unit) {
        allApps = fetchInstalledApps(context)
        isLoading = false
    }

    DisposableEffect(context) {
        val packageReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                scope.launch {
                    allApps = fetchInstalledApps(context)
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        context.registerReceiver(packageReceiver, filter)
        onDispose { context.unregisterReceiver(packageReceiver) }
    }

    // ป้องกันปุ่ม Back ปิด Launcher และใช้ปุ่ม Back เพื่อปิดหน้าค้นหาหรือกลับหน้าแรกแทน
    PredictiveBackHandler(enabled = true) { progress ->
        try {
            progress.collect { }
            if (isSearchOpen) {
                isSearchOpen = false
            } else if (selectedAppForMenu != null) {
                selectedAppForMenu = null
            }
        } catch (_: Exception) { }
    }

    // แบ่งแอปเป็นหน้าละ 16 แอป (4 คอลัมน์ x 4 แถว)
    val appsPerPage = 16
    val pageCount = remember(allApps) {
        ceil(allApps.size / appsPerPage.toFloat()).toInt().coerceAtLeast(1)
    }
    val pagerState = rememberPagerState(pageCount = { pageCount })

    // เลือก 4 แอปยอดนิยมสำหรับวางบน Dock (โทรศัพท์, ข้อความ, เบราว์เซอร์, กล้อง หรือ 4 แอปแรก)
    val dockApps = remember(allApps) { selectDockApps(allApps) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.12f)) // ดรอปแสงพื้นหลังเล็กน้อยให้กระจกเด่นขึ้น
            .pointerInput(Unit) {
                // ปัดลงที่หน้าจอเพื่อเปิด Notification Shade หรือปัดขึ้นเพื่อเปิด Search
                detectVerticalDragGestures { _, dragAmount ->
                    if (dragAmount > 35f) {
                        expandNotificationPanel(context)
                    } else if (dragAmount < -35f) {
                        isSearchOpen = true
                    }
                }
            }
            .systemBarsPadding()
            .padding(horizontal = 18.dp, vertical = 12.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // 1. วิดเจ็ตด้านบน: นาฬิกา วันที่ และแบตเตอรี่แบบ Liquid Glass
            LiquidTopWidget()

            // 2. หน้าเพจแสดงแอป (ปัดซ้าย-ขวาได้แบบ iOS)
            if (isLoading) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Color.White)
                }
            } else {
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 12.dp)
                ) { pageIndex ->
                    val start = pageIndex * appsPerPage
                    val end = (start + appsPerPage).coerceAtMost(allApps.size)
                    val pageApps = if (start < end) allApps.subList(start, end) else emptyList()

                    LazyVerticalGrid(
                        columns = GridCells.Fixed(4),
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        userScrollEnabled = false
                    ) {
                        items(pageApps, key = { it.packageName }) { app ->
                            LiquidAppItem(
                                app = app,
                                showLabel = true,
                                onClick = { launchApp(context, app.packageName) },
                                onLongClick = { selectedAppForMenu = app }
                            )
                        }
                    }
                }
            }

            // 3. แถบ Page Indicator & ปุ่มค้นหาแบบแคปซูลกระจกใส (iOS Spotlight Pill)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth()
            ) {
                // จุดบอกหน้าเพจ
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(bottom = 10.dp)
                ) {
                    repeat(pageCount) { index ->
                        val isSelected = pagerState.currentPage == index
                        Box(
                            modifier = Modifier
                                .height(6.dp)
                                .width(if (isSelected) 18.dp else 6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isSelected) Color.White
                                    else Color.White.copy(alpha = 0.35f)
                                )
                        )
                    }
                }

                // ปุ่ม Search Pill
                Box(
                    modifier = Modifier
                        .padding(bottom = 14.dp)
                        .liquidGlassCard(cornerRadius = 50.dp, glassOpacity = 0.24f, enableShader = false)
                        .clickable { isSearchOpen = true }
                        .padding(horizontal = 22.dp, vertical = 9.dp)
                ) {
                    Text(
                        text = "🔍 ค้นหาแอปใน S24 FE",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            // 4. Liquid Glass Dock ด้านล่าง
            LiquidDockBar(
                dockApps = dockApps,
                onAppClick = { launchApp(context, it.packageName) },
                onAppLongClick = { selectedAppForMenu = it }
            )
        }

        // 5. หน้าต่างค้นหาแอปแบบกระจกเบลอ (Spotlight Search Overlay)
        AnimatedVisibility(
            visible = isSearchOpen,
            enter = fadeIn() + slideInVertically(initialOffsetY = { it / 3 }),
            exit = fadeOut() + slideOutVertically(targetOffsetY = { it / 3 })
        ) {
            LiquidSearchOverlay(
                allApps = allApps,
                onClose = { isSearchOpen = false },
                onAppClick = {
                    isSearchOpen = false
                    launchApp(context, it.packageName)
                }
            )
        }

        // 6. เมนูด่วนแบบกระจกเมื่อกดค้างที่ไอคอนแอป (iOS Context Menu)
        selectedAppForMenu?.let { app ->
            LiquidContextMenuDialog(
                app = app,
                onDismiss = { selectedAppForMenu = null },
                onAppInfo = {
                    selectedAppForMenu = null
                    openAppSettings(context, app.packageName)
                },
                onUninstall = {
                    selectedAppForMenu = null
                    uninstallApp(context, app.packageName)
                }
            )
        }
    }
}

// ==========================================
// 6. วิดเจ็ตนาฬิกา วันที่ และแบตเตอรี่แบบ REAL-TIME
// ==========================================
@Composable
fun LiquidTopWidget() {
    val context = LocalContext.current
    var currentTime by remember { mutableStateOf("") }
    var currentDate by remember { mutableStateOf("") }
    var batteryLevel by remember { mutableIntStateOf(100) }

    LaunchedEffect(Unit) {
        val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
        val dateFormat = SimpleDateFormat("EEEEที่ d MMMM yyyy", Locale("th", "TH"))
        while (true) {
            val now = Date()
            currentTime = timeFormat.format(now)
            currentDate = dateFormat.format(now)

            val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            batteryLevel = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            delay(1000L)
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(132.dp)
            .liquidGlassCard(cornerRadius = 34.dp, glassOpacity = 0.22f)
            .padding(horizontal = 24.dp, vertical = 18.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            Text(
                text = currentDate,
                color = Color.White.copy(alpha = 0.85f),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = currentTime,
                color = Color.White,
                fontSize = 52.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-1.5).sp
            )
        }

        // แคปซูลแสดงแบตเตอรี่ด้านขวา
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .liquidGlassCard(cornerRadius = 22.dp, glassOpacity = 0.26f, enableShader = false)
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Text(
                text = "⚡ แบตเตอรี่",
                color = Color.White.copy(alpha = 0.8f),
                fontSize = 11.sp
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "$batteryLevel%",
                color = Color(0xFFB5FFCE),
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

// ==========================================
// 7. ไอคอนแอปพร้อม SPRING PHYSICS & กรอบกระจก
// ==========================================
@Composable
fun LiquidAppItem(
    app: AppInfo,
    showLabel: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    var isPressed by remember { mutableStateOf(false) }

    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.84f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "appBounce"
    )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .scale(scale)
            .pointerInput(app.packageName) {
                detectTapGestures(
                    onPress = {
                        isPressed = true
                        tryAwaitRelease()
                        isPressed = false
                    },
                    onTap = { onClick() },
                    onLongPress = { onLongClick() }
                )
            }
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .liquidGlassCard(cornerRadius = 20.dp, glassOpacity = 0.26f, enableShader = false)
                .padding(9.dp),
            contentAlignment = Alignment.Center
        ) {
            Image(
                bitmap = app.iconBitmap,
                contentDescription = app.label,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(14.dp))
            )
        }

        if (showLabel) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = app.label,
                color = Color.White,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                style = TextStyle(
                    shadow = Shadow(
                        color = Color.Black.copy(alpha = 0.65f),
                        offset = Offset(0f, 2f),
                        blurRadius = 4f
                    )
                )
            )
        }
    }
}

// ==========================================
// 8. LIQUID GLASS DOCK ด้านล่าง
// ==========================================
@Composable
fun LiquidDockBar(
    dockApps: List<AppInfo>,
    onAppClick: (AppInfo) -> Unit,
    onAppLongClick: (AppInfo) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(94.dp)
            .liquidGlassCard(cornerRadius = 36.dp, glassOpacity = 0.28f)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        dockApps.forEach { app ->
            LiquidAppItem(
                app = app,
                showLabel = false,
                onClick = { onAppClick(app) },
                onLongClick = { onAppLongClick(app) }
            )
        }
    }
}

// ==========================================
// 9. หน้าต่างค้นหาแอป (SPOTLIGHT GLASS OVERLAY)
// ==========================================
@Composable
fun LiquidSearchOverlay(
    allApps: List<AppInfo>,
    onClose: () -> Unit,
    onAppClick: (AppInfo) -> Unit
) {
    var query by remember { mutableStateOf("") }
    val filteredApps = remember(query, allApps) {
        if (query.isBlank()) allApps
        else allApps.filter { it.label.contains(query, ignoreCase = true) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClose
            )
            .padding(top = 24.dp, start = 16.dp, end = 16.dp, bottom = 16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassCard(cornerRadius = 36.dp, glassOpacity = 0.30f)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {} // กันการกดทะลุการ์ด
                )
                .padding(20.dp)
        ) {
            // ช่องพิมพ์ค้นหา
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlassCard(cornerRadius = 20.dp, glassOpacity = 0.25f, enableShader = false)
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Text(text = "🔍", fontSize = 16.sp)
                Spacer(modifier = Modifier.width(10.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(
                            text = "พิมพ์ชื่อแอปที่ต้องการเปิด...",
                            color = Color.White.copy(alpha = 0.6f),
                            fontSize = 15.sp
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        textStyle = TextStyle(color = Color.White, fontSize = 15.sp),
                        singleLine = true,
                        cursorBrush = SolidColor(Color.White),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (query.isNotEmpty()) {
                    Text(
                        text = "ล้าง",
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 13.sp,
                        modifier = Modifier.clickable { query = "" }
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // ตารางผลลัพธ์การค้นหา
            LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(filteredApps, key = { it.packageName }) { app ->
                    LiquidAppItem(
                        app = app,
                        showLabel = true,
                        onClick = { onAppClick(app) },
                        onLongClick = {}
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // ปุ่มปิดหน้าต่าง
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .liquidGlassCard(cornerRadius = 24.dp, glassOpacity = 0.25f, enableShader = false)
                    .clickable { onClose() }
            ) {
                Text(
                    text = "ปิดหน้าต่างค้นหา",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

// ==========================================
// 10. เมนูเมื่อกดค้างที่ไอคอน (QUICK ACTION MENU)
// ==========================================
@Composable
fun LiquidContextMenuDialog(
    app: AppInfo,
    onDismiss: () -> Unit,
    onAppInfo: () -> Unit,
    onUninstall: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .width(260.dp)
                .liquidGlassCard(cornerRadius = 30.dp, glassOpacity = 0.32f)
                .padding(22.dp)
        ) {
            Image(
                bitmap = app.iconBitmap,
                contentDescription = app.label,
                modifier = Modifier
                    .size(58.dp)
                    .clip(RoundedCornerShape(14.dp))
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = app.label,
                color = Color.White,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(18.dp))

            // ปุ่มข้อมูลแอป
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlassCard(cornerRadius = 16.dp, glassOpacity = 0.25f, enableShader = false)
                    .clickable { onAppInfo() }
                    .padding(vertical = 12.dp)
            ) {
                Text(text = "ℹ️ ข้อมูลแอป (App Info)", color = Color.White, fontSize = 14.sp)
            }

            Spacer(modifier = Modifier.height(10.dp))

            // ปุ่มถอนการติดตั้ง
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlassCard(cornerRadius = 16.dp, glassOpacity = 0.25f, enableShader = false)
                    .clickable { onUninstall() }
                    .padding(vertical = 12.dp)
            ) {
                Text(text = "🗑️ ถอนการติดตั้ง", color = Color(0xFFFFB4B4), fontSize = 14.sp)
            }
        }
    }
}

// ==========================================
// 11. ฟังก์ชันระบบ ANDROID LAUNCHER UTILITIES
// ==========================================
suspend fun fetchInstalledApps(context: Context): List<AppInfo> = withContext(Dispatchers.IO) {
    val pm = context.packageManager
    val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
        addCategory(Intent.CATEGORY_LAUNCHER)
    }

    pm.queryIntentActivities(mainIntent, 0)
        .mapNotNull { resolveInfo ->
            val pkg = resolveInfo.activityInfo.packageName
            if (pkg == context.packageName) return@mapNotNull null
            val bitmap = resolveInfo.loadIcon(pm)
                .toBitmap(width = 168, height = 168, config = Bitmap.Config.ARGB_8888)
                .asImageBitmap()
            AppInfo(
                label = resolveInfo.loadLabel(pm).toString(),
                packageName = pkg,
                iconBitmap = bitmap
            )
        }
        .distinctBy { it.packageName }
        .sortedBy { it.label.lowercase(Locale.getDefault()) }
}

fun selectDockApps(allApps: List<AppInfo>): List<AppInfo> {
    if (allApps.size <= 4) return allApps
    val preferredKeywords = listOf("phone", "โทรศัพท์", "dialer", "messages", "ข้อความ", "chrome", "internet", "camera", "กล้อง")
    val matched = allApps.filter { app ->
        preferredKeywords.any { kw ->
            app.label.contains(kw, ignoreCase = true) || app.packageName.contains(kw, ignoreCase = true)
        }
    }.take(4).toMutableList()

    if (matched.size < 4) {
        val remaining = allApps.filterNot { it in matched }.take(4 - matched.size)
        matched.addAll(remaining)
    }
    return matched
}

fun launchApp(context: Context, packageName: String) {
    context.packageManager.getLaunchIntentForPackage(packageName)?.let { intent ->
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}

fun openAppSettings(context: Context, packageName: String) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", packageName, null)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
}

fun uninstallApp(context: Context, packageName: String) {
    val intent = Intent(Intent.ACTION_DELETE).apply {
        data = Uri.fromParts("package", packageName, null)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
}

@SuppressLint("WrongConstant")
fun expandNotificationPanel(context: Context) {
    try {
        val statusBarService = context.getSystemService("statusbar")
        val statusBarManager = Class.forName("android.app.StatusBarManager")
        val expand = statusBarManager.getMethod("expandNotificationsPanel")
        expand.invoke(statusBarService)
    } catch (_: Exception) { }
}

