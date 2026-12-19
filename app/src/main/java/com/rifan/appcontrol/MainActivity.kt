package com.rifan.appcontrol

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val BgDark = Color(0xFF090D0B)
private val CardDark = Color(0xFF111815)
private val CardElevated = Color(0xFF16201C)
private val BorderDark = Color(0xFF1F2D27)
private val Emerald = Color(0xFF3ECF8E)
private val EmeraldDim = Color(0xFF163829)
private val IceBlue = Color(0xFF38BDF8)
private val IceBlueDim = Color(0xFF122C3D)
private val Amber = Color(0xFFF59E0B)
private val AmberDim = Color(0xFF3A2A0E)
private val DangerRed = Color(0xFFEF4444)
private val DangerDim = Color(0xFF3A1818)
private val TextPrimary = Color(0xFFF1F5F3)
private val TextMuted = Color(0xFF8FA399)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Emerald,
                    background = BgDark,
                    surface = CardDark,
                    onBackground = TextPrimary,
                    onSurface = TextPrimary
                )
            ) {
                Surface(modifier = Modifier.fillMaxSize(), color = BgDark) {
                    AppControlScreen()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun AppControlScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val crypto = remember { AdbCrypto(context) }
    val adbClient = remember { AdbClient(crypto) }
    val repo = remember { AppRepository(context, adbClient) }

    var lang by remember { mutableStateOf(repo.getLanguage()) }
    val str = remember(lang) { stringsFor(lang) }

    var isConnected by remember { mutableStateOf(false) }
    var connectedEndpoint by remember { mutableStateOf("") }
    var isConnecting by remember { mutableStateOf(false) }
    var showAdbPanel by remember { mutableStateOf(true) }
    var portInput by remember { mutableStateOf("5555") }
    var discoveredServices by remember { mutableStateOf<List<DiscoveredAdbService>>(emptyList()) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var recycleBin by remember { mutableStateOf<List<DeletedAppRecord>>(repo.getRecycleBin()) }
    var isLoading by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }
    var filterTab by remember { mutableIntStateOf(0) } // 0=All, 1=Active, 2=Frozen, 3=Fav
    var showSystem by remember { mutableStateOf(false) }
    var sortBy by remember { mutableIntStateOf(0) } // 0=Name, 1=Size, 2=Updated

    var multiSelectMode by remember { mutableStateOf(false) }
    var selectedPackages by remember { mutableStateOf<Set<String>>(emptySet()) }
    var activeDetailApp by remember { mutableStateOf<AppEntry?>(null) }

    var pendingUninstallApps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var skippedCriticalCount by remember { mutableIntStateOf(0) }
    var keepDataOnUninstall by remember { mutableStateOf(false) }
    var autoBackupBeforeUninstall by remember { mutableStateOf(true) }
    var batchProgressText by remember { mutableStateOf<String?>(null) }

    var showRecycleBinSheet by remember { mutableStateOf(false) }
    var restorePkgInput by remember { mutableStateOf("") }
    var errorDetailDialog by remember { mutableStateOf<Pair<String, String>?>(null) }

    // Auto-discover Android 11+ Wireless Debugging local ports via mDNS
    DisposableEffect(Unit) {
        val discovery = WirelessAdbDiscovery(context) { found ->
            scope.launch(Dispatchers.Main) {
                if (discoveredServices.none { it.port == found.port && it.host == found.host }) {
                    discoveredServices = (listOf(found) + discoveredServices).distinctBy { it.port }
                }
            }
        }
        discovery.start()
        onDispose {
            discovery.stop()
        }
    }

    // Silent auto-connect to local port 5555 on startup if already active
    LaunchedEffect(Unit) {
        val autoRes = adbClient.connect("127.0.0.1", 5555)
        if (autoRes.isSuccess) {
            isConnected = true
            connectedEndpoint = "127.0.0.1:5555"
            portInput = "5555"
            statusMessage = str.statusAutoConnected5555
            showAdbPanel = false
        }
    }

    val keyPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                val res = try {
                    val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: throw IllegalStateException(str.errEmptyFile)
                    crypto.importPemPrivateKey(text)
                } catch (e: Exception) {
                    Result.failure(e)
                }
                withContext(Dispatchers.Main) {
                    res.onSuccess {
                        Toast.makeText(context, str.toastKeyImported, Toast.LENGTH_LONG).show()
                    }.onFailure { err ->
                        Toast.makeText(context, err.message ?: str.toastKeyImportFail, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    fun reloadApps() {
        scope.launch {
            isLoading = true
            apps = withContext(Dispatchers.IO) { repo.loadApps(includeSystem = showSystem) }
            recycleBin = repo.getRecycleBin()
            activeDetailApp?.let { current ->
                activeDetailApp = apps.find { it.packageName == current.packageName }
            }
            isLoading = false
        }
    }

    LaunchedEffect(showSystem, isConnected) {
        reloadApps()
    }

    val filteredApps = remember(apps, searchQuery, filterTab, sortBy) {
        val filtered = apps.filter { app ->
            val matchQuery = searchQuery.isBlank() ||
                app.label.contains(searchQuery, ignoreCase = true) ||
                app.packageName.contains(searchQuery, ignoreCase = true)
            val matchTab = when (filterTab) {
                1 -> !app.isFrozen
                2 -> app.isFrozen
                3 -> app.isFavorite
                else -> true
            }
            matchQuery && matchTab
        }
        when (sortBy) {
            1 -> filtered.sortedByDescending { it.apkSizeBytes }
            2 -> filtered.sortedByDescending { it.lastUpdateTime }
            else -> filtered.sortedWith(compareByDescending<AppEntry> { it.isFavorite }.thenBy { it.label.lowercase() })
        }
    }

    val disabledCount = remember(apps) { apps.count { it.isFrozen } }

    fun toggleLanguage() {
        val next = if (lang == AppLang.ID) AppLang.EN else AppLang.ID
        lang = next
        repo.setLanguage(next)
    }

    fun copyText(label: String, text: String) {
        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cb.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, str.toastCopied(label), Toast.LENGTH_SHORT).show()
    }

    fun requireAdbOrWarn(): Boolean {
        if (!isConnected) {
            showAdbPanel = true
            Toast.makeText(context, str.toastConnectFirst, Toast.LENGTH_SHORT).show()
            return false
        }
        return true
    }

    fun openDeveloperSettings() {
        val devIntent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        try {
            context.startActivity(devIntent)
        } catch (_: Exception) {
            context.startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    fun requestUninstall(targets: List<AppEntry>) {
        val allowed = targets.filterNot { it.safetyLevel == SafetyLevel.CRITICAL }
        val lockedCount = targets.size - allowed.size
        if (allowed.isEmpty()) {
            Toast.makeText(context, str.toastLockedCannotUninstall, Toast.LENGTH_LONG).show()
            return
        }
        skippedCriticalCount = lockedCount
        pendingUninstallApps = allowed
    }

    fun autoConnectAndEnable5555() {
        if (isConnecting) return
        scope.launch {
            isConnecting = true
            try {
                if (isConnected && connectedEndpoint.endsWith(":5555")) {
                    statusMessage = str.statusAlready5555
                    showAdbPanel = false
                    return@launch
                }

                if (!isConnected) {
                    statusMessage = str.statusTrying5555
                    val direct5555 = adbClient.connect("127.0.0.1", 5555)
                    if (direct5555.isSuccess) {
                        isConnected = true
                        connectedEndpoint = "127.0.0.1:5555"
                        portInput = "5555"
                        statusMessage = str.statusConnectedPort(5555)
                        showAdbPanel = false
                        Toast.makeText(context, str.toastAdbConnected, Toast.LENGTH_SHORT).show()
                        return@launch
                    }

                    val candidates = buildList {
                        addAll(discoveredServices)
                        val manualPort = portInput.toIntOrNull()
                        if (manualPort != null && manualPort in 1..65535 && manualPort != 5555) {
                            if (none { it.port == manualPort }) {
                                add(DiscoveredAdbService("127.0.0.1", manualPort))
                            }
                        }
                    }

                    if (candidates.isEmpty()) {
                        statusMessage = str.statusNoWirelessDetected
                        return@launch
                    }

                    var wirelessConnected = false
                    var lastErr = ""
                    for (svc in candidates) {
                        statusMessage = str.statusConnectingWireless(svc.port)
                        val tryLocal = adbClient.connect("127.0.0.1", svc.port)
                        if (tryLocal.isSuccess) {
                            wirelessConnected = true
                            break
                        }
                        lastErr = tryLocal.exceptionOrNull()?.message ?: ""
                        if (svc.host != "127.0.0.1") {
                            val tryHost = adbClient.connect(svc.host, svc.port)
                            if (tryHost.isSuccess) {
                                wirelessConnected = true
                                break
                            }
                            lastErr = tryHost.exceptionOrNull()?.message ?: lastErr
                        }
                    }

                    if (!wirelessConnected) {
                        isConnected = false
                        statusMessage = lastErr.ifBlank { str.statusWirelessFail }
                        return@launch
                    }
                }

                statusMessage = str.statusEnabling5555
                val tcpRes = adbClient.enableTcpIp(5555)
                if (tcpRes.isFailure) {
                    isConnected = false
                    statusMessage = tcpRes.exceptionOrNull()?.message ?: str.errTcpIpFailed
                    return@launch
                }

                statusMessage = str.statusWaiting5555
                delay(1500)
                var finalOk = false
                var finalErr = ""
                for (attempt in 1..4) {
                    statusMessage = str.statusReconnecting5555(attempt)
                    val conn5555 = adbClient.connect("127.0.0.1", 5555)
                    if (conn5555.isSuccess) {
                        finalOk = true
                        break
                    }
                    finalErr = conn5555.exceptionOrNull()?.message ?: ""
                    delay(900)
                }

                if (finalOk) {
                    isConnected = true
                    connectedEndpoint = "127.0.0.1:5555"
                    portInput = "5555"
                    statusMessage = str.status5555Active
                    showAdbPanel = false
                    Toast.makeText(context, str.toastAuto5555Success, Toast.LENGTH_LONG).show()
                } else {
                    isConnected = false
                    statusMessage = finalErr.ifBlank { str.status5555ReconnectFail }
                }
            } finally {
                isConnecting = false
            }
        }
    }

    fun runBatchAction(targets: List<AppEntry>, actionName: String, action: suspend (AppEntry) -> Result<String>) {
        if (targets.isEmpty()) return
        scope.launch {
            var ok = 0
            var fail = 0
            var lastSuccess = ""
            var lastError = ""
            val errorLines = mutableListOf<String>()
            targets.forEachIndexed { idx, app ->
                batchProgressText = "$actionName (${idx + 1}/${targets.size}): ${app.label}"
                val res = try {
                    withContext(Dispatchers.IO) { action(app) }
                } catch (e: Exception) {
                    Result.failure(e)
                }
                if (res.isSuccess) {
                    ok++
                    lastSuccess = res.getOrNull().orEmpty()
                } else {
                    fail++
                    val msg = res.exceptionOrNull()?.message ?: "Error"
                    lastError = msg
                    errorLines.add("${app.label} (${app.packageName}):\n$msg")
                }
            }
            batchProgressText = null
            multiSelectMode = false
            selectedPackages = emptySet()
            isConnected = adbClient.isConnected
            reloadApps()
            val summary = when {
                fail == 0 && targets.size == 1 && lastSuccess.isNotBlank() -> lastSuccess
                fail == 0 -> str.toastBatchOk(actionName, ok)
                else -> str.toastBatchPartial(actionName, ok, fail, lastError.take(120))
            }
            Toast.makeText(context, summary, Toast.LENGTH_LONG).show()
            if (errorLines.isNotEmpty()) {
                errorDetailDialog = str.errDialogTitle(actionName, fail) to errorLines.joinToString("\n\n")
            }
        }
    }

    Scaffold(
        containerColor = BgDark,
        bottomBar = {
            if (multiSelectMode) {
                val picked = apps.filter { selectedPackages.contains(it.packageName) }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(CardElevated)
                        .border(1.dp, BorderDark)
                        .navigationBarsPadding()
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = str.selectedCount(picked.size),
                            color = Emerald,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = str.selectAll,
                                color = TextPrimary,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(CardDark)
                                    .clickable { selectedPackages = filteredApps.map { it.packageName }.toSet() }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                            Text(
                                text = str.cancel,
                                color = TextMuted,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(CardDark)
                                    .clickable {
                                        multiSelectMode = false
                                        selectedPackages = emptySet()
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        BatchActionButton(
                            label = str.batchDisable,
                            color = IceBlue,
                            bg = IceBlueDim,
                            modifier = Modifier.weight(1f)
                        ) {
                            if (requireAdbOrWarn()) runBatchAction(picked, str.actDisable) { repo.disableApp(it) }
                        }
                        BatchActionButton(
                            label = str.batchEnable,
                            color = Emerald,
                            bg = EmeraldDim,
                            modifier = Modifier.weight(1f)
                        ) {
                            if (requireAdbOrWarn()) runBatchAction(picked, str.actEnable) { repo.enableApp(it) }
                        }
                        BatchActionButton(
                            label = str.batchBackup,
                            color = Amber,
                            bg = AmberDim,
                            modifier = Modifier.weight(1f)
                        ) {
                            runBatchAction(picked, str.actBackup) { ApkBackupManager.backupApp(context, it) }
                        }
                        BatchActionButton(
                            label = str.batchUninstall,
                            color = DangerRed,
                            bg = DangerDim,
                            modifier = Modifier.weight(1f)
                        ) {
                            if (requireAdbOrWarn() && picked.isNotEmpty()) {
                                requestUninstall(picked)
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            // Compact 2-Row Header (Zero Horizontal Squeeze)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "AppControl Free",
                    color = TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    // Dual-Language Toggle Pill (ID / EN)
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(CardDark)
                            .border(1.dp, BorderDark, RoundedCornerShape(8.dp))
                            .clickable { toggleLanguage() }
                            .padding(2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        listOf(AppLang.ID, AppLang.EN).forEach { opt ->
                            val active = lang == opt
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (active) EmeraldDim else Color.Transparent)
                                    .padding(horizontal = 6.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = opt.code,
                                    color = if (active) Emerald else TextMuted,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    // Recycle Bin Button with Live Count Badge
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (recycleBin.isNotEmpty()) AmberDim else CardDark)
                            .border(1.dp, if (recycleBin.isNotEmpty()) Amber.copy(alpha = 0.6f) else BorderDark, RoundedCornerShape(8.dp))
                            .clickable {
                                recycleBin = repo.getRecycleBin()
                                showRecycleBinSheet = true
                            }
                            .padding(horizontal = 7.dp, vertical = 5.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            Icon(
                                Icons.Rounded.RestoreFromTrash,
                                contentDescription = str.recycleBinTitle,
                                tint = if (recycleBin.isNotEmpty()) Amber else TextMuted,
                                modifier = Modifier.size(16.dp)
                            )
                            if (recycleBin.isNotEmpty()) {
                                Text(
                                    text = recycleBin.size.toString(),
                                    color = Amber,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    IconButton(
                        onClick = { reloadApps() },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh", tint = TextMuted, modifier = Modifier.size(19.dp))
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            // Subtitle + ADB Status Pill Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = str.appSubtitle(apps.size, disabledCount),
                    color = TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (isConnected) EmeraldDim else DangerDim)
                        .border(
                            1.dp,
                            if (isConnected) Emerald.copy(alpha = 0.5f) else DangerRed.copy(alpha = 0.5f),
                            RoundedCornerShape(999.dp)
                        )
                        .clickable { showAdbPanel = !showAdbPanel }
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = if (isConnected) "ADB :${connectedEndpoint.substringAfter(":")}" else str.connectAdbPill,
                        color = if (isConnected) Emerald else Color(0xFFFCA5A5),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            // Collapsible ADB Connection Panel
            if (showAdbPanel) {
                Spacer(modifier = Modifier.height(8.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(CardDark)
                        .border(1.dp, BorderDark, RoundedCornerShape(12.dp))
                        .padding(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = str.adbPanelTitle,
                            color = TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Icon(
                            imageVector = Icons.Rounded.ExpandLess,
                            contentDescription = str.close,
                            tint = TextMuted,
                            modifier = Modifier
                                .size(20.dp)
                                .clickable { showAdbPanel = false }
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // Primary 1-Click Auto Connect + Enable TCP 5555 Button
                    Button(
                        onClick = { autoConnectAndEnable5555() },
                        enabled = !isConnecting,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Emerald,
                            contentColor = Color(0xFF04110B)
                        ),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(vertical = 11.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Bolt,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (isConnecting) str.autoConnectingBtn else str.autoConnectBtn,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = portInput,
                            onValueChange = { portInput = it.filter { ch -> ch.isDigit() }.take(5) },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            label = { Text(str.portLabel, fontSize = 11.sp) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            shape = RoundedCornerShape(10.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Emerald,
                                unfocusedBorderColor = BorderDark,
                                focusedContainerColor = BgDark,
                                unfocusedContainerColor = BgDark,
                                focusedTextColor = TextPrimary,
                                unfocusedTextColor = TextPrimary,
                                focusedLabelColor = Emerald,
                                unfocusedLabelColor = TextMuted
                            )
                        )

                        Button(
                            onClick = {
                                if (isConnected) {
                                    scope.launch {
                                        adbClient.disconnect()
                                        isConnected = false
                                        connectedEndpoint = ""
                                        statusMessage = str.statusDisconnected
                                    }
                                } else {
                                    val port = portInput.toIntOrNull()
                                    if (port == null || port !in 1..65535) {
                                        Toast.makeText(context, str.toastInvalidPort, Toast.LENGTH_SHORT).show()
                                    } else {
                                        scope.launch {
                                            isConnecting = true
                                            statusMessage = str.statusConnectingPort(port)
                                            val res = adbClient.connect("127.0.0.1", port)
                                            isConnecting = false
                                            res.onSuccess {
                                                isConnected = true
                                                connectedEndpoint = "127.0.0.1:$port"
                                                statusMessage = str.statusConnectedPort(port)
                                                showAdbPanel = false
                                                Toast.makeText(context, str.toastAdbConnected, Toast.LENGTH_SHORT).show()
                                            }.onFailure { err ->
                                                isConnected = false
                                                statusMessage = err.message
                                            }
                                        }
                                    }
                                }
                            },
                            enabled = !isConnecting,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isConnected) DangerRed else Emerald,
                                contentColor = Color(0xFF04110B)
                            ),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
                        ) {
                            Text(
                                text = when {
                                    isConnecting -> "..."
                                    isConnected -> str.disconnectBtn
                                    else -> str.connectBtn
                                },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val quickPorts = (discoveredServices.map { it.port } + 5555).distinct().take(4)
                        Text("Port:", color = TextMuted, fontSize = 11.sp)
                        quickPorts.forEach { p ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (portInput == p.toString()) EmeraldDim else BgDark)
                                    .border(
                                        1.dp,
                                        if (portInput == p.toString()) Emerald else BorderDark,
                                        RoundedCornerShape(6.dp)
                                    )
                                    .clickable { portInput = p.toString() }
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = if (p == 5555) "5555 (TCP)" else "$p (Auto)",
                                    color = if (portInput == p.toString()) Emerald else TextMuted,
                                    fontSize = 10.sp
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(BgDark)
                                .border(1.dp, BorderDark, RoundedCornerShape(8.dp))
                                .clickable { keyPickerLauncher.launch(arrayOf("*/*")) }
                                .padding(horizontal = 8.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(str.importKeyBtn, color = Emerald, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(BgDark)
                                .border(1.dp, BorderDark, RoundedCornerShape(8.dp))
                                .clickable { openDeveloperSettings() }
                                .padding(horizontal = 8.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(str.openDevOptionsBtn, color = IceBlue, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    val sm = statusMessage
                    if (!sm.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = sm,
                            color = if (isConnected) Emerald else Amber,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )
                    } else {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = str.adbTips,
                            color = TextMuted,
                            fontSize = 10.sp,
                            lineHeight = 14.sp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Search Bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text(str.searchPlaceholder, color = TextMuted, fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = TextMuted) },
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }, modifier = Modifier.size(34.dp)) {
                                Icon(Icons.Rounded.Close, contentDescription = "Clear", tint = TextMuted, modifier = Modifier.size(18.dp))
                            }
                        }
                        IconButton(
                            onClick = {
                                multiSelectMode = !multiSelectMode
                                if (!multiSelectMode) selectedPackages = emptySet()
                            },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Checklist,
                                contentDescription = "Select Multiple",
                                tint = if (multiSelectMode) Emerald else TextMuted,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                },
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Emerald,
                    unfocusedBorderColor = BorderDark,
                    focusedContainerColor = CardDark,
                    unfocusedContainerColor = CardDark,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary
                )
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Filter Tabs + Sort + System Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf(str.tabAll, str.tabActive, str.tabFrozen, str.tabFav).forEachIndexed { idx, label ->
                        val selected = filterTab == idx
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) EmeraldDim else CardDark)
                                .border(1.dp, if (selected) Emerald else BorderDark, RoundedCornerShape(8.dp))
                                .clickable { filterTab = idx }
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = label,
                                color = if (selected) Emerald else TextMuted,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val sortLabel = when (sortBy) {
                        1 -> str.sortSize
                        2 -> str.sortUpdated
                        else -> str.sortName
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(CardDark)
                            .border(1.dp, BorderDark, RoundedCornerShape(8.dp))
                            .clickable { sortBy = (sortBy + 1) % 3 }
                            .padding(horizontal = 7.dp, vertical = 5.dp)
                    ) {
                        Text(sortLabel, color = TextMuted, fontSize = 11.sp)
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (showSystem) AmberDim else CardDark)
                            .border(1.dp, if (showSystem) Amber else BorderDark, RoundedCornerShape(8.dp))
                            .clickable { showSystem = !showSystem }
                            .padding(horizontal = 7.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = str.systemChip,
                            color = if (showSystem) Amber else TextMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // App List
            if (isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Emerald)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    items(filteredApps, key = { it.packageName }) { app ->
                        val isSelected = selectedPackages.contains(app.packageName)
                        AppListCard(
                            app = app,
                            str = str,
                            multiSelectMode = multiSelectMode,
                            isSelected = isSelected,
                            onClick = {
                                if (multiSelectMode) {
                                    selectedPackages = if (isSelected) {
                                        selectedPackages - app.packageName
                                    } else {
                                        selectedPackages + app.packageName
                                    }
                                } else {
                                    activeDetailApp = app
                                }
                            },
                            onLongClick = {
                                if (!multiSelectMode) {
                                    multiSelectMode = true
                                    selectedPackages = setOf(app.packageName)
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    // Bottom Detail & Action Sheet
    activeDetailApp?.let { app ->
        val isLocked = app.safetyLevel == SafetyLevel.CRITICAL
        ModalBottomSheet(
            onDismissRequest = { activeDetailApp = null },
            containerColor = CardDark,
            dragHandle = { BottomSheetDefaults.DragHandle(color = BorderDark) }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 28.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val bmp = remember(app.packageName) { app.icon?.toBitmapSafe() }
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = app.label,
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(10.dp))
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = app.label,
                            color = TextPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = app.packageName,
                            color = TextMuted,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable { copyText("Package", app.packageName) }
                        )
                    }
                    IconButton(onClick = {
                        try {
                            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = Uri.parse("package:${app.packageName}")
                            }
                            context.startActivity(intent)
                        } catch (_: Exception) {
                        }
                    }) {
                        Icon(Icons.Rounded.Info, contentDescription = "App Info", tint = Emerald)
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Status + Safety Badges
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MetaBadge(
                        text = if (app.isSystem) str.badgeSystem else str.badgeUser,
                        color = if (app.isSystem) Amber else TextMuted,
                        bg = if (app.isSystem) AmberDim else BgDark
                    )
                    val stateLabel = when {
                        !app.isEnabled -> str.badgeDisabled
                        app.isSuspended -> str.badgeSuspended
                        app.isDeepStandby -> str.badgeStandby
                        else -> str.badgeEnabled
                    }
                    MetaBadge(
                        text = stateLabel,
                        color = if (!app.isFrozen) Emerald else IceBlue,
                        bg = if (!app.isFrozen) EmeraldDim else IceBlueDim
                    )
                    when (app.safetyLevel) {
                        SafetyLevel.CRITICAL -> MetaBadge(str.badgeCriticalLock, DangerRed, DangerDim)
                        SafetyLevel.SAFE -> MetaBadge(str.safeTag, Emerald, EmeraldDim)
                        SafetyLevel.CAUTION -> MetaBadge(str.cautionTag, Amber, AmberDim)
                        SafetyLevel.USER -> Unit
                    }
                    if (app.isNetworkBlocked) {
                        MetaBadge(str.badgeNetBlocked, DangerRed, DangerDim)
                    }
                    if (app.isSplitApk) {
                        MetaBadge(str.badgeSplitApk, TextMuted, BgDark)
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(BgDark)
                        .border(1.dp, BorderDark, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("v${app.versionName} (${app.versionCode})", color = TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        Text(app.formattedUpdatedDate(str.updatedPrefix), color = TextMuted, fontSize = 11.sp)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(app.formattedSize(), color = Emerald, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Text("uid: ${app.uid}", color = TextMuted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    QuickIconButton(
                        icon = if (app.isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                        label = str.quickFavorite,
                        tint = if (app.isFavorite) Amber else TextPrimary,
                        modifier = Modifier.weight(1f)
                    ) {
                        val fav = repo.toggleFavorite(app.packageName)
                        apps = apps.map { if (it.packageName == app.packageName) it.copy(isFavorite = fav) else it }
                        activeDetailApp = app.copy(isFavorite = fav)
                    }
                    QuickIconButton(
                        icon = Icons.Rounded.ContentCopy,
                        label = str.quickCopyPkg,
                        tint = TextPrimary,
                        modifier = Modifier.weight(1f)
                    ) {
                        copyText("Package", app.packageName)
                    }
                    QuickIconButton(
                        icon = Icons.Rounded.PlayArrow,
                        label = str.quickLaunch,
                        tint = Emerald,
                        modifier = Modifier.weight(1f)
                    ) {
                        val launchIntent = context.packageManager.getLaunchIntentForPackage(app.packageName)
                        if (launchIntent != null) {
                            activeDetailApp = null
                            context.startActivity(launchIntent)
                        } else {
                            Toast.makeText(context, str.toastNoLauncher, Toast.LENGTH_SHORT).show()
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = BorderDark)
                Spacer(modifier = Modifier.height(6.dp))

                SheetActionRow(
                    icon = Icons.Rounded.Checklist,
                    label = str.actionSelectMultiple,
                    tint = Emerald
                ) {
                    activeDetailApp = null
                    multiSelectMode = true
                    selectedPackages = setOf(app.packageName)
                }

                SheetActionRow(
                    icon = Icons.Rounded.CheckCircleOutline,
                    label = str.actionEnable,
                    tint = Emerald,
                    enabled = app.isFrozen
                ) {
                    if (requireAdbOrWarn()) {
                        activeDetailApp = null
                        runBatchAction(listOf(app), str.actEnable) { repo.enableApp(it) }
                    }
                }

                SheetActionRow(
                    icon = Icons.Rounded.AcUnit,
                    label = str.actionDisable,
                    tint = IceBlue,
                    enabled = !app.isHiddenFrozen && app.isEnabled
                ) {
                    if (requireAdbOrWarn()) {
                        activeDetailApp = null
                        runBatchAction(listOf(app), str.actDisable) { repo.disableApp(it) }
                    }
                }

                SheetActionRow(
                    icon = if (isLocked) Icons.Rounded.Lock else Icons.Rounded.DeleteOutline,
                    label = if (isLocked) str.actionUninstallLocked else str.actionUninstall,
                    tint = if (isLocked) TextMuted else DangerRed,
                    enabled = !isLocked && !app.isHiddenFrozen
                ) {
                    if (isLocked) {
                        Toast.makeText(context, str.toastLockedCannotUninstall, Toast.LENGTH_LONG).show()
                    } else if (requireAdbOrWarn()) {
                        activeDetailApp = null
                        requestUninstall(listOf(app))
                    }
                }

                SheetActionRow(
                    icon = Icons.Rounded.WifiOff,
                    label = if (app.isNetworkBlocked) str.actionUnblockNet else str.actionBlockNet,
                    tint = Amber,
                    enabled = !app.isHiddenFrozen
                ) {
                    if (requireAdbOrWarn()) {
                        val targetBlock = !app.isNetworkBlocked
                        activeDetailApp = null
                        runBatchAction(listOf(app), if (targetBlock) str.actBlockNet else str.actUnblockNet) {
                            repo.setNetworkBlocked(it.packageName, it.uid, targetBlock)
                        }
                    }
                }

                SheetActionRow(
                    icon = Icons.Rounded.Download,
                    label = if (app.isSplitApk) str.actionSaveSplitApk else str.actionSaveApk,
                    tint = Emerald
                ) {
                    activeDetailApp = null
                    runBatchAction(listOf(app), str.actBackup) { ApkBackupManager.backupApp(context, it) }
                }

                SheetActionRow(
                    icon = Icons.Rounded.StopCircle,
                    label = str.actionForceStop,
                    tint = TextMuted
                ) {
                    if (requireAdbOrWarn()) {
                        activeDetailApp = null
                        runBatchAction(listOf(app), str.actForceStop) { repo.forceStop(it.packageName) }
                    }
                }
            }
        }
    }

    // Safe Uninstall Confirmation Dialog (Anti-Bootloop + Keep Data -k + Auto Backup)
    if (pendingUninstallApps.isNotEmpty()) {
        val hasCautionSystem = pendingUninstallApps.any { it.safetyLevel == SafetyLevel.CAUTION }
        AlertDialog(
            onDismissRequest = { pendingUninstallApps = emptyList() },
            containerColor = CardDark,
            title = {
                Text(
                    text = str.uninstallTitle(pendingUninstallApps.size),
                    color = TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column {
                    Text(
                        text = pendingUninstallApps.take(6).joinToString("\n") { "• ${it.label} (${it.packageName})" } +
                            if (pendingUninstallApps.size > 6) "\n${str.uninstallMore(pendingUninstallApps.size - 6)}" else "",
                        color = TextMuted,
                        fontSize = 12.sp
                    )
                    if (skippedCriticalCount > 0) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = str.uninstallLockedSkipped(skippedCriticalCount),
                            color = Emerald,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    if (hasCautionSystem) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = str.uninstallSystemWarning,
                            color = Amber,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { autoBackupBeforeUninstall = !autoBackupBeforeUninstall }
                    ) {
                        Checkbox(
                            checked = autoBackupBeforeUninstall,
                            onCheckedChange = { autoBackupBeforeUninstall = it },
                            colors = CheckboxDefaults.colors(checkedColor = Emerald, uncheckedColor = TextMuted),
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(str.autoBackupBeforeUninstallLabel, color = TextPrimary, fontSize = 12.sp)
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { keepDataOnUninstall = !keepDataOnUninstall }
                    ) {
                        Checkbox(
                            checked = keepDataOnUninstall,
                            onCheckedChange = { keepDataOnUninstall = it },
                            colors = CheckboxDefaults.colors(checkedColor = IceBlue, uncheckedColor = TextMuted),
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(str.keepAppDataLabel, color = TextPrimary, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val targets = pendingUninstallApps
                        val doBackup = autoBackupBeforeUninstall
                        val doKeepData = keepDataOnUninstall
                        pendingUninstallApps = emptyList()
                        runBatchAction(targets, str.actUninstall) { target ->
                            if (doBackup) {
                                ApkBackupManager.backupApp(context, target)
                            }
                            repo.uninstallApp(target, keepData = doKeepData)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = DangerRed)
                ) {
                    Text(str.confirmUninstallBtn, color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingUninstallApps = emptyList() }) {
                    Text(str.cancel, color = TextMuted)
                }
            }
        )
    }

    // Recycle Bin & 1-Click Restore Sheet
    if (showRecycleBinSheet) {
        ModalBottomSheet(
            onDismissRequest = { showRecycleBinSheet = false },
            containerColor = CardDark,
            dragHandle = { BottomSheetDefaults.DragHandle(color = BorderDark) }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 28.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = str.recycleBinTitle,
                        color = TextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (recycleBin.isNotEmpty()) {
                        Text(
                            text = str.clearHistoryBtn,
                            color = DangerRed,
                            fontSize = 11.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(DangerDim)
                                .clickable {
                                    repo.clearRecycleBin()
                                    recycleBin = emptyList()
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))
                Text(str.recycleBinSubtitle, color = TextMuted, fontSize = 11.sp)
                Spacer(modifier = Modifier.height(10.dp))

                // Manual restore input row
                Text(str.manualRestoreLabel, color = TextMuted, fontSize = 11.sp)
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = restorePkgInput,
                        onValueChange = { restorePkgInput = it.trim() },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        placeholder = { Text(str.manualRestorePlaceholder, fontSize = 12.sp, color = TextMuted) },
                        shape = RoundedCornerShape(10.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Emerald,
                            unfocusedBorderColor = BorderDark,
                            focusedContainerColor = BgDark,
                            unfocusedContainerColor = BgDark,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                    Button(
                        onClick = {
                            val pkg = restorePkgInput.trim()
                            if (pkg.isNotEmpty() && requireAdbOrWarn()) {
                                scope.launch {
                                    batchProgressText = str.restoringProgress(pkg)
                                    val res = repo.reinstallExisting(pkg)
                                    batchProgressText = null
                                    restorePkgInput = ""
                                    reloadApps()
                                    Toast.makeText(
                                        context,
                                        res.getOrElse { it.message ?: str.errRestoreFailed },
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Emerald, contentColor = Color(0xFF04110B)),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(str.restoreBtn, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = BorderDark)
                Spacer(modifier = Modifier.height(10.dp))

                if (recycleBin.isEmpty()) {
                    Text(
                        text = str.recycleBinEmpty,
                        color = TextMuted,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        items(recycleBin, key = { it.packageName }) { rec ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(BgDark)
                                    .border(1.dp, BorderDark, RoundedCornerShape(10.dp))
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                        Text(
                                            text = rec.label.ifBlank { rec.packageName },
                                            color = TextPrimary,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        MetaBadge(
                                            text = if (rec.isSystem) str.badgeSystem else str.badgeUser,
                                            color = if (rec.isSystem) Amber else TextMuted,
                                            bg = if (rec.isSystem) AmberDim else CardDark
                                        )
                                    }
                                    Text(
                                        text = "${rec.packageName} • ${rec.formattedDate()}",
                                        color = TextMuted,
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(EmeraldDim)
                                        .border(1.dp, Emerald.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                                        .clickable {
                                            if (!rec.isSystem) {
                                                Toast.makeText(context, str.toastUserAppRestoreHint, Toast.LENGTH_LONG).show()
                                            } else if (requireAdbOrWarn()) {
                                                scope.launch {
                                                    batchProgressText = str.restoringProgress(rec.label)
                                                    val res = repo.reinstallExisting(rec.packageName)
                                                    batchProgressText = null
                                                    reloadApps()
                                                    Toast.makeText(
                                                        context,
                                                        res.getOrElse { it.message ?: str.errRestoreFailed },
                                                        Toast.LENGTH_LONG
                                                    ).show()
                                                }
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text(str.restoreBtn, color = Emerald, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Full Error Detail Dialog (prevents truncated Toast & makes ADB errors copyable)
    errorDetailDialog?.let { (title, body) ->
        AlertDialog(
            onDismissRequest = { errorDetailDialog = null },
            containerColor = CardDark,
            title = {
                Text(title, color = Amber, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            },
            text = {
                Text(
                    text = body,
                    color = TextPrimary,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .heightIn(max = 280.dp)
                        .verticalScroll(rememberScrollState())
                )
            },
            confirmButton = {
                TextButton(onClick = { errorDetailDialog = null }) {
                    Text(str.close, color = Emerald, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    copyText("Error", body)
                    errorDetailDialog = null
                }) {
                    Text(str.copyLogBtn, color = TextMuted)
                }
            }
        )
    }

    // Batch Progress Overlay Dialog
    batchProgressText?.let { text ->
        AlertDialog(
            onDismissRequest = {},
            containerColor = CardDark,
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(color = Emerald, modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
                    Spacer(modifier = Modifier.width(14.dp))
                    Text(text, color = TextPrimary, fontSize = 13.sp)
                }
            },
            confirmButton = {}
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppListCard(
    app: AppEntry,
    str: AppStrings,
    multiSelectMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val edgeColor = when {
        app.safetyLevel == SafetyLevel.CRITICAL -> DangerRed
        app.isFrozen -> IceBlue
        app.isSystem -> Amber
        else -> Emerald
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(12.dp))
            .background(if (isSelected) EmeraldDim.copy(alpha = 0.55f) else CardDark)
            .border(
                1.dp,
                if (isSelected) Emerald else BorderDark,
                RoundedCornerShape(12.dp)
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (multiSelectMode) {
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = { onClick() },
                    colors = CheckboxDefaults.colors(checkedColor = Emerald, uncheckedColor = TextMuted),
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
            }

            val bmp = remember(app.packageName) { app.icon?.toBitmapSafe() }
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = app.label,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(BorderDark),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Android, contentDescription = null, tint = TextMuted)
                }
            }

            Spacer(modifier = Modifier.width(10.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = app.label,
                        color = if (!app.isFrozen) TextPrimary else IceBlue,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (app.safetyLevel == SafetyLevel.CRITICAL) {
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(Icons.Rounded.Lock, contentDescription = null, tint = DangerRed, modifier = Modifier.size(13.dp))
                    }
                    if (app.isFavorite) {
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(Icons.Rounded.Star, contentDescription = null, tint = Amber, modifier = Modifier.size(14.dp))
                    }
                    if (app.isNetworkBlocked) {
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(Icons.Rounded.WifiOff, contentDescription = null, tint = DangerRed, modifier = Modifier.size(13.dp))
                    }
                }
                Text(
                    text = app.packageName,
                    color = TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.width(6.dp))

            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = app.formattedSize(),
                    color = TextMuted,
                    fontSize = 10.sp
                )
                when {
                    !app.isEnabled -> Text(str.frozenTag, color = IceBlue, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    app.isSuspended -> Text(str.suspendTag, color = IceBlue, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    app.isDeepStandby -> Text(str.standbyTag, color = IceBlue, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    app.safetyLevel == SafetyLevel.CRITICAL -> Text(str.lockedTag, color = DangerRed, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    app.safetyLevel == SafetyLevel.SAFE -> Text(str.safeTag, color = Emerald, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Right-edge status indicator bar
        Box(
            modifier = Modifier
                .width(5.dp)
                .fillMaxHeight()
                .background(edgeColor)
        )
    }
}

@Composable
private fun MetaBadge(text: String, color: Color, bg: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(text = text, color = color, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun QuickIconButton(
    icon: ImageVector,
    label: String,
    tint: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(BgDark)
            .border(1.dp, BorderDark, RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(modifier = Modifier.height(3.dp))
        Text(label, color = TextMuted, fontSize = 11.sp)
    }
}

@Composable
private fun SheetActionRow(
    icon: ImageVector,
    label: String,
    tint: Color,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 8.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (enabled) tint else TextMuted.copy(alpha = 0.35f),
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = label,
            color = if (enabled) TextPrimary else TextMuted.copy(alpha = 0.35f),
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun BatchActionButton(
    label: String,
    color: Color,
    bg: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
            .clickable { onClick() }
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text = label, color = color, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

private fun Drawable.toBitmapSafe(): Bitmap {
    if (this is BitmapDrawable && bitmap != null) return bitmap
    val w = if (intrinsicWidth > 0) intrinsicWidth else 96
    val h = if (intrinsicHeight > 0) intrinsicHeight else 96
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    setBounds(0, 0, canvas.width, canvas.height)
    draw(canvas)
    return bmp
}
