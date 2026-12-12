package com.antbox.sandbox

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.antbox.sandbox.admin.SandboxAppItem
import com.antbox.sandbox.admin.SandboxManager
import com.antbox.sandbox.logs.AntLogEntry
import com.antbox.sandbox.logs.AntLogStore
import com.antbox.sandbox.logs.LogCategory
import com.antbox.sandbox.vpn.AntVpnService
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AntLogStore.add(
            LogCategory.SYSTEM,
            "AntBox",
            "Оболочка запущена (лёгкий режим без эмуляции ядра)"
        )
        setContent {
            AntBoxTheme {
                AntBoxRootScreen()
            }
        }
    }
}

@Composable
fun AntBoxTheme(content: @Composable () -> Unit) {
    val colorScheme = darkColorScheme(
        primary = Color(0xFF00E676),
        onPrimary = Color(0xFF071A0E),
        secondary = Color(0xFF40C4FF),
        background = Color(0xFF0E1318),
        surface = Color(0xFF171E26),
        surfaceVariant = Color(0xFF202A35),
        onBackground = Color(0xFFE9EFF5),
        onSurface = Color(0xFFE9EFF5),
        error = Color(0xFFFF5252)
    )
    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}

enum class MainTab(val title: String) {
    ENVIRONMENT("Среда"),
    ANT_LOGS("Муравей"),
    SHIELD("Защита")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AntBoxRootScreen() {
    val context = LocalContext.current
    var currentTab by remember { mutableStateOf(MainTab.ANT_LOGS) }
    var isProfileOwner by remember { mutableStateOf(SandboxManager.isProfileOwner(context)) }
    var hasWorkProfile by remember { mutableStateOf(SandboxManager.hasWorkProfile(context)) }
    var memInfo by remember { mutableStateOf(SandboxManager.getMemoryInfo(context)) }
    var apps by remember { mutableStateOf(SandboxManager.listInstalledApps(context)) }

    val vpnLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            context.startForegroundService(Intent(context, AntVpnService::class.java))
        } else {
            AntLogStore.add(LogCategory.SYSTEM, "Муравей", "Пользователь отменил запуск VPN-монитора", true)
        }
    }

    val provisionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        isProfileOwner = SandboxManager.isProfileOwner(context)
        hasWorkProfile = SandboxManager.hasWorkProfile(context)
        apps = SandboxManager.listInstalledApps(context)
    }

    LaunchedEffect(Unit) {
        var lastPoll = System.currentTimeMillis() - 60_000L
        while (true) {
            lastPoll = SandboxManager.pollRecentUsageEvents(context, lastPoll)
            memInfo = SandboxManager.getMemoryInfo(context)
            delay(4000)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("🐜 AntBox", fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(10.dp))
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = "${memInfo.appRamMb} МБ ОЗУ",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                NavigationBarItem(
                    selected = currentTab == MainTab.ENVIRONMENT,
                    onClick = { currentTab = MainTab.ENVIRONMENT },
                    icon = { Icon(Icons.Default.Widgets, contentDescription = null) },
                    label = { Text(MainTab.ENVIRONMENT.title) }
                )
                NavigationBarItem(
                    selected = currentTab == MainTab.ANT_LOGS,
                    onClick = { currentTab = MainTab.ANT_LOGS },
                    icon = { Icon(Icons.Default.BugReport, contentDescription = null) },
                    label = { Text(MainTab.ANT_LOGS.title) }
                )
                NavigationBarItem(
                    selected = currentTab == MainTab.SHIELD,
                    onClick = { currentTab = MainTab.SHIELD },
                    icon = { Icon(Icons.Default.Shield, contentDescription = null) },
                    label = { Text(MainTab.SHIELD.title) }
                )
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(MaterialTheme.colorScheme.background)
        ) {
            when (currentTab) {
                MainTab.ENVIRONMENT -> EnvironmentTab(
                    isProfileOwner = isProfileOwner,
                    hasWorkProfile = hasWorkProfile,
                    apps = apps,
                    freeRamMb = memInfo.freeSystemRamMb,
                    totalRamMb = memInfo.totalSystemRamMb,
                    onCreateEnvironment = {
                        try {
                            provisionLauncher.launch(SandboxManager.createWorkProfileIntent(context))
                        } catch (e: Exception) {
                            Toast.makeText(
                                context,
                                "Профиль уже существует или ограничен прошивкой: ${e.message}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    },
                    onRefreshApps = { apps = SandboxManager.listInstalledApps(context) },
                    onToggleFreeze = { app ->
                        SandboxManager.setAppFrozen(context, app.packageName, !app.isFrozen)
                        apps = SandboxManager.listInstalledApps(context)
                    },
                    onLaunchApp = { app ->
                        if (!SandboxManager.launchApp(context, app.packageName)) {
                            Toast.makeText(context, "Приложение заморожено или без ярлыка", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onFreezeAllWatched = {
                        val count = SandboxManager.freezeAllWatchedApps(context)
                        apps = SandboxManager.listInstalledApps(context)
                        Toast.makeText(context, "Заморожено приложений: $count", Toast.LENGTH_SHORT).show()
                    }
                )

                MainTab.ANT_LOGS -> AntLogsTab(
                    onToggleVpn = { currentlyActive ->
                        if (currentlyActive) {
                            val stopIntent = Intent(context, AntVpnService::class.java).apply {
                                action = AntVpnService.ACTION_STOP
                            }
                            context.startService(stopIntent)
                        } else {
                            val prepare = VpnService.prepare(context)
                            if (prepare != null) {
                                vpnLauncher.launch(prepare)
                            } else {
                                context.startForegroundService(Intent(context, AntVpnService::class.java))
                            }
                        }
                    },
                    onOpenUsageAccess = {
                        context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                    }
                )

                MainTab.SHIELD -> ShieldTab(
                    isProfileOwner = isProfileOwner,
                    onApplyHardening = {
                        val ok = SandboxManager.applyPrivacyHardening(context)
                        Toast.makeText(
                            context,
                            if (ok) "Изоляция контактов и файлов применена" else "Откройте AntBox внутри Рабочего профиля",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                )
            }
        }
    }
}

@Composable
fun AntLogsTab(
    onToggleVpn: (Boolean) -> Unit,
    onOpenUsageAccess: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val logs by AntLogStore.logs.collectAsState()
    val isPaused by AntLogStore.isPaused.collectAsState()
    val vpnActive by AntVpnService.isActive.collectAsState()
    var selectedCategory by remember { mutableStateOf<LogCategory?>(null) }

    val filtered = remember(logs, selectedCategory) {
        if (selectedCategory == null) logs else logs.filter { it.category == selectedCategory }
    }

    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Муравей — Логи среды", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text(
                            if (vpnActive) "Мониторинг сети активен" else "Включите монитор, чтобы видеть куда стучатся приложения",
                            fontSize = 12.sp,
                            color = Color(0xFF9AA7B4)
                        )
                    }
                    Button(
                        onClick = { onToggleVpn(vpnActive) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (vpnActive) Color(0xFFFF5252) else MaterialTheme.colorScheme.primary
                        )
                    ) {
                        Text(if (vpnActive) "Стоп" else "Старт")
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { AntLogStore.togglePause() }) {
                        Text(if (isPaused) "Возобновить" else "Пауза", fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = { AntLogStore.clear() }) {
                        Text("Очистить", fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = {
                        clipboard.setText(AnnotatedString(AntLogStore.exportAsText()))
                        Toast.makeText(context, "Логи скопированы", Toast.LENGTH_SHORT).show()
                    }) {
                        Text("Экспорт", fontSize = 12.sp)
                    }
                }
                TextButton(onClick = onOpenUsageAccess, contentPadding = PaddingValues(0.dp)) {
                    Text("Выдать доступ к статистике запусков приложений →", fontSize = 12.sp)
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                FilterChip(
                    selected = selectedCategory == null,
                    onClick = { selectedCategory = null },
                    label = { Text("Все (${logs.size})") }
                )
            }
            items(LogCategory.values()) { cat ->
                FilterChip(
                    selected = selectedCategory == cat,
                    onClick = { selectedCategory = cat },
                    label = { Text(cat.label) }
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Пока нет событий. Нажмите «Старт» выше.", color = Color(0xFF8B98A5))
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(filtered, key = { it.id }) { entry ->
                    LogRow(entry)
                }
            }
        }
    }
}

@Composable
fun LogRow(entry: AntLogEntry) {
    val badgeColor = when {
        entry.isSuspicious -> Color(0xFFFF5252)
        entry.category == LogCategory.NETWORK -> Color(0xFF40C4FF)
        entry.category == LogCategory.APP -> Color(0xFF00E676)
        else -> Color(0xFFB0BEC5)
    }
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 5.dp)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(badgeColor)
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = entry.actor,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = entry.timestamp,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = Color(0xFF8B98A5)
                    )
                }
                Text(
                    text = entry.message,
                    fontSize = 12.sp,
                    color = if (entry.isSuspicious) Color(0xFFFF8A80) else Color(0xFFD6E0EA)
                )
            }
        }
    }
}

@Composable
fun EnvironmentTab(
    isProfileOwner: Boolean,
    hasWorkProfile: Boolean,
    apps: List<SandboxAppItem>,
    freeRamMb: Long,
    totalRamMb: Long,
    onCreateEnvironment: () -> Unit,
    onRefreshApps: () -> Unit,
    onToggleFreeze: (SandboxAppItem) -> Unit,
    onLaunchApp: (SandboxAppItem) -> Unit,
    onFreezeAllWatched: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text(
                    text = when {
                        isProfileOwner -> "Изолированная среда активна (Внутри профиля)"
                        hasWorkProfile -> "Рабочий профиль найден на устройстве"
                        else -> "Среда ещё не создана"
                    },
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = if (isProfileOwner) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Нативный профиль Android не запускает второе ядро ОС — экономия ~2-3 ГБ ОЗУ. Свободно ОЗУ: $freeRamMb / $totalRamMb МБ.",
                    fontSize = 12.sp,
                    color = Color(0xFF9AA7B4)
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!isProfileOwner) {
                        Button(onClick = onCreateEnvironment) {
                            Text("Создать среду")
                        }
                    } else {
                        Button(onClick = onFreezeAllWatched) {
                            Text("Заморозить MAX/VK")
                        }
                    }
                    OutlinedButton(onClick = onRefreshApps) {
                        Text("Обновить")
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Text(
            "Приложения (${apps.size})",
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
            modifier = Modifier.padding(bottom = 6.dp)
        )

        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(apps, key = { it.packageName }) { app ->
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    app.label,
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (app.isRussianOrMessenger) {
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        "Изоляция",
                                        fontSize = 10.sp,
                                        color = Color(0xFFFFCA28)
                                    )
                                }
                            }
                            Text(
                                app.packageName,
                                fontSize = 11.sp,
                                color = Color(0xFF8B98A5),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (!app.isFrozen) {
                            IconButton(onClick = { onLaunchApp(app) }) {
                                Icon(Icons.Default.PlayArrow, contentDescription = "Открыть")
                            }
                        }
                        TextButton(onClick = { onToggleFreeze(app) }) {
                            Text(
                                if (app.isFrozen) "Разморозить" else "Заморозить",
                                fontSize = 12.sp,
                                color = if (app.isFrozen) MaterialTheme.colorScheme.primary else Color(0xFF40C4FF)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ShieldTab(
    isProfileOwner: Boolean,
    onApplyHardening: () -> Unit
) {
    val blockTrackers by AntVpnService.blockTrackers.collectAsState()

    Column(
        modifier = Modifier.fillMaxSize().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Блокировка трекеров и телеметрии", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text(
                        "Отсекает AppMetrica, MyTracker, статистику VK/Mail.ru и рекламные домены на уровне DNS.",
                        fontSize = 12.sp,
                        color = Color(0xFF9AA7B4)
                    )
                }
                Switch(
                    checked = blockTrackers,
                    onCheckedChange = { AntVpnService.setBlockTrackers(it) }
                )
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text("Изоляция от слежки (MAX и другие приложения)", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Spacer(Modifier.height(6.dp))
                Text(
                    "В изолированном профиле у приложений нет доступа к вашей основной адресной книге, фотографиям, SMS и списку личных приложений. Чтобы закрыть доступ полностью:",
                    fontSize = 12.sp,
                    color = Color(0xFF9AA7B4)
                )
                Spacer(Modifier.height(8.dp))
                Text("1. Установите нужные российские приложения только внутри Рабочего профиля.", fontSize = 12.sp)
                Text("2. Замораживайте их в один тап после использования — они не смогут висеть в фоне.", fontSize = 12.sp)
                Text("3. Включите «Муравей» для контроля DNS-запросов.", fontSize = 12.sp)
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = onApplyHardening,
                    enabled = isProfileOwner
                ) {
                    Text(if (isProfileOwner) "Применить жёсткую изоляцию" else "Откройте AntBox в Рабочем профиле")
                }
            }
        }
    }
}
