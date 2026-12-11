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

    var isConnected by remember { mutableStateOf(false) }
    var connectedEndpoint by remember { mutableStateOf("") }
    var isConnecting by remember { mutableStateOf(false) }
    var showAdbPanel by remember { mutableStateOf(true) }
    var portInput by remember { mutableStateOf("5555") }
    var discoveredPorts by remember { mutableStateOf<List<Int>>(emptyList()) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }
    var filterTab by remember { mutableIntStateOf(0) } // 0=Semua, 1=Aktif, 2=Beku, 3=Favorit
    var showSystem by remember { mutableStateOf(false) }
    var sortBy by remember { mutableIntStateOf(0) } // 0=Nama, 1=Ukuran, 2=Update

    var multiSelectMode by remember { mutableStateOf(false) }
    var selectedPackages by remember { mutableStateOf<Set<String>>(emptySet()) }
    var activeDetailApp by remember { mutableStateOf<AppEntry?>(null) }

    var pendingUninstallApps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var batchProgressText by remember { mutableStateOf<String?>(null) }
    var showRestoreDialog by remember { mutableStateOf(false) }
    var restorePkgInput by remember { mutableStateOf("") }

    // Auto-discover Android 11+ Wireless Debugging local ports via mDNS
    DisposableEffect(Unit) {
        val discovery = WirelessAdbDiscovery(context) { foundPort ->
            scope.launch(Dispatchers.Main) {
                if (!discoveredPorts.contains(foundPort)) {
                    discoveredPorts = (listOf(foundPort) + discoveredPorts).distinct()
                    if (portInput == "5555" && !isConnected) {
                        portInput = foundPort.toString()
                    }
                }
            }
        }
        discovery.start()
        onDispose {
            discovery.stop()
        }
    }

    val keyPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                val res = try {
                    val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: throw IllegalStateException("File kosong")
                    crypto.importPemPrivateKey(text)
                } catch (e: Exception) {
                    Result.failure(e)
                }
                withContext(Dispatchers.Main) {
                    res.onSuccess {
                        Toast.makeText(context, "Key ADB berhasil diimpor! Silakan klik Hubungkan.", Toast.LENGTH_LONG).show()
                    }.onFailure { err ->
                        Toast.makeText(context, err.message ?: "Gagal impor key", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    fun reloadApps() {
        scope.launch {
            isLoading = true
            apps = withContext(Dispatchers.IO) { repo.loadApps(includeSystem = showSystem) }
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
                1 -> app.isEnabled
                2 -> !app.isEnabled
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

    val disabledCount = remember(apps) { apps.count { !it.isEnabled } }

    fun copyText(label: String, text: String) {
        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cb.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, "$label disalin", Toast.LENGTH_SHORT).show()
    }

    fun requireAdbOrWarn(): Boolean {
        if (!isConnected) {
            showAdbPanel = true
            Toast.makeText(context, "Hubungkan ADB terlebih dahulu di panel atas.", Toast.LENGTH_SHORT).show()
            return false
        }
        return true
    }

    fun runBatchAction(targets: List<AppEntry>, actionName: String, action: suspend (AppEntry) -> Result<String>) {
        if (targets.isEmpty()) return
        scope.launch {
            var ok = 0
            var fail = 0
            var lastError = ""
            targets.forEachIndexed { idx, app ->
                batchProgressText = "$actionName (${idx + 1}/${targets.size}): ${app.label}"
                val res = withContext(Dispatchers.IO) { action(app) }
                if (res.isSuccess) {
                    ok++
                } else {
                    fail++
                    lastError = res.exceptionOrNull()?.message ?: "Gagal"
                }
            }
            batchProgressText = null
            multiSelectMode = false
            selectedPackages = emptySet()
            isConnected = adbClient.isConnected
            reloadApps()
            val summary = if (fail == 0) {
                "$actionName selesai: $ok aplikasi berhasil."
            } else {
                "$actionName: $ok berhasil, $fail gagal ($lastError)"
            }
            Toast.makeText(context, summary, Toast.LENGTH_LONG).show()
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
                            text = "${picked.size} dipilih",
                            color = Emerald,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "Pilih Semua",
                                color = TextPrimary,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(CardDark)
                                    .clickable { selectedPackages = filteredApps.map { it.packageName }.toSet() }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                            Text(
                                text = "Batal",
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
                            label = "Disable",
                            color = IceBlue,
                            bg = IceBlueDim,
                            modifier = Modifier.weight(1f)
                        ) {
                            if (requireAdbOrWarn()) runBatchAction(picked, "Disable") { repo.disableApp(it.packageName) }
                        }
                        BatchActionButton(
                            label = "Enable",
                            color = Emerald,
                            bg = EmeraldDim,
                            modifier = Modifier.weight(1f)
                        ) {
                            if (requireAdbOrWarn()) runBatchAction(picked, "Enable") { repo.enableApp(it.packageName) }
                        }
                        BatchActionButton(
                            label = "Backup",
                            color = Amber,
                            bg = AmberDim,
                            modifier = Modifier.weight(1f)
                        ) {
                            runBatchAction(picked, "Backup APK") { ApkBackupManager.backupApp(context, it) }
                        }
                        BatchActionButton(
                            label = "Uninstall",
                            color = DangerRed,
                            bg = DangerDim,
                            modifier = Modifier.weight(1f)
                        ) {
                            if (requireAdbOrWarn() && picked.isNotEmpty()) {
                                pendingUninstallApps = picked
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
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = "AppControl Free",
                        color = TextPrimary,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${apps.size} app • $disabledCount beku • 100% tanpa PRO",
                        color = TextMuted,
                        fontSize = 11.sp
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = if (isConnected) "ADB :${connectedEndpoint.substringAfter(":")}" else "Hubungkan ADB",
                            color = if (isConnected) Emerald else Color(0xFFFCA5A5),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    IconButton(
                        onClick = { showRestoreDialog = true },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.Rounded.Restore, contentDescription = "Restore System App", tint = TextMuted, modifier = Modifier.size(20.dp))
                    }

                    IconButton(
                        onClick = { reloadApps() },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh", tint = TextMuted, modifier = Modifier.size(20.dp))
                    }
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
                            text = "Koneksi Local ADB (Tanpa Root & Tanpa Shizuku)",
                            color = TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Icon(
                            imageVector = Icons.Rounded.ExpandLess,
                            contentDescription = "Tutup",
                            tint = TextMuted,
                            modifier = Modifier
                                .size(20.dp)
                                .clickable { showAdbPanel = false }
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))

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
                            label = { Text("Port (5555 / Wireless)", fontSize = 11.sp) },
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
                                        statusMessage = "Koneksi ADB diputus."
                                    }
                                } else {
                                    val port = portInput.toIntOrNull()
                                    if (port == null || port !in 1..65535) {
                                        Toast.makeText(context, "Nomor port tidak valid", Toast.LENGTH_SHORT).show()
                                    } else {
                                        scope.launch {
                                            isConnecting = true
                                            statusMessage = "Menghubungkan ke 127.0.0.1:$port..."
                                            val res = adbClient.connect("127.0.0.1", port)
                                            isConnecting = false
                                            res.onSuccess {
                                                isConnected = true
                                                connectedEndpoint = "127.0.0.1:$port"
                                                statusMessage = "Terhubung ke 127.0.0.1:$port"
                                                showAdbPanel = false
                                                Toast.makeText(context, "ADB Terhubung!", Toast.LENGTH_SHORT).show()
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
                                    isConnected -> "Putus"
                                    else -> "Connect"
                                },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    // Auto-discovered mDNS ports + quick 5555 preset
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val quickPorts = (discoveredPorts + 5555).distinct().take(4)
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
                            Text("Import adbkey Termux", color = Emerald, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(BgDark)
                                .border(1.dp, BorderDark, RoundedCornerShape(8.dp))
                                .clickable {
                                    copyText(
                                        "Perintah Termux",
                                        "cp ~/.android/adbkey ~/storage/downloads/adbkey.pem"
                                    )
                                }
                                .padding(horizontal = 8.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("Salin Cmd Copy Key", color = TextMuted, fontSize = 11.sp)
                        }
                    }

                    if (!statusMessage.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = statusMessage!!,
                            color = if (isConnected) Emerald else Amber,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )
                    } else {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Tips: Backup APK langsung jalan tanpa ADB. Untuk Disable/Uninstall, import adbkey Termux sekali agar Wireless Debugging langsung konek, atau pakai port 5555.",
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
                placeholder = { Text("Cari nama aplikasi atau package...", color = TextMuted, fontSize = 13.sp) },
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

            // Filter Tabs + System Toggle + Sort
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf("Semua", "Aktif", "Beku", "Fav").forEachIndexed { idx, label ->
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
                        1 -> "MB"
                        2 -> "Baru"
                        else -> "A-Z"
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
                            text = "Sistem",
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

    // Bottom Detail & Action Sheet (ADB AppControl Style — All Features Unlocked)
    activeDetailApp?.let { app ->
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
                // App Header Bar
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
                        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:${app.packageName}")
                        }
                        context.startActivity(intent)
                    }) {
                        Icon(Icons.Rounded.Info, contentDescription = "App Info", tint = Emerald)
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Badges & Meta Row (User/System, Enabled/Disabled, Version, Updated, UID, Size)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MetaBadge(
                        text = if (app.isSystem) "System" else "User",
                        color = if (app.isSystem) Amber else TextMuted,
                        bg = if (app.isSystem) AmberDim else BgDark
                    )
                    MetaBadge(
                        text = if (app.isEnabled) "Enabled" else "Disabled",
                        color = if (app.isEnabled) Emerald else IceBlue,
                        bg = if (app.isEnabled) EmeraldDim else IceBlueDim
                    )
                    if (app.isNetworkBlocked) {
                        MetaBadge(text = "Net Blocked", color = DangerRed, bg = DangerDim)
                    }
                    if (app.isSplitApk) {
                        MetaBadge(text = "Split APK", color = TextMuted, bg = BgDark)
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
                        Text(app.formattedUpdatedDate(), color = TextMuted, fontSize = 11.sp)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(app.formattedSize(), color = Emerald, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Text("uid: ${app.uid}", color = TextMuted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Quick Top Row (Favorite | Copy Package | Launch)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    QuickIconButton(
                        icon = if (app.isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                        label = "Favorite",
                        tint = if (app.isFavorite) Amber else TextPrimary,
                        modifier = Modifier.weight(1f)
                    ) {
                        val fav = repo.toggleFavorite(app.packageName)
                        apps = apps.map { if (it.packageName == app.packageName) it.copy(isFavorite = fav) else it }
                        activeDetailApp = app.copy(isFavorite = fav)
                    }
                    QuickIconButton(
                        icon = Icons.Rounded.ContentCopy,
                        label = "Copy pkg",
                        tint = TextPrimary,
                        modifier = Modifier.weight(1f)
                    ) {
                        copyText("Package", app.packageName)
                    }
                    QuickIconButton(
                        icon = Icons.Rounded.PlayArrow,
                        label = "Launch",
                        tint = Emerald,
                        modifier = Modifier.weight(1f)
                    ) {
                        val launchIntent = context.packageManager.getLaunchIntentForPackage(app.packageName)
                        if (launchIntent != null) {
                            activeDetailApp = null
                            context.startActivity(launchIntent)
                        } else {
                            Toast.makeText(context, "Tidak ada UI launcher", Toast.LENGTH_SHORT).show()
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = BorderDark)
                Spacer(modifier = Modifier.height(6.dp))

                // Action Items (All Unlocked!)
                SheetActionRow(
                    icon = Icons.Rounded.Checklist,
                    label = "Select multiple (Batch gratis)",
                    tint = Emerald
                ) {
                    activeDetailApp = null
                    multiSelectMode = true
                    selectedPackages = setOf(app.packageName)
                }

                SheetActionRow(
                    icon = Icons.Rounded.CheckCircleOutline,
                    label = "Enable",
                    tint = Emerald,
                    enabled = !app.isEnabled
                ) {
                    if (requireAdbOrWarn()) {
                        activeDetailApp = null
                        runBatchAction(listOf(app), "Enable") { repo.enableApp(it.packageName) }
                    }
                }

                SheetActionRow(
                    icon = Icons.Rounded.AcUnit,
                    label = "Disable (Bekukan)",
                    tint = IceBlue,
                    enabled = app.isEnabled
                ) {
                    if (requireAdbOrWarn()) {
                        activeDetailApp = null
                        runBatchAction(listOf(app), "Disable") { repo.disableApp(it.packageName) }
                    }
                }

                SheetActionRow(
                    icon = Icons.Rounded.DeleteOutline,
                    label = "Uninstall",
                    tint = DangerRed
                ) {
                    if (requireAdbOrWarn()) {
                        activeDetailApp = null
                        pendingUninstallApps = listOf(app)
                    }
                }

                SheetActionRow(
                    icon = Icons.Rounded.WifiOff,
                    label = if (app.isNetworkBlocked) "Unblock network (Pulihkan)" else "Block network (Batasi latar)",
                    tint = Amber
                ) {
                    if (requireAdbOrWarn()) {
                        val targetBlock = !app.isNetworkBlocked
                        activeDetailApp = null
                        runBatchAction(listOf(app), if (targetBlock) "Block Network" else "Unblock Network") {
                            repo.setNetworkBlocked(it.packageName, it.uid, targetBlock)
                        }
                    }
                }

                SheetActionRow(
                    icon = Icons.Rounded.Download,
                    label = if (app.isSplitApk) "Save APK (.apks Split Backup)" else "Save APK",
                    tint = Emerald
                ) {
                    activeDetailApp = null
                    runBatchAction(listOf(app), "Backup APK") { ApkBackupManager.backupApp(context, it) }
                }

                SheetActionRow(
                    icon = Icons.Rounded.StopCircle,
                    label = "Force Stop",
                    tint = TextMuted
                ) {
                    if (requireAdbOrWarn()) {
                        activeDetailApp = null
                        runBatchAction(listOf(app), "Force Stop") { repo.forceStop(it.packageName) }
                    }
                }
            }
        }
    }

    // Uninstall Confirmation Dialog
    if (pendingUninstallApps.isNotEmpty()) {
        val hasSystem = pendingUninstallApps.any { it.isSystem }
        AlertDialog(
            onDismissRequest = { pendingUninstallApps = emptyList() },
            containerColor = CardDark,
            title = {
                Text(
                    text = "Konfirmasi Uninstall (${pendingUninstallApps.size} app)",
                    color = TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column {
                    Text(
                        text = pendingUninstallApps.take(6).joinToString("\n") { "• ${it.label} (${it.packageName})" } +
                            if (pendingUninstallApps.size > 6) "\n• dan ${pendingUninstallApps.size - 6} lainnya..." else "",
                        color = TextMuted,
                        fontSize = 12.sp
                    )
                    if (hasSystem) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "PERINGATAN: Ada aplikasi SISTEM yang dipilih. Menghapus paket inti sistem bisa menyebabkan bootloop. Pastikan paket aman dihapus.",
                            color = DangerRed,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val targets = pendingUninstallApps
                        pendingUninstallApps = emptyList()
                        runBatchAction(targets, "Uninstall") { repo.uninstallApp(it.packageName) }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = DangerRed)
                ) {
                    Text("Uninstall", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingUninstallApps = emptyList() }) {
                    Text("Batal", color = TextMuted)
                }
            }
        )
    }

    // Restore Uninstalled System App Dialog
    if (showRestoreDialog) {
        AlertDialog(
            onDismissRequest = { showRestoreDialog = false },
            containerColor = CardDark,
            title = { Text("Restore System App", color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text(
                        text = "Kembalikan aplikasi sistem yang sempat di-uninstall lewat ADB (cmd package install-existing):",
                        color = TextMuted,
                        fontSize = 12.sp
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = restorePkgInput,
                        onValueChange = { restorePkgInput = it.trim() },
                        singleLine = true,
                        placeholder = { Text("com.nama.package", fontSize = 12.sp) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Emerald,
                            unfocusedBorderColor = BorderDark,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val pkg = restorePkgInput.trim()
                        if (pkg.isNotEmpty() && requireAdbOrWarn()) {
                            showRestoreDialog = false
                            scope.launch {
                                batchProgressText = "Memulihkan $pkg..."
                                val res = repo.reinstallExisting(pkg)
                                batchProgressText = null
                                reloadApps()
                                Toast.makeText(
                                    context,
                                    res.getOrElse { it.message ?: "Gagal restore" },
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Emerald)
                ) {
                    Text("Restore", color = Color(0xFF04110B), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRestoreDialog = false }) {
                    Text("Tutup", color = TextMuted)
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
    multiSelectMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val edgeColor = when {
        !app.isEnabled -> IceBlue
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
                        color = if (app.isEnabled) TextPrimary else IceBlue,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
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
                if (!app.isEnabled) {
                    Text(
                        text = "BEKU",
                        color = IceBlue,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // Right-edge status indicator bar (inspired by ADB AppControl)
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
            .padding(horizontal = 9.dp, vertical = 3.dp)
    ) {
        Text(text = text, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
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
