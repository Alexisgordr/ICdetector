package com.alexisgordr.icdetector.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.ExperimentalMaterialApi
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.pullrefresh.PullRefreshIndicator
import androidx.compose.material.pullrefresh.pullRefresh
import androidx.compose.material.pullrefresh.rememberPullRefreshState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.alexisgordr.icdetector.MainActivity
import com.alexisgordr.icdetector.R
import com.alexisgordr.icdetector.models.*
import com.alexisgordr.icdetector.models.HeuristicStatus
import com.alexisgordr.icdetector.service.MiniICService
import com.alexisgordr.icdetector.storage.CellDbHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Umbrales de presentación del score. Son sólo eso: cómo se pinta un número, no cómo se decide.
 * Viven aquí, una vez, porque tenerlos duplicados fue precisamente el fallo de v2.0 — la cabecera
 * y el panel de auditoría llegaban a conclusiones distintas sobre la misma celda.
 */
private const val SCORE_SAFE = 90
/** Por debajo, color de sospecha: el mismo umbral que el motor (UI3). */
private const val SCORE_WATCH = com.alexisgordr.icdetector.core.ScoreThreshold.SUSPICIOUS_BELOW

/**
 * Color de un score de seguridad. **Único** criterio de color de toda la pantalla: si algo muestra
 * un score, lo pinta con esto. Cualquier otro camino vuelve a abrir la puerta a que dos partes de
 * la interfaz digan cosas distintas del mismo dato.
 */
internal fun securityScoreColor(score: Int): Color = when {
    score >= SCORE_SAFE -> Color(0xFF4CAF50)
    score >= SCORE_WATCH -> Color(0xFFFFA000)
    else -> Color(0xFFCF6679)
}

@Composable
fun MainLayout(context: Context, dbHelper: CellDbHelper, service: MiniICService?) {
    var hasLoc by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        )
    }
    var hasPhone by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        )
    }
    var hasNotif by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        )
    }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        // El mapa de resultados solo contiene los permisos incluidos en esta solicitud. Volver a
        // consultar el sistema evita convertir en false un permiso que ya estaba concedido y por
        // eso se omitió del array.
        hasLoc = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        hasPhone = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasNotif = ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        }
        if (hasLoc && hasPhone) {
            (context as? MainActivity)?.startAndBindService()
        }
    }

    // Solicitud inicial. Ubicación y teléfono no se piden en frío: primero se muestra la pantalla
    // que explica para qué sirve cada permiso y el diálogo de Android sale al pulsar el botón
    // (v2.10.6). Si ya están concedidos y solo falta Notificaciones (opcional en Android 13+),
    // se pide directamente como antes. No se repite automáticamente tras una denegación permanente.
    LaunchedEffect(Unit) {
        if (hasLoc && hasPhone) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotif) {
                launcher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            } else {
                // Si ya tenemos los permisos críticos, iniciamos el servicio de forma segura
                (context as? MainActivity)?.startAndBindService()
            }
        }
    }

    if (!hasLoc || !hasPhone) {
        PermissionRationale(onGrant = {
            val arr = mutableListOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.READ_PHONE_STATE
            ).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotif) {
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
            }.toTypedArray()
            launcher.launch(arr)
        }, onOpenSettings = {
            context.startActivity(
                android.content.Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", context.packageName, null)
                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        })
    } else {
        MainScreenContent(dbHelper = dbHelper, service = service)
    }
}

/**
 * v2.10.6 — Explica cada permiso antes de que Android muestre su diálogo. Antes la app pedía
 * ubicación, teléfono y notificaciones nada más abrirse sin decir para qué.
 */
@Composable
private fun PermissionRationale(onGrant: () -> Unit, onOpenSettings: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(stringResource(R.string.permissions_title), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(stringResource(R.string.permissions_required), color = Color(0xFFAAAAAA), fontSize = 14.sp)
        PermissionReason(Icons.Default.LocationOn, R.string.permission_location_title, R.string.permission_location_body)
        PermissionReason(Icons.Default.Phone, R.string.permission_phone_title, R.string.permission_phone_body)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PermissionReason(Icons.Default.Notifications, R.string.permission_notifications_title, R.string.permission_notifications_body)
        }
        Text(stringResource(R.string.permissions_privacy), color = Color(0xFF888888), fontSize = 12.sp)
        Button(
            onClick = onGrant,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32))
        ) {
            Text(stringResource(R.string.grant), color = Color.White)
        }
        Text(stringResource(R.string.permissions_denied_hint), color = Color(0xFF888888), fontSize = 12.sp)
        OutlinedButton(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.permissions_open_settings), color = Color(0xFFCCCCCC))
        }
    }
}

@Composable
private fun PermissionReason(icon: androidx.compose.ui.graphics.vector.ImageVector, title: Int, body: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, contentDescription = null, tint = Color(0xFF4CAF50), modifier = Modifier.size(22.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(title), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(stringResource(body), color = Color(0xFFBBBBBB), fontSize = 13.sp)
        }
    }
}

@OptIn(ExperimentalMaterialApi::class)
@Composable
fun MainScreenContent(dbHelper: CellDbHelper, service: MiniICService?) {
    // FIX: el `remember` no debe ir dentro del elvis (?:), porque solo se ejecuta
    // cuando service es null. Al conectarse el servicio (null -> no-null) cambia el
    // número de llamadas a remember entre recomposiciones y eso rompe el estado de
    // Compose. Lo elevamos con remember(service) para que sea estable y se recree
    // únicamente cuando cambia la instancia del servicio.
    val cellFlow = remember(service) { service?.cellFlow ?: MutableStateFlow<List<CellData>>(emptyList()) }
    val dbmFlow = remember(service) { service?.dbmHistory ?: MutableStateFlow<List<Int>>(emptyList()) }
    val rsrqFlow = remember(service) { service?.rsrqHistory ?: MutableStateFlow<List<Int>>(emptyList()) }
    val geoFlow = remember(service) { service?.geoHistory ?: MutableStateFlow<List<Float>>(emptyList()) }
    // v2.10.4 — Estado de servicio para la tarjeta de contexto de radio.
    val serviceStateFlow = remember(service) {
        service?.serviceState ?: MutableStateFlow<com.alexisgordr.icdetector.models.ServiceStateSnapshot?>(null)
    }

    val cellList by cellFlow.collectAsStateWithLifecycle()
    val dbmHistory by dbmFlow.collectAsStateWithLifecycle()
    val rsrqHistory by rsrqFlow.collectAsStateWithLifecycle()
    val geoHistory by geoFlow.collectAsStateWithLifecycle()
    val serviceState by serviceStateFlow.collectAsStateWithLifecycle()
    // 3.1.0 (#42) — El servicio en primer plano no pudo arrancar: la pantalla lo dice.
    val monitoringStopped by com.alexisgordr.icdetector.core.MonitoringStop.state.collectAsStateWithLifecycle()
    // 3.2.0 (#62) — Stopped by the user (notification or app): shown as such, with Resume.
    val stoppedByUser by com.alexisgordr.icdetector.core.MonitoringControl.stoppedByUser.collectAsStateWithLifecycle()
    // 3.2.0 (#64) — Why there are no cells (Location off, permission, airplane), or null.
    val noCellsFlow = remember(service) {
        service?.noCellsCause ?: MutableStateFlow<com.alexisgordr.icdetector.core.NoCellsCause.Cause?>(null)
    }
    val noCellsCause by noCellsFlow.collectAsStateWithLifecycle()
    var confirmStop by remember { mutableStateOf(false) }
    // LocalActivity, no LocalContext: un Context no siempre es una Activity (lint ContextCastToActivity).
    val mainActivity = androidx.activity.compose.LocalActivity.current as? MainActivity
    
    var refreshing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val pullRefreshState = rememberPullRefreshState(refreshing = refreshing, onRefresh = {
        scope.launch { refreshing = true; service?.forceRefresh(); delay(800.milliseconds); refreshing = false }
    })

    val active = cellList.firstOrNull { it.isRegistered }
    // 3.2.0 (#63) — rememberSaveable: after Android recreates the activity (rotation, "Don't keep
    // activities", a change of language or text size) the same panel is open again. With plain
    // remember the app went back to the main screen, and the panel that had launched a file picker
    // was not there to receive its result: the export left a 0-byte file with no message.
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    // 3.0 — Episodio de un aviso silencioso de Stable-Site: se enseña encima de lo demás.
    val noticeEpisodeId by StableSiteNoticeTarget.episodeId.collectAsStateWithLifecycle()
    // 3.0 — Pestaña con que se abre Historial ("profile" desde Ajustes → Ver evaluaciones).
    var historyTab by rememberSaveable { mutableStateOf<String?>(null) }
    // 3.0 — El botón/gesto «atrás» del sistema cierra Ajustes o Historial y vuelve a la pantalla
    // principal, en vez de salir de la app.
    androidx.activity.compose.BackHandler(enabled = showSettings || showHistory) {
        showSettings = false
        showHistory = false
    }

    LaunchedEffect(service) {
        if (service != null) {
            delay(500.milliseconds)
            service.forceRefresh()
        }
    }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "ICdetection",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    color = Color.White
                )
                Spacer(Modifier.width(8.dp))
                Icon(
                    painter = painterResource(id = R.drawable.ic_launcher_foreground),
                    contentDescription = null,
                    tint = Color.Unspecified,
                    modifier = Modifier.size(24.dp)
                )
            }
            
            Row {
                // 3.2.0 (#62) — Stop / resume inside the app (before, only the notification had a
                // Stop, and it did nothing while the app was open). Stopping asks first.
                if (stoppedByUser) {
                    IconButton(onClick = { mainActivity?.resumeMonitoring() }) {
                        Icon(Icons.Default.PlayArrow, contentDescription = stringResource(R.string.resume_monitoring_accessibility), tint = Color(0xFF4CAF50))
                    }
                } else {
                    IconButton(onClick = { confirmStop = true }) {
                        Icon(Icons.Default.Stop, contentDescription = stringResource(R.string.stop_monitoring_accessibility), tint = Color(0xFF888888))
                    }
                }
                IconButton(onClick = { showSettings = !showSettings; showHistory = false }) {
                    Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.settings_accessibility), tint = if (showSettings) Color.White else Color(0xFF888888))
                }
                TextButton(
                    onClick = { showHistory = !showHistory; showSettings = false; historyTab = null },
                    colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFF888888))
                ) {
                    Text(if (showHistory) stringResource(R.string.monitor) else stringResource(R.string.history), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                }
            }
        }

        if (confirmStop) {
            AlertDialog(
                onDismissRequest = { confirmStop = false },
                title = { Text(stringResource(R.string.stop_monitoring_title)) },
                text = { Text(stringResource(R.string.stop_monitoring_body)) },
                confirmButton = {
                    TextButton(onClick = { confirmStop = false; mainActivity?.stopMonitoring() }) {
                        Text(stringResource(R.string.stop))
                    }
                },
                dismissButton = { TextButton(onClick = { confirmStop = false }) { Text(stringResource(R.string.cancel)) } }
            )
        }

        val noticeEpisode = noticeEpisodeId
        if (noticeEpisode != null) {
            StableSiteEpisodeFocus(dbHelper, noticeEpisode, Modifier.fillMaxSize()) { StableSiteNoticeTarget.clear() }
        } else if (showSettings) {
            SettingsPanel(
                service,
                onOpenProfileEvaluations = { showSettings = false; historyTab = "profile"; showHistory = true },
                onBack = { showSettings = false }
            ) { showSettings = false }
        } else if (showHistory) {
            HistoryPanel(dbHelper = dbHelper, service = service, initialTab = historyTab) { showHistory = false }
        } else {
            Box(modifier = Modifier.fillMaxSize().pullRefresh(pullRefreshState)) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // v2.1 — Una sola verdad en pantalla: el color de la cabecera sale del score,
                    // por la misma función que usa el panel de auditoría.
                    val (statusText, statusColor) = when {
                        monitoringStopped != null -> stringResource(R.string.monitoring_stopped_title) to Color(0xFFCF6679)
                        stoppedByUser -> stringResource(R.string.monitoring_user_stopped_status) to Color(0xFF888888)
                        // 3.2.0 (#64) — No cells because Android hides them: not "searching".
                        active == null && noCellsCause == com.alexisgordr.icdetector.core.NoCellsCause.Cause.LOCATION_OFF ->
                            stringResource(R.string.status_location_off) to Color(0xFFFFA000)
                        active == null && noCellsCause == com.alexisgordr.icdetector.core.NoCellsCause.Cause.NO_PRECISE_LOCATION ->
                            stringResource(R.string.status_no_precise_location) to Color(0xFFFFA000)
                        active == null && noCellsCause == com.alexisgordr.icdetector.core.NoCellsCause.Cause.AIRPLANE ->
                            stringResource(R.string.status_airplane) to Color(0xFF888888)
                        active == null -> stringResource(R.string.searching_signal) to Color(0xFF888888)
                        active.isSuspicious -> stringResource(R.string.network_anomaly_confirmed) to Color(0xFFCF6679)
                        active.securityScore >= SCORE_SAFE -> stringResource(R.string.no_anomalies) to securityScoreColor(active.securityScore)
                        active.securityScore >= SCORE_WATCH -> stringResource(R.string.observing_score, active.securityScore) to securityScoreColor(active.securityScore)
                        else -> stringResource(R.string.unconfirmed_anomaly_score, active.securityScore) to securityScoreColor(active.securityScore)
                    }

                    // 3.1.0 (#42) — Monitoreo detenido por un fallo de arranque: antes que nada.
                    MonitoringStoppedNotice(monitoringStopped)
                    // 3.2.0 (#62) — Stopped by the user: say so, with Resume.
                    MonitoringUserStoppedNotice(stoppedByUser && monitoringStopped == null)
                    // 3.2.0 (#64) — Location off or permission missing: nothing is being recorded.
                    if (!stoppedByUser && active == null) NoCellsNotice(noCellsCause)
                    // 3.0 (#35) — Si las alarmas están silenciadas, decirlo antes que nada.
                    AlarmMutedWarning()
                    // 3.0 — Fallo interno del análisis: el resultado de abajo es el anterior.
                    AnalysisUnavailableNotice(service)

                    // STICKY: Card de estado
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        colors = CardDefaults.cardColors(containerColor = statusColor.copy(alpha = 0.08f)),
                        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.3f)),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .padding(16.dp)
                                .fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(stringResource(R.string.sector_status), color = Color(0xFF666666), fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                                Text(statusText, color = statusColor, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 16.sp, letterSpacing = 1.sp)
                                active?.localCellTrust?.let { trust ->
                                    val trustLabel = stringResource(when (trust.state) {
                                        LocalCellTrustState.NEW -> R.string.trust_state_new
                                        LocalCellTrustState.LEARNING -> R.string.trust_state_learning
                                        LocalCellTrustState.ESTABLISHED -> R.string.trust_state_established
                                        LocalCellTrustState.CHANGED -> R.string.trust_state_changed
                                        LocalCellTrustState.QUARANTINED -> R.string.trust_state_quarantined
                                        LocalCellTrustState.SITE_UNVERIFIED -> R.string.trust_state_site_unverified
                                    })
                                    val trustDescription = when (trust.state) {
                                        LocalCellTrustState.NEW -> stringResource(R.string.trust_desc_new)
                                        LocalCellTrustState.LEARNING -> stringResource(R.string.trust_desc_learning)
                                        LocalCellTrustState.ESTABLISHED -> stringResource(R.string.trust_desc_established)
                                        LocalCellTrustState.CHANGED -> stringResource(
                                            R.string.trust_desc_changed,
                                            trust.contradictions.joinToString(" + ")
                                        )
                                        LocalCellTrustState.QUARANTINED -> stringResource(R.string.trust_desc_quarantined)
                                        LocalCellTrustState.SITE_UNVERIFIED -> stringResource(R.string.trust_desc_site_unverified)
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    Text(stringResource(R.string.local_trust_title), color = Color(0xFF666666), fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                                    Text(stringResource(R.string.local_trust_format, trustLabel, trust.confidencePercent), color = when (trust.state) {
                                        LocalCellTrustState.CHANGED, LocalCellTrustState.QUARANTINED, LocalCellTrustState.SITE_UNVERIFIED -> Color(0xFFFFA000)
                                        LocalCellTrustState.ESTABLISHED -> Color(0xFF4CAF50)
                                        else -> Color(0xFF90A4AE)
                                    }, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                    LinearProgressIndicator(
                                        progress = { trust.confidencePercent / 98f },
                                        modifier = Modifier.fillMaxWidth(0.78f).padding(vertical = 3.dp),
                                        color = if (trust.state == LocalCellTrustState.ESTABLISHED) Color(0xFF4CAF50) else Color(0xFF42A5F5)
                                    )
                                    Text(stringResource(R.string.local_trust_progress, trust.distinctDays, trust.requiredDays, trust.cleanObservations, trust.requiredObservations, com.alexisgordr.icdetector.core.SpanText.hours(trust.ageHours)), color = Color(0xFF888888), fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                                    Text(trustDescription, color = Color(0xFF777777), fontSize = 9.sp)
                                    Text(stringResource(R.string.local_trust_ceiling), color = Color(0xFF666666), fontFamily = FontFamily.Monospace, fontSize = 8.sp)
                                }
                            }
                            if (active?.isSuspicious == true) {
                                Icon(Icons.Default.Warning, contentDescription = null, tint = Color.Red, modifier = Modifier.size(24.dp))
                            }
                        }
                    }

                    // SCROLLABLE: Todo lo demás
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF111111)),
                            border = BorderStroke(0.5.dp, Color(0xFF222222)),
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {

                                // Fila 1 — TECNOLOGÍA y POTENCIA
                                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    // TECNOLOGÍA
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(horizontal = 16.dp, vertical = 14.dp)
                                    ) {
                                        Text(
                                            stringResource(R.string.current_technology),
                                            color = Color(0xFF555555),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 1.sp
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            active?.networkType ?: "N/A",
                                            color = Color.White,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }

                                    // Divisor vertical
                                    Box(
                                        modifier = Modifier
                                            .width(0.5.dp)
                                            .height(40.dp)
                                            .background(Color(0xFF222222))
                                    )

                                    // POTENCIA
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(horizontal = 16.dp, vertical = 14.dp)
                                    ) {
                                        Text(
                                            stringResource(R.string.signal_power),
                                            color = Color(0xFF555555),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 1.sp
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            if (active == null) "N/A" else "${active.dbm} dBm",
                                            color = if (active != null && active.dbm >= -70) Color(0xFFCF6679)
                                            else if (active != null && active.dbm >= -85) Color(0xFFFFA000)
                                            else Color.White,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }

                                HorizontalDivider(color = Color(0xFF1A1A1A))

                                // Fila métricas — BANDA y RSRQ
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.Top
                                ) {
                                    BandIndicator(
                                        arfcn = active?.arfcn,
                                        networkType = active?.networkType ?: "",
                                        suspicious = active != null && !active.heuristicReport.bandDowngradePassed,
                                        radioTech = active?.radioTech ?: com.alexisgordr.icdetector.models.RadioTech.UNKNOWN
                                    )
                                    MiniRsrqGraph(rsrqHistory, active?.rsrq)
                                }

                                HorizontalDivider(color = Color(0xFF1A1A1A))

                                // Fila 2 — CELL ID, TAC/LAC, MCC/MNC y ARFCN. 3.1.4 (#50) — Con letra grande
                                // (Ajustes → Tamaño del texto o la de Android) no caben cuatro columnas: el
                                // MCC/MNC se cortaba y TAC/LAC bajaba de línea. Entonces van en 2 × 2.
                                val identityLabel: @Composable (String) -> Unit = { label ->
                                    Text(
                                        label,
                                        color = Color(0xFF555555),
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        // 3.2.0 (#60) — "TAC / LAC" needed 57.6 dp of the 54 its column
                                        // has on a 360 dp phone and went to a second line.
                                        letterSpacing = 0.5.sp,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                                val cellIdField: @Composable (Modifier) -> Unit = { modifier ->
                                    Column(modifier.padding(horizontal = 12.dp, vertical = 14.dp)) {
                                        identityLabel("CELL ID")
                                        Spacer(Modifier.height(4.dp))
                                        FittedMonoText(active?.cellId ?: "N/A", 13f, Color(0xFF4CAF50), FontWeight.ExtraBold)
                                    }
                                }
                                val tacField: @Composable (Modifier) -> Unit = { modifier ->
                                    Column(modifier.padding(horizontal = 12.dp, vertical = 14.dp)) {
                                        identityLabel("TAC / LAC")
                                        Spacer(Modifier.height(4.dp))
                                        FittedMonoText(active?.tac ?: "N/A", 13f, Color.White, FontWeight.Bold)
                                    }
                                }
                                // MCC / MNC: juntos forman el PLMN del operador.
                                val plmnField: @Composable (Modifier) -> Unit = { modifier ->
                                    Column(modifier.padding(horizontal = 8.dp, vertical = 14.dp)) {
                                        Text(
                                            "MCC / MNC",
                                            color = Color(0xFF555555),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 8.sp,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 0.5.sp,
                                            maxLines = 1
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        // 3.2.0 (#60) — "226 / 10" wrapped at the space on 360 dp phones
                                        // and maxLines = 1 dropped the MNC. Now: never wraps; without
                                        // spaces when they do not fit; smaller if it still does not fit.
                                        FittedMonoText(
                                            com.alexisgordr.icdetector.core.PlmnLabel.spaced(active?.mcc, active?.mnc), 12f, Color.White, FontWeight.Bold,
                                            fitted = { maxChars -> com.alexisgordr.icdetector.core.PlmnLabel.text(active?.mcc, active?.mnc, maxChars) }
                                        )
                                    }
                                }
                                val arfcnField: @Composable (Modifier) -> Unit = { modifier ->
                                    Column(modifier.padding(horizontal = 12.dp, vertical = 14.dp)) {
                                        identityLabel("ARFCN")
                                        Spacer(Modifier.height(4.dp))
                                        // 3.0 (corte de campaña) — H8 es un aviso de CALIDAD DE DATO, no una sospecha:
                                        // un canal fuera de la tabla 3GPP se muestra en el gris de "dato dudoso"
                                        // (el mismo de Components.kt), con peso normal, nunca en el rojo de alerta.
                                        val arfcnOutOfTable = active?.heuristicReport?.arfcnSanity == HeuristicStatus.FAILED
                                        val arfcnNote = stringResource(R.string.arfcn_out_of_table)
                                        FittedMonoText(
                                            text = active?.arfcn?.toString() ?: "N/A",
                                            baseSp = 13f,
                                            color = if (arfcnOutOfTable) Color(0xFF888888) else Color.White,
                                            weight = if (arfcnOutOfTable) FontWeight.Normal else FontWeight.Bold,
                                            modifier = if (arfcnOutOfTable) {
                                                Modifier.semantics { contentDescription = arfcnNote }
                                            } else Modifier
                                        )
                                    }
                                }
                                // Divisor vertical
                                val divider: @Composable () -> Unit = {
                                    Box(
                                        modifier = Modifier
                                            .width(0.5.dp)
                                            .height(40.dp)
                                            .background(Color(0xFF222222))
                                    )
                                }
                                if (largeTextLayout()) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        cellIdField(Modifier.weight(1f))
                                        divider()
                                        tacField(Modifier.weight(1f))
                                    }
                                    HorizontalDivider(color = Color(0xFF1A1A1A))
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        plmnField(Modifier.weight(1f))
                                        divider()
                                        arfcnField(Modifier.weight(1f))
                                    }
                                } else {
                                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        cellIdField(Modifier.weight(1.1f))
                                        divider()
                                        tacField(Modifier.weight(0.8f))
                                        divider()
                                        plmnField(Modifier.weight(0.75f))
                                        divider()
                                        // ARFCN (Nueva columna añadida a la derecha)
                                        arfcnField(Modifier.weight(0.7f))
                                    }
                                }
                            }
                        }

                        if (active != null) {
                            SecurityScorePanel(active, dbmHistory, geoHistory, dbHelper, service)
                        }

                        if (active != null) {
                            SignalVisualizer(active, com.alexisgordr.icdetector.core.ServingCellSelection.nonServingEntries(cellList))
                        }

                        // v2.10.4 — Contexto de radio: servidora según el módem, portadoras
                        // secundarias y estado de servicio. Solo recolección, no puntúa.
                        if (active != null) {
                            RadioContextCard(active, serviceState)
                        }

                        if (service != null) {
                            val terminalLogs by service.liveLogs.collectAsStateWithLifecycle()
                            LiveTerminalPanel(logs = terminalLogs)
                        }

                        AuthorSignature()
                    }
                }
                
                PullRefreshIndicator(
                    refreshing = refreshing,
                    state = pullRefreshState,
                    modifier = Modifier.align(Alignment.TopCenter),
                    backgroundColor = Color(0xFF111111),
                    contentColor = Color(0xFF4CAF50)
                )
            }
        }
    }
}

@Composable
fun SecurityScorePanel(active: CellData, dbmHistory: List<Int>, geoHistory: List<Float>, dbHelper: CellDbHelper, service: MiniICService?) {
    var viewMode by remember { mutableStateOf("NONE") } // NONE, GRAPH, GEO, HEUR
    val context = LocalContext.current
    val englishUi = androidx.compose.ui.platform.LocalConfiguration.current.locales[0].language != "es"

    // El servicio valida edad monotónica, precisión y coherencia. Leerlo no activa el GPS.
    // Se consulta solo mientras esta pantalla está visible.
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasGps by remember(service) { mutableStateOf(false) }
    LaunchedEffect(service, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                hasGps = withContext(Dispatchers.IO) {
                    service?.hasUsableGpsFix() == true
                }
                delay(5_000L)
            }
        }
    }
    
    val startingText = stringResource(R.string.audit_starting)
    val auditFlow = remember(service) { service?.auditStatus ?: MutableStateFlow(startingText) }
    val auditStatus by auditFlow.collectAsStateWithLifecycle()
    
    val scoreColor = securityScoreColor(active.securityScore)

    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFF111111)), border = BorderStroke(0.5.dp, Color(0xFF222222)), shape = RoundedCornerShape(4.dp)) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                // 3.1.4 (#50) — El texto ocupa lo que dejen las minigráficas de la derecha. Antes las
                // gráficas recibían lo que sobrara y, con letra grande, «RSRP» y «SINR» se partían.
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.security_audit), color = Color(0xFF666666), fontFamily = FontFamily.Monospace, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    if (auditStatus.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text(if (englishUi) englishOrFallback(auditStatus, stringResource(R.string.audit_updated)) else auditStatus, color = Color(0xFF00FF00), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    }

                    // Fase estructurada: ya no depende de analizar un texto de presentación.
                    val streakText = active.suspiciousReason
                    if (active.temporalProgress.active) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            stringResource(if (active.temporalProgress.confirmed) R.string.temporal_confirmed_format else R.string.temporal_observing_format, active.temporalProgress.label),
                            color = if (active.temporalProgress.confirmed) Color(0xFFCF6679) else Color(0xFFFFA000),
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.5.sp
                        )
                    } else if (streakText != null && streakText.startsWith(SUBTHRESHOLD_PREFIX)) {
                        // v2.1: heurísticas fallidas que NO llegan al umbral de alarma. Se muestran
                        // en gris, como observación, nunca como amenaza: informar sin alarmar.
                        Spacer(Modifier.height(4.dp))
                        Text(
                            // 3.2.0 — En inglés se mostraba siempre «actualizado»: el motivo solo se veía en castellano.
                            streakText.removePrefix(SUBTHRESHOLD_PREFIX).trim().let { reason ->
                                if (englishUi) englishOrFallback(reason, stringResource(R.string.audit_updated)) else reason
                            },
                            color = Color(0xFF777777),
                            fontSize = 9.sp,
                            fontFamily = FontFamily.Monospace,
                            letterSpacing = 0.5.sp
                        )
                    }

                    Spacer(Modifier.height(4.dp))
                    Text("${active.securityScore}%", color = scoreColor, fontFamily = FontFamily.Monospace, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold)
                    Text(
                        stringResource(R.string.heuristic_index),
                        color = Color(0xFF777777),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        stringResource(R.string.evaluation_summary_format, active.heuristicReport.evaluatedCount, active.heuristicReport.totalCount, active.heuristicReport.failedCount, active.heuristicReport.totalCount - active.heuristicReport.evaluatedCount),
                        color = Color(0xFF666666),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp
                    )

                    // Probabilidad Bayesiana de amenaza: color según [anomalyConfidenceTier].
                    val threatColor = when (anomalyConfidenceTier(active.anomalyConfidence)) {
                        2 -> Color(0xFFCF6679)
                        1 -> Color(0xFFFFA000)
                        else -> Color(0xFF555555)
                    }
                    // v2.1 — "Amenaza estimada" sugería una probabilidad estadística validada.
                    // El número sale de un posterior bayesiano con likelihood ratios estimados por
                    // criterio experto, no medidos: es una confianza heurística, y la etiqueta
                    // ahora lo dice. El valor no cambia, solo deja de prometer lo que no es.
                    Text(
                        stringResource(R.string.anomaly_confidence_format, String.format(java.util.Locale.ROOT, "%.1f", active.anomalyConfidence)),
                        color = threatColor,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }

                // DERECHA — minigráficas RF en vivo
                Column(Modifier.padding(start = 8.dp), horizontalAlignment = Alignment.End) {
                    MiniRsrpGraph(dbmHistory, active.dbm)
                    Spacer(Modifier.height(4.dp))
                    MiniSinrGraph(active.sinr)
                }
            }

            AnimatedVisibility(visible = viewMode != "NONE") {
                Column(modifier = Modifier.padding(top = 16.dp)) {
                    when(viewMode) {
                        "GRAPH" -> IntelPanel(dbHelper)
                        "GEO" -> GeoGraph(active, geoHistory)
                        "HEUR" -> {
                            Text(stringResource(R.string.parameter_audit), color = Color(0xFF555555), fontFamily = FontFamily.Monospace, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            Text(
                                stringResource(R.string.evaluation_short_format, active.heuristicReport.evaluatedCount, active.heuristicReport.totalCount, active.heuristicReport.failedCount),
                                color = Color(0xFF777777), fontFamily = FontFamily.Monospace, fontSize = 9.sp
                            )
                            // 3.2.0 (#44) — Varias reglas de un mismo grupo han fallado: la puntuación
                            // resta solo la mayor, y aquí se dice para que la lista y el número cuadren.
                            if (com.alexisgordr.icdetector.core.ScoreModel.hasSharedEvidence(active.heuristicReport)) {
                                Spacer(Modifier.height(4.dp))
                                Text(stringResource(R.string.score_group_note), color = Color(0xFFFFA000), fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                            }
                            Spacer(Modifier.height(8.dp))
                            TransitionCoherenceCard(active.transitionCoherence)
                            Spacer(Modifier.height(8.dp))
                            active.heuristicDiagnostics.forEach { HeuristicDiagnosticItem(it) }
                            if (active.heuristicDiagnostics.isEmpty()) {
                                Text(stringResource(R.string.preparing_diagnostics), color = Color(0xFF777777), fontSize = 9.sp)
                            }
                            Spacer(Modifier.height(12.dp))
                            Text(stringResource(R.string.baseline_maturity), color = Color(0xFF555555), fontFamily = FontFamily.Monospace, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            // Potencia, huella y PCI solo cuentan cuando la celda es de confianza (5
                            // muestras limpias en 2 días); potencia y huella además necesitan GPS y
                            // muestras a menos de 500 m. En vez de "EMPTY", la fila dice "NEEDS 2 DAYS"
                            // si faltan días y "WAITING" si falta otra cosa (#18). Solo texto.
                            val maturity = active.baselineMaturity
                            BaselineMaturityRow(stringResource(R.string.baseline_signal), maturity.signalSamples, maturity.signalLevel, trustGated = true, trustGateMet = maturity.trustGateMet)
                            BaselineMaturityRow(stringResource(R.string.baseline_fingerprint), maturity.fingerprintSamples, maturity.fingerprintLevel, trustGated = true, trustGateMet = maturity.trustGateMet)
                            BaselineMaturityRow(stringResource(R.string.baseline_pci), maturity.rfIdentitySamples, maturity.rfIdentityLevel, trustGated = true, trustGateMet = maturity.trustGateMet)
                            BaselineMaturityRow(stringResource(R.string.baseline_reputation), maturity.reputationSamples, maturity.reputationLevel)
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // Indicadores GPS y RED encima de los botones
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 3.1.0 — Sin indicador de red: la sonda de latencia (H12) se retiró.
                // Indicador RF — izquierda, siempre visible
                val rsrq = active.rsrq
                val isRfWarning = rsrq != null && rsrq <= -15

                val (rfText, rfColor) = when {
                    rsrq == null          -> "● RF N/A"     to Color(0xFF666666)
                    isRfWarning           -> "⚠ RF POOR"    to Color(0xFFFFA000)
                    else                  -> "● RF OK"       to Color(0xFF4CAF50)
                }

                Text(
                    text = rfText,
                    color = rfColor,
                    fontSize = 9.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = if (isRfWarning) FontWeight.Bold else FontWeight.Normal
                )

                // Indicador GPS — derecha
                Text(
                    text = stringResource(if (hasGps) R.string.gps_state_ok else R.string.gps_state_unavailable),
                    color = if (hasGps) Color(0xFF4CAF50) else Color(0xFFCF6679),
                    fontSize = 9.sp,
                    fontFamily = FontFamily.Monospace
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(
                    onClick = { viewMode = if(viewMode == "GRAPH") "NONE" else "GRAPH" }, 
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if(viewMode=="GRAPH") Color(0xFF444444) else Color(0xFF222222),
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(4.dp),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Text("INTEL", fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                }
                Button(
                    onClick = { viewMode = if(viewMode == "GEO") "NONE" else "GEO" }, 
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if(viewMode=="GEO") Color(0xFF444444) else Color(0xFF222222),
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(4.dp),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Text("GEOM", fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                }
                Button(
                    onClick = { viewMode = if(viewMode == "HEUR") "NONE" else "HEUR" }, 
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if(viewMode=="HEUR") Color(0xFF444444) else Color(0xFF222222),
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(4.dp),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Text("HEUR", fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

@Composable
private fun BaselineMaturityRow(
    label: String,
    samples: Int,
    level: BaselineLevel,
    trustGated: Boolean = false,
    trustGateMet: Boolean? = null
) {
    val color = when (level) {
        BaselineLevel.EMPTY -> Color(0xFF666666)
        BaselineLevel.LEARNING -> Color(0xFFFFA000)
        BaselineLevel.USABLE -> Color(0xFF80CBC4)
        BaselineLevel.MATURE -> Color(0xFF4CAF50)
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = Color(0xFFAAAAAA), fontFamily = FontFamily.Monospace, fontSize = 9.sp)
        val value = if (trustGated && level == BaselineLevel.EMPTY) {
            if (trustGateMet == false) stringResource(R.string.baseline_needs_days)
            else stringResource(R.string.baseline_waiting)
        } else {
            stringResource(R.string.samples_format, level.name, samples)
        }
        Text(value, color = color, fontFamily = FontFamily.Monospace, fontSize = 9.sp)
    }
}

/**
 * 3.0 (#35) — Aviso cuando una alarma confirmada no sonaría: notificaciones de la app desactivadas o
 * canal de alertas silenciado. La app no puede reactivar el sonido; abre los ajustes del canal. Se
 * vuelve a comprobar cada vez que la pantalla vuelve al primer plano.
 */
/**
 * 3.1.0 (#42) — El servicio en primer plano no pudo arrancar ([com.alexisgordr.icdetector.core.MonitoringStop]):
 * no se está registrando nada. Con un botón para reanudar.
 */
@Composable
internal fun MonitoringStoppedNotice(
    stopped: com.alexisgordr.icdetector.core.MonitoringStop.Stopped?,
    onResume: (() -> Unit)? = null
) {
    if (stopped == null) return
    val context = LocalContext.current
    val resume: () -> Unit = onResume ?: { (context as? MainActivity)?.resumeMonitoring() }
    val color = Color(0xFFCF6679)
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.08f)),
        border = BorderStroke(1.dp, color.copy(alpha = 0.5f)),
        shape = RoundedCornerShape(4.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                stringResource(R.string.monitoring_stopped_title),
                color = color, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp
            )
            Text(
                stringResource(R.string.monitoring_stopped_body, stopped.errorClass),
                color = Color(0xFFBBBBBB), fontFamily = FontFamily.Monospace, fontSize = 11.sp
            )
            TextButton(onClick = resume) {
                Text(stringResource(R.string.monitoring_stopped_resume), color = Color.White, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

/**
 * 3.2.0 (#60) — A monospace value on one line that always shows whole: it never wraps, and when the
 * column is too narrow (360 dp phones, larger text, long 5G identities) it shrinks instead of
 * losing characters. [fitted] may give a shorter form for the number of characters that fit.
 */
@Composable
internal fun FittedMonoText(
    text: String,
    baseSp: Float,
    color: Color,
    weight: FontWeight,
    modifier: Modifier = Modifier,
    fitted: ((maxChars: Int) -> String)? = null
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
        val widthDp = maxWidth.value
        val shown = fitted?.invoke(com.alexisgordr.icdetector.core.PlmnLabel.maxChars(widthDp, baseSp, fontScale)) ?: text
        Text(
            shown,
            color = color,
            fontFamily = FontFamily.Monospace,
            fontSize = com.alexisgordr.icdetector.core.PlmnLabel.fitFontSp(shown.length, widthDp, fontScale, baseSp).sp,
            fontWeight = weight,
            maxLines = 1,
            softWrap = false
        )
    }
}

/**
 * 3.2.0 (#62) — Monitoring stopped by the user ([com.alexisgordr.icdetector.core.MonitoringControl]).
 * Not an error: grey, with a button to resume.
 */
@Composable
internal fun MonitoringUserStoppedNotice(stopped: Boolean, onResume: (() -> Unit)? = null) {
    if (!stopped) return
    val context = LocalContext.current
    val resume: () -> Unit = onResume ?: { (context as? MainActivity)?.resumeMonitoring() }
    val color = Color(0xFFB0BEC5)
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.08f)),
        border = BorderStroke(1.dp, color.copy(alpha = 0.4f)),
        shape = RoundedCornerShape(4.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                stringResource(R.string.monitoring_user_stopped_title),
                color = color, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp
            )
            Text(
                stringResource(R.string.monitoring_user_stopped_body),
                color = Color(0xFFBBBBBB), fontFamily = FontFamily.Monospace, fontSize = 11.sp
            )
            TextButton(onClick = resume) {
                Text(stringResource(R.string.monitoring_stopped_resume), color = Color.White, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

/**
 * 3.2.0 (#64) — No cells because Android hides them: system Location off, or the precise-location
 * permission missing. Nothing is being recorded; the button opens the settings screen that fixes it.
 * Airplane mode and a plain loss of signal need no card (the status line says it).
 */
@Composable
internal fun NoCellsNotice(
    cause: com.alexisgordr.icdetector.core.NoCellsCause.Cause?,
    onOpenSettings: ((com.alexisgordr.icdetector.core.NoCellsCause.Cause) -> Unit)? = null
) {
    if (cause == null || !cause.blocksRecording) return
    val context = LocalContext.current
    val locationOff = cause == com.alexisgordr.icdetector.core.NoCellsCause.Cause.LOCATION_OFF
    val open: () -> Unit = {
        if (onOpenSettings != null) onOpenSettings(cause) else {
            val intent = if (locationOff) {
                android.content.Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            } else {
                android.content.Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", context.packageName, null)
                )
            }
            // Some phones have no such screen: failing to open it must not close the app.
            runCatching { context.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }
    val color = Color(0xFFFFA000)
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.08f)),
        border = BorderStroke(1.dp, color.copy(alpha = 0.5f)),
        shape = RoundedCornerShape(4.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                stringResource(if (locationOff) R.string.no_cells_location_off else R.string.no_cells_no_precise_location),
                color = color, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp
            )
            Text(
                stringResource(if (locationOff) R.string.no_cells_location_off_body else R.string.no_cells_no_precise_location_body),
                color = Color(0xFFBBBBBB), fontFamily = FontFamily.Monospace, fontSize = 11.sp
            )
            TextButton(onClick = open) {
                Text(
                    stringResource(if (locationOff) R.string.open_location_settings else R.string.open_app_permissions),
                    color = Color.White, fontFamily = FontFamily.Monospace
                )
            }
        }
    }
}

/**
 * 3.0 — Aviso mientras el ciclo de análisis falla (ver AnalysisHealth): el resultado visible es el
 * último válido, no uno actualizado. No es una alarma ni dice nada de la red.
 */
@Composable
private fun AnalysisUnavailableNotice(service: MiniICService?) {
    val flow = remember(service) {
        service?.analysisHealth ?: MutableStateFlow(com.alexisgordr.icdetector.core.AnalysisHealth.State())
    }
    val health by flow.collectAsStateWithLifecycle()
    if (!health.unavailable) return
    val color = Color(0xFFB0BEC5)
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.08f)),
        border = BorderStroke(1.dp, color.copy(alpha = 0.4f)),
        shape = RoundedCornerShape(4.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                stringResource(R.string.analysis_unavailable),
                color = color, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp
            )
            val last = health.lastValidAtMs
            Text(
                if (last != null) stringResource(
                    R.string.analysis_previous_result_format,
                    java.text.DateFormat.getTimeInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(last))
                ) else stringResource(R.string.analysis_no_previous_result),
                color = Color(0xFFBBBBBB), fontFamily = FontFamily.Monospace, fontSize = 11.sp
            )
        }
    }
}

@Composable
private fun AlarmMutedWarning() {
    val context = LocalContext.current
    var state by remember {
        mutableStateOf(com.alexisgordr.icdetector.service.ServiceNotificationController.alarmAudibility(context))
    }
    LifecycleResumeEffect(Unit) {
        state = com.alexisgordr.icdetector.service.ServiceNotificationController.alarmAudibility(context)
        onPauseOrDispose { }
    }
    if (state == com.alexisgordr.icdetector.core.AlarmAudibility.AlarmSound.AUDIBLE) return
    val warning = Color(0xFFFFB74D)
    Card(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        colors = CardDefaults.cardColors(containerColor = warning.copy(alpha = 0.08f)),
        border = BorderStroke(1.dp, warning.copy(alpha = 0.4f)),
        shape = RoundedCornerShape(4.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                stringResource(R.string.alarm_muted_title),
                color = warning, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp
            )
            Text(
                stringResource(
                    if (state == com.alexisgordr.icdetector.core.AlarmAudibility.AlarmSound.BLOCKED) R.string.alarm_muted_body_blocked
                    else R.string.alarm_muted_body_silenced
                ),
                color = Color(0xFFBBBBBB), fontFamily = FontFamily.Monospace, fontSize = 11.sp
            )
            TextButton(
                onClick = {
                    runCatching {
                        context.startActivity(
                            com.alexisgordr.icdetector.service.ServiceNotificationController.alarmSettingsIntent(context)
                        )
                    }
                },
                colors = ButtonDefaults.textButtonColors(contentColor = warning)
            ) {
                Text(stringResource(R.string.alarm_muted_action), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
        }
    }
}
