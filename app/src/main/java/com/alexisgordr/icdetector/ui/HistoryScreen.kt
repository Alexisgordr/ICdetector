package com.alexisgordr.icdetector.ui

import android.annotation.SuppressLint
import com.alexisgordr.icdetector.R
import com.alexisgordr.icdetector.core.RowProvenance
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.alexisgordr.icdetector.models.HistoryRecord
import com.alexisgordr.icdetector.models.IncidentRecord
import com.alexisgordr.icdetector.models.IncidentState
import com.alexisgordr.icdetector.models.ForensicCase
import com.alexisgordr.icdetector.models.ForensicCaseState
import com.alexisgordr.icdetector.models.ForensicCaseOrigin
import com.alexisgordr.icdetector.forensics.ForensicExporter
import com.alexisgordr.icdetector.forensics.TopologyExporter
import com.alexisgordr.icdetector.forensics.StableSiteExporter
import com.alexisgordr.icdetector.models.SUBTHRESHOLD_PREFIX
import com.alexisgordr.icdetector.models.identityKey
import com.alexisgordr.icdetector.models.CellTransitionSummary
import com.alexisgordr.icdetector.models.HeuristicStatus
import com.alexisgordr.icdetector.storage.CellDbHelper
import com.alexisgordr.icdetector.utils.ExportUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

private const val HISTORY_UI_RECORD_LIMIT = 2_000

@Composable
@SuppressLint("LocalContextGetResourceValueCall")
fun HistoryPanel(
    dbHelper: CellDbHelper,
    // v2.10.4 — Opcional: la pestaña RADIO muestra datos en vivo del servicio si está conectado.
    service: com.alexisgordr.icdetector.service.MiniICService? = null,
    /** 3.0 — Pestaña inicial: `profile` abre Perfil local (acceso «Ver evaluaciones» de Ajustes). */
    initialTab: String? = null,
    onBack: () -> Unit
) {
    // 3.2.0 (#63) — The open tab is rememberSaveable: after a recreation the tab that launched a
    // file picker is composed again and receives the result (before: a 0-byte export, no message).
    var items by remember { mutableStateOf<List<HistoryRecord>>(emptyList()) }
    var totalRecordCount by remember { mutableIntStateOf(0) }
    var incidents by remember { mutableStateOf<List<IncidentRecord>>(emptyList()) }
    var showIncidents by rememberSaveable { mutableStateOf(false) }
    var showForensics by rememberSaveable { mutableStateOf(false) }
    var showTopology by rememberSaveable { mutableStateOf(false) }
    // v2.5 — Pestaña de geometría: grafo de handovers sobre las posiciones observadas por este
    // propio teléfono, sin mapas ni bases externas. Ver GeometryScreen.
    var showGeometry by rememberSaveable { mutableStateOf(false) }
    // v2.10.4 — Pestaña de contexto de radio. Ver RadioScreen.
    var showRadio by rememberSaveable { mutableStateOf(false) }
    // 3.0 — Pestaña Perfil local: evaluaciones guardadas del perfil local (LocalProfileHistoryPanel).
    // Visible con la opción experimental activada, que controla lo que se muestra del perfil.
    var showProfile by rememberSaveable { mutableStateOf(initialTab == "profile") }
    val historyContext = LocalContext.current
    val profileTabVisible = remember {
        showProfile || historyContext.getSharedPreferences("miniic_prefs", android.content.Context.MODE_PRIVATE)
            .getBoolean(com.alexisgordr.icdetector.core.profile.LocalProfileOption.PREF_KEY,
                com.alexisgordr.icdetector.core.profile.LocalProfileOption.DEFAULT_ENABLED)
    }
    var forensicCases by remember { mutableStateOf<List<ForensicCase>>(emptyList()) }
    var transitions by remember { mutableStateOf<List<CellTransitionSummary>>(emptyList()) }
    val showDeleteConfirm = remember { mutableStateOf(false) }
    // v2.3.3 — Borrar el historial es irreversible y no hay copia (allowBackup="false"). Durante
    // una campaña de meses, un toque de más al final de esta misma pantalla destruye el trabajo
    // entero, así que el diálogo exige escribir la palabra a mano.
    var deleteConfirmText by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            totalRecordCount = dbHelper.getRecordCount()
            items = dbHelper.getRecords(limit = HISTORY_UI_RECORD_LIMIT)
            incidents = dbHelper.getIncidents()
            forensicCases = dbHelper.getForensicCases()
            // v2.10.6 — Todas las rutas, sin el tope de 250. La lista es perezosa (LazyColumn):
            // solo se dibujan las filas visibles, así que miles de rutas no la ralentizan.
            transitions = dbHelper.getAllCellTransitions()
        }
    }

    LaunchedEffect(showForensics) {
        while (showForensics) {
            forensicCases = withContext(Dispatchers.IO) { dbHelper.getForensicCases() }
            delay(2_000L)
        }
    }

    LaunchedEffect(showTopology) {
        if (showTopology) transitions = withContext(Dispatchers.IO) { dbHelper.getAllCellTransitions() }
    }

    if (showDeleteConfirm.value) {
        // v2.10.6 — La palabra de confirmación sigue el idioma de la interfaz (DELETE / BORRAR).
        // Antes se comparaba siempre con «BORRAR» aunque la pantalla en inglés pidiera DELETE.
        val confirmWord = stringResource(R.string.delete_confirm_word)
        val deleteArmed = deleteConfirmText.trim().equals(confirmWord, ignoreCase = false)
        AlertDialog(
            onDismissRequest = { showDeleteConfirm.value = false; deleteConfirmText = "" },
            title = { Text(stringResource(R.string.history_delete_title), color = Color.White, fontFamily = FontFamily.Monospace) },
            text = {
                Column {
                    Text(
                        pluralStringResource(R.plurals.history_delete_warning_format, totalRecordCount, totalRecordCount),
                        color = Color(0xFF888888), fontFamily = FontFamily.Monospace
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(stringResource(R.string.history_delete_prompt, confirmWord), color = Color(0xFFCF6679), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    OutlinedTextField(
                        value = deleteConfirmText,
                        onValueChange = { deleteConfirmText = it },
                        singleLine = true,
                        textStyle = LocalTextStyle.current.copy(color = Color.White, fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = deleteArmed,
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            // v2.10.10 — Con el servicio activo, el borrado lo coordina el servicio
                            // para que su captura forense, episodios y cachés empiecen de cero.
                            val running = service
                            if (running != null) running.clearHistory() else dbHelper.clear()
                            withContext(Dispatchers.Main) {
                                items = emptyList()
                                totalRecordCount = 0
                                // v2.10.10 — También las listas de incidentes y casos forenses.
                                incidents = emptyList()
                                forensicCases = emptyList()
                                showDeleteConfirm.value = false
                                deleteConfirmText = ""
                            }
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFCF6679))
                ) {
                    Text(stringResource(R.string.delete_all), fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm.value = false; deleteConfirmText = "" }) {
                    Text(stringResource(R.string.cancel), color = Color.White, fontFamily = FontFamily.Monospace)
                }
            },
            containerColor = Color(0xFF111111)
        )
    }

    val groupedItems = remember(items) {
        val groups = mutableMapOf<String, MutableList<HistoryRecord>>()
        val orderedIdentities = mutableListOf<String>()
        items.forEach { record ->
            val identity = record.identityKey
            if (!groups.containsKey(identity)) {
                orderedIdentities.add(identity)
                groups[identity] = mutableListOf()
            }
            groups[identity]!!.add(record)
        }
        orderedIdentities.map { identity -> identity to groups[identity]!! }
    }

    var expandedCids by remember { mutableStateOf(setOf<String>()) }
    var antennaQuery by remember { mutableStateOf("") }
    var openDetailSection by remember { mutableStateOf<Map<String, AntennaSection>>(emptyMap()) }
    val filteredGroups = remember(groupedItems, antennaQuery) {
        val terms = antennaQuery.trim().lowercase().split(Regex("\\s+")).filter(String::isNotBlank)
        if (terms.isEmpty()) groupedItems else groupedItems.filter { (_, records) ->
            val searchable = records.flatMap { record ->
                listOf(record.cid, record.mcc, record.mnc, record.tac, record.pci?.toString(),
                    record.arfcn?.toString(), record.radio.name, record.netType)
            }.filterNotNull().joinToString(" ").lowercase()
            terms.all(searchable::contains)
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back), tint = Color.White)
            }
            Text(when {
                showForensics -> stringResource(R.string.history_title_forensics)
                showTopology -> stringResource(R.string.history_title_topology)
                showGeometry -> stringResource(R.string.history_title_geometry)
                showRadio -> stringResource(R.string.radio_title)
                showProfile -> stringResource(R.string.history_title_local_profile)
                showIncidents -> stringResource(R.string.history_title_incidents)
                else -> stringResource(R.string.history_title_antennas)
            }, color = Color(0xFF666666), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        }

        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // v2.10.4 — Una sola función fija qué pestaña está activa: al añadir RADIO había que
            // tocar las cinco lambdas a mano, y una olvidada deja dos pestañas activas a la vez.
            fun select(tab: String) {
                showIncidents = tab == "incidents"
                showForensics = tab == "forensics"
                showTopology = tab == "topology"
                showGeometry = tab == "geometry"
                showRadio = tab == "radio"
                showProfile = tab == "profile"
            }
            FilterChip(selected = !showIncidents && !showForensics && !showTopology && !showGeometry && !showRadio && !showProfile, onClick = { select("antennas") }, label = { Text(stringResource(R.string.tab_antennas)) })
            FilterChip(selected = showIncidents, onClick = { select("incidents") }, label = { Text(stringResource(R.string.tab_incidents)) })
            FilterChip(selected = showForensics, onClick = { select("forensics") }, label = { Text(stringResource(R.string.tab_forensics)) })
            FilterChip(selected = showTopology, onClick = { select("topology") }, label = { Text(stringResource(R.string.tab_topology)) })
            FilterChip(selected = showGeometry, onClick = { select("geometry") }, label = { Text(stringResource(R.string.tab_geometry)) })
            FilterChip(selected = showRadio, onClick = { select("radio") }, label = { Text(stringResource(R.string.tab_radio)) })
            if (profileTabVisible) {
                FilterChip(selected = showProfile, onClick = { select("profile") }, label = { Text(stringResource(R.string.tab_local_profile)) })
            }
        }

        if (showForensics) {
            ForensicCaseList(dbHelper, forensicCases, Modifier.fillMaxWidth().weight(1f)) { deletedId ->
                forensicCases = forensicCases.filterNot { it.id == deletedId }
            }
            return@Column
        }
        if (showIncidents) {
            IncidentList(dbHelper, incidents, Modifier.fillMaxWidth().weight(1f)) { deletedId ->
                incidents = incidents.filterNot { it.id == deletedId }
            }
            return@Column
        }
        if (showTopology) {
            TopologyPanel(dbHelper, transitions, Modifier.fillMaxWidth().weight(1f))
            return@Column
        }
        if (showGeometry) {
            GeometryScreen(dbHelper, Modifier.fillMaxWidth().weight(1f))
            return@Column
        }
        if (showRadio) {
            RadioPanel(dbHelper, service, Modifier.fillMaxWidth().weight(1f))
            return@Column
        }
        if (showProfile) {
            LocalProfileHistoryPanel(dbHelper, Modifier.fillMaxWidth().weight(1f)) { cellQuery ->
                // «Ver celda en Antenas»: la pestaña Antenas filtrada por esa identidad.
                antennaQuery = cellQuery
                showProfile = false
            }
            return@Column
        }

        if (totalRecordCount == 0) {
            Box(modifier = Modifier
                .fillMaxWidth()
                .weight(1f), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.empty_history), color = Color(0xFF444444), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            }
        } else {
            if (totalRecordCount > items.size) {
                Text(
                    stringResource(R.string.history_showing_recent_format, items.size, totalRecordCount),
                    color = Color(0xFF888888),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp
                )
            }
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val context = LocalContext.current
                // 3.2.1 (#69) — Idioma de la interfaz, leído de forma que siga los cambios de configuración.
                val exportEnglish = LocalConfiguration.current.locales[0].language != "es"
                // 3.1.0 — Recursos que siguen la configuración (idioma) para el plural del aviso.
                val resources = LocalResources.current
                val exportLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.CreateDocument("text/csv")
                ) { uri ->
                    uri?.let {
                        scope.launch {
                            // v2.3.3 — Export en streaming desde el cursor y con recuento
                            // verificado: ni se carga el historial entero en memoria ni se da por
                            // bueno un fichero truncado.
                            val result = withContext(Dispatchers.IO) {
                                ExportUtils.exportToCsv(
                                    context = context,
                                    uri = it,
                                    streamRecords = { emit -> dbHelper.forEachRecord(emit) }
                                )
                            }
                            result.fold(
                                onSuccess = { filas ->
                                    Toast.makeText(context, resources.getQuantityString(R.plurals.csv_exported_format, filas, filas), Toast.LENGTH_LONG).show()
                                },
                                onFailure = { error ->
                                    Toast.makeText(
                                        context,
                                        context.getString(
                                            R.string.export_failed_format,
                                            exportErrorText(error.message, exportEnglish) ?: context.getString(R.string.unknown_error)
                                        ),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            )
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = antennaQuery,
                    onValueChange = { antennaQuery = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.antenna_search_hint), fontSize = 10.sp) },
                    leadingIcon = { Icon(Icons.Default.Search, null, Modifier.size(18.dp)) },
                    trailingIcon = if (antennaQuery.isNotEmpty()) {{ IconButton(onClick = { antennaQuery = "" }) { Icon(Icons.Default.Close, stringResource(R.string.clear_search), Modifier.size(18.dp)) } }} else null,
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                    shape = RoundedCornerShape(8.dp)
                )
                TextButton(
                    onClick = {
                        val fileName = "icdetector_history_${System.currentTimeMillis()}.csv"
                        exportLauncher.launch(fileName)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFF4CAF50))
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.export_csv), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
                }
                if (antennaQuery.isNotBlank()) {
                    val suggestions = filteredGroups.take(5).map { (_, records) -> records.first() }
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        suggestions.forEach { record ->
                            SuggestionChip(
                                onClick = { antennaQuery = record.cid },
                                label = { Text("CID ${record.cid} · ${record.radio.name}", fontFamily = FontFamily.Monospace, fontSize = 9.sp) }
                            )
                        }
                        if (suggestions.isEmpty()) Text(stringResource(R.string.antenna_search_empty), color = Color(0xFF888888), fontSize = 10.sp)
                    }
                }
            }
            LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(filteredGroups, key = { it.first }) { (identity, records) ->
                    val isExpanded = expandedCids.contains(identity)
                    val first = records.first()
                    
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF111111)),
                        shape = RoundedCornerShape(4.dp),
                        onClick = {
                            expandedCids = if (isExpanded) expandedCids - identity else expandedCids + identity
                        }
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 6.dp)
                                ) {
                                    Text(
                                        "CELL ID: ${first.cid} · ${first.radio.name}",
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(stringResource(R.string.connections_format, records.size), color = Color(0xFF888888), fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                                }
                                Row(
                                    modifier = Modifier.wrapContentWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = if (isExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                        contentDescription = null,
                                        tint = Color(0xFF666666),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }

                            if (isExpanded) {
                                Spacer(Modifier.height(12.dp))
                                HorizontalDivider(color = Color(0xFF222222))
                                AntennaDetailAccordions(identity, records, transitions, openDetailSection[identity]) { section ->
                                    openDetailSection = if (openDetailSection[identity] == section) openDetailSection - identity
                                    else openDetailSection + (identity to section)
                                }
                            }
                        }
                    }
                }
            }

            // BOTÓN LIMPIAR AL FINAL
            if (items.isNotEmpty()) {
                OutlinedButton(
                    onClick = { showDeleteConfirm.value = true },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFCF6679)),
                    border = BorderStroke(1.dp, Color(0xFFCF6679).copy(alpha = 0.3f)),
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text(stringResource(R.string.clear_database), fontFamily = FontFamily.Monospace, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }

            AuthorSignature()
        }
    }
}

private enum class AntennaSection { GPS, HANDOVERS, TECHNICAL }

@Composable
private fun AntennaDetailAccordions(
    identity: String,
    records: List<HistoryRecord>,
    transitions: List<CellTransitionSummary>,
    open: AntennaSection?,
    onSelect: (AntennaSection) -> Unit
) {
    val routes = remember(identity, transitions) { transitions.filter { it.fromIdentity == identity || it.toIdentity == identity } }
    AntennaAccordionHeader(stringResource(R.string.antenna_gps), records.count { it.lat != null && it.lon != null }, open == AntennaSection.GPS) { onSelect(AntennaSection.GPS) }
    if (open == AntennaSection.GPS) {
        records.filter { it.lat != null && it.lon != null }.forEach { record ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(record.timestamp, color = Color(0xFFAAAAAA), fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                    // La precisión guardada acompaña a la posición; si no se guardó, se dice (no se supone).
                    val accuracy = RowProvenance.accuracyMeters(record.gpsAccuracyM)
                        ?.let { stringResource(R.string.antenna_gps_accuracy, it) } ?: stringResource(R.string.antenna_gps_accuracy_unknown)
                    Text("${"%.5f".format(java.util.Locale.ROOT, record.lat)}, ${"%.5f".format(java.util.Locale.ROOT, record.lon)} · $accuracy", color = Color(0xFF777777), fontSize = 9.sp, fontFamily = FontFamily.Monospace)
                }
                LocationButton(record.lat!!, record.lon!!, record.cid)
            }
        }
        if (records.none { it.lat != null && it.lon != null }) DetailText(stringResource(R.string.antenna_no_gps))
    }
    AntennaAccordionHeader(stringResource(R.string.antenna_handovers), routes.size, open == AntennaSection.HANDOVERS) { onSelect(AntennaSection.HANDOVERS) }
    if (open == AntennaSection.HANDOVERS) {
        routes.forEach { route ->
            val direction = if (route.fromIdentity == identity) "→ ${route.toIdentity}" else "← ${route.fromIdentity}"
            DetailText("$direction\n${route.observations}× · ${stringResource(R.string.route_trust_label)} ${(route.trustRatio * 100).toInt()}% · ${routeStatusLabel(route)} · ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(route.lastSeenMs))}")
        }
        if (routes.isEmpty()) DetailText(stringResource(R.string.antenna_no_handovers))
    }
    AntennaAccordionHeader(stringResource(R.string.antenna_technical), records.size, open == AntennaSection.TECHNICAL) { onSelect(AntennaSection.TECHNICAL) }
    if (open == AntennaSection.TECHNICAL) {
        val latest = records.first()
        val oldest = records.last()
        DetailText("CID ${latest.cid} · MCC/MNC ${latest.mcc}/${latest.mnc} · TAC ${latest.tac}\n${latest.radio.name} · PCI ${latest.pci ?: "N/A"} · ARFCN ${latest.arfcn ?: "N/A"}\n${latest.dbm} dBm · RSRQ ${latest.rsrq ?: "N/A"} · SINR ${latest.sinr ?: "N/A"} · TA ${latest.timingAdvance ?: "N/A"} ${latest.timingAdvanceUnit.name}\nscore ${latest.score}% · ${stringResource(R.string.antenna_anomaly_label)} ${"%.1f".format(java.util.Locale.ROOT, latest.anomalyConfidence)}%\n${records.size} ${stringResource(R.string.antenna_samples_label)} · ${oldest.timestamp} — ${latest.timestamp}")
        val notEvaluated = when (val n = RowProvenance.notEvaluated(latest.notEvaluatedHeuristics)) {
            RowProvenance.NotEvaluated.Unknown -> stringResource(R.string.antenna_not_evaluated_unknown)
            RowProvenance.NotEvaluated.None -> stringResource(R.string.antenna_not_evaluated_none)
            // 3.2.1 (#69) — Los códigos se guardan en castellano; con la interfaz en inglés se muestran en inglés.
            is RowProvenance.NotEvaluated.Rules -> stringResource(
                R.string.antenna_not_evaluated_rules,
                com.alexisgordr.icdetector.core.AbstentionCodeEnglish.display(
                    n.ids, english = LocalConfiguration.current.locales[0].language != "es"
                ).joinToString(", ")
            )
        }
        val notStored = stringResource(R.string.antenna_not_stored)
        DetailText(notEvaluated + "\n" + stringResource(R.string.antenna_row_origin, latest.locationMode ?: notStored, latest.appVersion ?: notStored))
    }
}

@Composable
private fun AntennaAccordionHeader(title: String, count: Int, expanded: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Text(title, Modifier.weight(1f), color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Text(count.toString(), color = Color(0xFF777777), fontFamily = FontFamily.Monospace)
        Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null, tint = Color(0xFF777777))
    }
}

@Composable
private fun DetailText(text: String) {
    Text(text, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), color = Color(0xFF999999), fontFamily = FontFamily.Monospace, fontSize = 9.sp, lineHeight = 13.sp)
}

@Composable
@SuppressLint("LocalContextGetResourceValueCall")
private fun TopologyPanel(
    dbHelper: CellDbHelper,
    transitions: List<CellTransitionSummary>,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    // 3.2.1 (#69) — Idioma de la interfaz, leído de forma que siga los cambios de configuración.
    val exportEnglish = LocalConfiguration.current.locales[0].language != "es"
    val scope = rememberCoroutineScope()
    var confirmExport by remember { mutableStateOf(false) }
    var exportMessage by remember { mutableStateOf<String?>(null) }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) scope.launch {
            exportMessage = context.getString(R.string.topology_exporting)
            val result = withContext(Dispatchers.IO) {
                // v2.10.6 — Exporta todas las rutas guardadas (antes, como mucho 250).
                ExportUtils.cleaningUp(context, uri) { TopologyExporter.export(context, dbHelper.getAllCellTransitions(), uri) }
            }
            exportMessage = if (result.isSuccess) context.getString(R.string.topology_exported) else
                context.getString(R.string.export_error_format, exportErrorText(result.exceptionOrNull()?.message, exportEnglish).toString())
        }
    }
    val stableSiteExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if(uri!=null) scope.launch {
            exportMessage=context.getString(R.string.stable_site_exporting)
            val result=withContext(Dispatchers.IO){ExportUtils.cleaningUp(context,uri){StableSiteExporter.export(context,dbHelper,uri)}}
            exportMessage=if(result.isSuccess)context.getString(R.string.stable_site_exported) else context.getString(R.string.export_error_format, exportErrorText(result.exceptionOrNull()?.message, exportEnglish).toString())
        }
    }
    if (confirmExport) AlertDialog(
        onDismissRequest = { confirmExport = false },
        title = { Text(stringResource(R.string.export_topology_title)) },
        text = { Text(stringResource(R.string.topology_export_privacy_warning)) },
        confirmButton = { TextButton(onClick = {
            confirmExport = false
            exportLauncher.launch("ICD-topology-${System.currentTimeMillis()}.zip")
        }) { Text(stringResource(R.string.export)) } },
        dismissButton = { TextButton(onClick = { confirmExport = false }) { Text(stringResource(R.string.cancel)) } }
    )
    // 3.0 — Aviso de privacidad antes de exportar Stable-Site, como en topología y Geometry: las claves
    // de sitio son hashes deterministas sin sal y pueden asociarse a una zona aproximada.
    var confirmStableSiteExport by remember { mutableStateOf(false) }
    if (confirmStableSiteExport) AlertDialog(
        onDismissRequest = { confirmStableSiteExport = false },
        title = { Text(stringResource(R.string.export_stable_site_title)) },
        text = { Text(stringResource(R.string.stable_site_export_privacy_warning)) },
        confirmButton = { TextButton(onClick = {
            confirmStableSiteExport = false
            stableSiteExportLauncher.launch("ICD-stable-site-${System.currentTimeMillis()}.zip")
        }) { Text(stringResource(R.string.export)) } },
        dismissButton = { TextButton(onClick = { confirmStableSiteExport = false }) { Text(stringResource(R.string.cancel)) } }
    )
    // 3.0 — Consulta de Stable-Site integrada en Topología (StableSitePanel); la flecha vuelve aquí.
    var showStableSite by rememberSaveable { mutableStateOf(false) }
    if (showStableSite) {
        StableSitePanel(dbHelper, modifier) { showStableSite = false }
        return
    }
    // 3.0 — Detalle de una ruta (datos de la ruta y sus episodios Stable-Site, paginados por sitio).
    var selectedRoute by remember { mutableStateOf<CellTransitionSummary?>(null) }
    selectedRoute?.let { route ->
        RouteDetailPanel(dbHelper, route, routeStatusLabel(route), modifier) { selectedRoute = null }
        return
    }
    var filter by remember { mutableStateOf("ALL") }
    val visible = remember(transitions, filter) {
        when (filter) {
            "TRUSTED" -> transitions.filter { it.trustedObservations > 0 }
            // 3.0 (UI2) — REVISAR = algún FAILED registrado (ver RouteReview). N/A solo no cuenta.
            "REVIEW" -> transitions.filter { com.alexisgordr.icdetector.core.RouteReview.needsReview(it) }
            else -> transitions
        }.sortedWith(compareByDescending<CellTransitionSummary> { it.observations }.thenByDescending { it.lastSeenMs })
    }
    val uniqueCells = remember(transitions) {
        transitions.flatMap { listOf(it.fromIdentity, it.toIdentity) }.toSet().size
    }
    val totalHandovers = transitions.sumOf { it.observations }
    val trustedRoutes = transitions.count { it.trustedObservations > 0 }
    // 3.1.2 — Cuántas rutas hay en cada filtro, delante de su nombre (los mismos criterios que `visible`).
    val reviewRoutes = remember(transitions) { transitions.count { com.alexisgordr.icdetector.core.RouteReview.needsReview(it) } }

    Column(modifier) {
        Text(
            stringResource(R.string.topology_header),
            color = Color(0xFF777777), fontFamily = FontFamily.Monospace, fontSize = 9.sp
        )
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TopologyMetric(stringResource(R.string.topology_metric_cells), uniqueCells.toString(), Modifier.weight(1f))
            TopologyMetric(stringResource(R.string.routes), transitions.size.toString(), Modifier.weight(1f))
            TopologyMetric(stringResource(R.string.topology_metric_handovers), totalHandovers.toString(), Modifier.weight(1f))
            TopologyMetric(stringResource(R.string.topology_metric_trusted), trustedRoutes.toString(), Modifier.weight(1f))
        }
        Spacer(Modifier.height(4.dp))
        // «Aprendida» es un criterio de movilidad (H16 con GPS preciso), no una prueba de legitimidad.
        Text(
            stringResource(R.string.topology_learned_note),
            color = Color(0xFF666666), fontFamily = FontFamily.Monospace, fontSize = 8.sp
        )
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(filter == "ALL", { filter = "ALL" }, label = {
                Text(stringResource(R.string.filter_count_format, transitions.size, stringResource(R.string.filter_all)))
            })
            FilterChip(filter == "TRUSTED", { filter = "TRUSTED" }, label = {
                Text(stringResource(R.string.filter_count_format, trustedRoutes, stringResource(R.string.filter_learned)))
            })
            FilterChip(filter == "REVIEW", { filter = "REVIEW" }, label = {
                Text(stringResource(R.string.filter_count_format, reviewRoutes, stringResource(R.string.filter_review)))
            })
        }
        if (filter == "REVIEW") {
            Text(stringResource(R.string.route_review_note), color = Color(0xFF666666), fontFamily = FontFamily.Monospace, fontSize = 8.sp)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(
                onClick = { confirmExport = true },
                enabled = transitions.isNotEmpty(),
                colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFF4CAF50))
            ) {
                Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.export_topology), fontFamily = FontFamily.Monospace, fontSize = 9.sp)
            }
            TextButton(
                onClick = { confirmStableSiteExport = true },
                colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFF80CBC4))
            ) {
                Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.export_stable_site), fontFamily = FontFamily.Monospace, fontSize = 9.sp)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(
                onClick = { showStableSite = true },
                colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFF80CBC4))
            ) {
                Text(stringResource(R.string.view_stable_site), fontFamily = FontFamily.Monospace, fontSize = 9.sp)
            }
        }
        exportMessage?.let {
            Text(it, color = Color(0xFF80CBC4), fontFamily = FontFamily.Monospace, fontSize = 8.sp)
        }
        Spacer(Modifier.height(6.dp))

        if (transitions.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(R.string.topology_empty),
                    color = Color(0xFF555555), fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp, lineHeight = 16.sp
                )
            }
        } else if (visible.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.no_routes_filter), color = Color(0xFF555555), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(visible, key = { "${it.fromIdentity}>${it.toIdentity}" }) { route ->
                    TopologyRouteCard(route) { selectedRoute = route }
                }
            }
        }
    }
}

@Composable
private fun TopologyMetric(label: String, value: String, modifier: Modifier = Modifier) {
    // 3.1.4 (#50) — Como GeometryMetric: etiqueta en dos líneas si no cabe y la misma altura en la fila.
    Surface(modifier.fillMaxHeight(), color = Color(0xFF111111), shape = RoundedCornerShape(3.dp)) {
        Column(Modifier.padding(horizontal = 6.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, color = Color.White, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(label, color = Color(0xFF666666), fontFamily = FontFamily.Monospace, fontSize = 7.sp,
                maxLines = 2, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun TopologyRouteCard(route: CellTransitionSummary, onOpen: () -> Unit) {
    // 3.0 — Al pulsar la tarjeta se abre su detalle (RouteDetailPanel).
    val statusText = routeStatusLabel(route)
    val statusColor = when (com.alexisgordr.icdetector.core.RouteReview.current(route)) {
        com.alexisgordr.icdetector.core.RouteReview.Current.COHERENT -> Color(0xFF4CAF50)
        com.alexisgordr.icdetector.core.RouteReview.Current.FAILED -> Color(0xFFCF6679)
        com.alexisgordr.icdetector.core.RouteReview.Current.NOT_EVALUATED,
        com.alexisgordr.icdetector.core.RouteReview.Current.NO_HANDOVER_OBSERVED -> Color(0xFF888888)
    }
    val details = routeStatusDetails(route)
    val lastSeen = remember(route.lastSeenMs) {
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
            .format(java.util.Date(route.lastSeenMs))
    }
    Card(
        onClick = onOpen,
        colors = CardDefaults.cardColors(containerColor = Color(0xFF111111)),
        border = BorderStroke(1.dp, statusColor.copy(alpha = 0.45f)),
        shape = RoundedCornerShape(4.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(11.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.handover_route), color = Color(0xFF777777), fontFamily = FontFamily.Monospace, fontSize = 8.sp)
                Text(statusText, color = statusColor, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 9.sp)
            }
            Text(
                "${topologyIdentityLabel(route.fromIdentity)}  →  ${topologyIdentityLabel(route.toIdentity)}",
                color = Color.White, fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold, fontSize = 10.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            LinearProgressIndicator(
                progress = { route.trustRatio.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(3.dp),
                color = Color(0xFF4CAF50),
                trackColor = Color(0xFF252525)
            )
            AdaptiveSplitRow(
                start = {
                    Text(
                        stringResource(R.string.topology_route_counts_format, route.observations, route.trustedObservations),
                        color = Color(0xFF999999), fontFamily = FontFamily.Monospace, fontSize = 8.sp
                    )
                },
                end = { Text(lastSeen, color = Color(0xFF666666), fontFamily = FontFamily.Monospace, fontSize = 8.sp) }
            )
            // 3.0 (UI2) — Motivo del N/A, último evaluado (si no es la lectura actual) y fallos.
            details.forEach { line ->
                Text(line, color = Color(0xFF888888), fontFamily = FontFamily.Monospace, fontSize = 8.sp)
            }
        }
    }
}

// v2.10.6 — Etiquetas localizadas de estados que antes se mostraban con `.name` (VERIFIED,
// PASSED, READY…). Solo cambian lo que se ve: el almacenamiento y las exportaciones siguen
// usando el nombre del enum.

/**
 * 3.0 (UI2) — Estado de la ÚLTIMA OBSERVACIÓN de una ruta (H16), igual en tarjeta, detalle y
 * antena. N/A se muestra SIN EVALUAR, nunca APRENDIENDO; sin ningún handover observado (ruta
 * creada solo por viajes) no hay lectura que mostrar.
 */
@Composable
internal fun routeStatusLabel(route: CellTransitionSummary): String = stringResource(
    when (com.alexisgordr.icdetector.core.RouteReview.current(route)) {
        com.alexisgordr.icdetector.core.RouteReview.Current.COHERENT -> R.string.coherent
        com.alexisgordr.icdetector.core.RouteReview.Current.FAILED -> R.string.review
        com.alexisgordr.icdetector.core.RouteReview.Current.NOT_EVALUATED -> R.string.route_not_evaluated
        com.alexisgordr.icdetector.core.RouteReview.Current.NO_HANDOVER_OBSERVED -> R.string.route_no_handover
    }
)

/**
 * 3.0 (UI2) — Líneas de detalle de una ruta: motivo del N/A (si se guardó), el último resultado
 * evaluado cuando NO es la lectura actual, con su fecha, y lo que se sabe de sus fallos.
 */
@Composable
internal fun routeStatusDetails(route: CellTransitionSummary): List<String> {
    val englishUi = LocalConfiguration.current.locales[0].language != "es"
    val date = { ms: Long -> DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ms)) }
    val lines = mutableListOf<String>()
    if (com.alexisgordr.icdetector.core.RouteReview.current(route) == com.alexisgordr.icdetector.core.RouteReview.Current.NOT_EVALUATED) {
        route.lastExplanation?.let { lines += stringResource(R.string.route_not_evaluated_reason, if (englishUi) localizeTerminalLine(it) else it) }
    }
    com.alexisgordr.icdetector.core.RouteReview.previousEvaluated(route)?.let { (status, at) ->
        val label = stringResource(if (status == HeuristicStatus.PASSED) R.string.coherent else R.string.review)
        lines += stringResource(R.string.route_last_evaluated, label, date(at))
    }
    lines += when (val f = com.alexisgordr.icdetector.core.RouteReview.failures(route)) {
        is com.alexisgordr.icdetector.core.RouteReview.Failures.Complete -> stringResource(R.string.route_failures_complete, f.count)
        is com.alexisgordr.icdetector.core.RouteReview.Failures.AtLeast -> stringResource(R.string.route_failures_at_least, f.since + 1, f.since)
        is com.alexisgordr.icdetector.core.RouteReview.Failures.UnknownBefore -> stringResource(R.string.route_failures_unknown, f.since)
    }
    return lines
}

/** Estado de un caso forense. */
@Composable
private fun forensicStateLabel(state: ForensicCaseState): String = stringResource(
    when (state) {
        ForensicCaseState.CAPTURING -> R.string.forensic_state_capturing
        ForensicCaseState.POST_CAPTURE -> R.string.forensic_state_post_capture
        ForensicCaseState.READY -> R.string.forensic_state_ready
        ForensicCaseState.INTERRUPTED -> R.string.forensic_state_interrupted
    }
)

/** Convierte MCC-MNC-TAC-CID-RADIO a una etiqueta compacta sin perder la identidad completa. */
private fun topologyIdentityLabel(identity: String): String {
    val parts = identity.split('-')
    if (parts.size < 5) return identity
    val radio = parts.last()
    val cid = parts.subList(3, parts.lastIndex).joinToString("-")
    return "CID $cid · $radio · ${parts[0]}/${parts[1]} · TAC ${parts[2]}"
}

@Composable
private fun TypedDeleteDialog(
    title: String,
    description: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    var confirmation by remember { mutableStateOf("") }
    // v2.10.6 — Misma palabra localizada que el borrado del historial (DELETE / BORRAR).
    val confirmWord = stringResource(R.string.delete_confirm_word)
    val armed = confirmation == confirmWord
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontFamily = FontFamily.Monospace) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(description, color = Color(0xFFAAAAAA), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                Text(stringResource(R.string.delete_type_prompt, confirmWord), color = Color(0xFFCF6679), fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                OutlinedTextField(
                    value = confirmation,
                    onValueChange = { confirmation = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace)
                )
            }
        },
        confirmButton = {
            TextButton(enabled = armed, onClick = onConfirm) {
                Text(stringResource(R.string.delete), color = if (armed) Color(0xFFCF6679) else Color(0xFF555555))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        containerColor = Color(0xFF111111)
    )
}

@Composable
@SuppressLint("LocalContextGetResourceValueCall")
private fun ForensicCaseList(
    dbHelper: CellDbHelper,
    cases: List<ForensicCase>,
    modifier: Modifier = Modifier,
    onDeleted: (Long) -> Unit
) {
    val context = LocalContext.current
    // 3.2.1 (#69) — Idioma de la interfaz, leído de forma que siga los cambios de configuración.
    val exportEnglish = LocalConfiguration.current.locales[0].language != "es"
    val scope = rememberCoroutineScope()
    // 3.2.0 (#63) — The id, saveable: the case object did not survive a recreation and the export
    // then did nothing with the file already created.
    var selectedForExportId by rememberSaveable { mutableStateOf<Long?>(null) }
    var confirmExport by remember { mutableStateOf(false) }
    var exportMessage by remember { mutableStateOf<String?>(null) }
    var selectedForDelete by remember { mutableStateOf<ForensicCase?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val selectedId = selectedForExportId
        if (uri != null && selectedId != null) scope.launch {
            // After a recreation the list may not be loaded yet: read the case by its id.
            val selected = cases.firstOrNull { it.id == selectedId } ?: withContext(Dispatchers.IO) {
                runCatching { dbHelper.getForensicCases().firstOrNull { it.id == selectedId } }.getOrNull()
            }
            if (selected == null) {
                withContext(Dispatchers.IO) { ExportUtils.removeIfEmpty(context, uri) }
                exportMessage = context.getString(R.string.export_empty_removed)
                return@launch
            }
            exportMessage = context.getString(R.string.forensic_exporting_format, selected.caseCode)
            val result = withContext(Dispatchers.IO) { ExportUtils.cleaningUp(context, uri) { ForensicExporter.export(context, dbHelper, selected, uri) } }
            exportMessage = if (result.isSuccess) context.getString(R.string.forensic_exported) else context.getString(R.string.export_error_format, exportErrorText(result.exceptionOrNull()?.message, exportEnglish).toString())
        }
    }
    if (confirmExport) AlertDialog(
        onDismissRequest = { confirmExport = false },
        title = { Text(stringResource(R.string.export_forensic_title)) },
        text = { Text(stringResource(R.string.forensic_privacy_warning)) },
        confirmButton = { TextButton(onClick = {
            confirmExport = false
            cases.firstOrNull { it.id == selectedForExportId }?.let { launcher.launch("${it.caseCode}.zip") }
        }) { Text(stringResource(R.string.export)) } },
        dismissButton = { TextButton(onClick = { confirmExport = false }) { Text(stringResource(R.string.cancel)) } }
    )
    selectedForDelete?.let { selected ->
        TypedDeleteDialog(
            title = stringResource(R.string.delete_forensic_title),
            description = stringResource(R.string.delete_forensic_description, selected.caseCode),
            onDismiss = { selectedForDelete = null },
            onConfirm = {
                scope.launch {
                    val deleted = withContext(Dispatchers.IO) { dbHelper.deleteForensicCase(selected.id) }
                    if (deleted) onDeleted(selected.id)
                    selectedForDelete = null
                }
            }
        )
    }
    Column(modifier) {
        Text(
            stringResource(R.string.forensic_window_note),
            color = Color(0xFF777777), fontFamily = FontFamily.Monospace, fontSize = 9.sp,
            modifier = Modifier.padding(bottom = 8.dp)
        )
        exportMessage?.let { Text(it, color = Color(0xFF80CBC4), fontFamily = FontFamily.Monospace, fontSize = 9.sp) }
        if (cases.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.no_forensic_cases), color = Color(0xFF555555), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
        } else LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(cases, key = { it.id }) { fc ->
                val color = when (fc.state) {
                    ForensicCaseState.CAPTURING -> Color(0xFFCF6679)
                    ForensicCaseState.POST_CAPTURE -> Color(0xFFFFA000)
                    ForensicCaseState.READY -> Color(0xFF4CAF50)
                    ForensicCaseState.INTERRUPTED -> Color(0xFF888888)
                }
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF111111)), border = BorderStroke(1.dp, color.copy(alpha=.55f))) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(fc.caseCode, color = Color.White, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                            Text(forensicStateLabel(fc.state), color = color, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 9.sp)
                        }
                        Text(stringResource(R.string.forensic_phase_format, fc.highestPhase, fc.sampleCount), color = Color(0xFFAAAAAA), fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                        if (fc.origin == ForensicCaseOrigin.TRUST_CONTRADICTION) {
                            Text(
                                stringResource(R.string.forensic_trust_contradiction),
                                color = Color(0xFF42A5F5),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text("${fc.createdAt} → ${fc.closedAt ?: stringResource(R.string.case_in_progress)}", color = Color(0xFF777777), fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                        if (fc.state == ForensicCaseState.READY || fc.state == ForensicCaseState.INTERRUPTED) {
                            OutlinedButton(onClick = {
                                selectedForExportId = fc.id
                                confirmExport = true
                            }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(4.dp)) {
                                Icon(Icons.Default.Share, null, Modifier.size(14.dp)); Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.export_forensic_case), fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                            }
                            OutlinedButton(
                                onClick = { selectedForDelete = fc },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFCF6679)),
                                border = BorderStroke(1.dp, Color(0xFFCF6679).copy(alpha = .45f)),
                                shape = RoundedCornerShape(4.dp)
                            ) {
                                Icon(Icons.Default.Delete, null, Modifier.size(14.dp)); Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.delete_forensic_case), fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                            }
                        } else Text(stringResource(R.string.automatic_capture_running), color = color, fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun IncidentList(
    dbHelper: CellDbHelper,
    incidents: List<IncidentRecord>,
    modifier: Modifier = Modifier,
    onDeleted: (Long) -> Unit
) {
    val scope = rememberCoroutineScope()
    var selectedForDelete by remember { mutableStateOf<IncidentRecord?>(null) }
    selectedForDelete?.let { selected ->
        TypedDeleteDialog(
            title = stringResource(R.string.delete_incident_title),
            description = stringResource(R.string.delete_incident_description, selected.cid),
            onDismiss = { selectedForDelete = null },
            onConfirm = {
                scope.launch {
                    val deleted = withContext(Dispatchers.IO) { dbHelper.deleteIncident(selected.id) }
                    if (deleted) onDeleted(selected.id)
                    selectedForDelete = null
                }
            }
        )
    }
    if (incidents.isEmpty()) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.no_incidents), color = Color(0xFF555555), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
        }
        return
    }
    LazyColumn(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(incidents, key = { it.id }) { incident ->
            var expanded by remember(incident.id) { mutableStateOf(false) }
            val stateColor = when (incident.state) {
                IncidentState.CONFIRMED -> Color(0xFFCF6679)
                IncidentState.OBSERVING -> Color(0xFFFFA000)
                IncidentState.RECOVERED -> Color(0xFF4CAF50)
                IncidentState.INTERRUPTED -> Color(0xFF888888)
            }
            Card(
                onClick = { expanded = !expanded },
                colors = CardDefaults.cardColors(containerColor = Color(0xFF111111)),
                border = BorderStroke(1.dp, stateColor.copy(alpha = 0.55f)),
                shape = RoundedCornerShape(4.dp)
            ) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("CID ${incident.cid} · ${incident.radio.name}", color = Color.White, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                        val stateLabel = when (incident.state) {
                            com.alexisgordr.icdetector.models.IncidentState.OBSERVING -> stringResource(R.string.incident_observing)
                            com.alexisgordr.icdetector.models.IncidentState.CONFIRMED -> stringResource(R.string.incident_confirmed)
                            com.alexisgordr.icdetector.models.IncidentState.RECOVERED -> stringResource(R.string.incident_recovered)
                            com.alexisgordr.icdetector.models.IncidentState.INTERRUPTED -> stringResource(R.string.incident_interrupted)
                        }
                        Text("${incident.highestPhase}/${incident.requiredPhases} $stateLabel", color = stateColor, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                    }
                    Text("${incident.startedAt} → ${incident.endedAt ?: stringResource(R.string.case_in_progress)}", color = Color(0xFF777777), fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                    Text(stringResource(R.string.score_confidence_format, incident.score, String.format(java.util.Locale.ROOT, "%.1f", incident.anomalyConfidence)), color = Color(0xFFAAAAAA), fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                    if (expanded) {
                        HorizontalDivider(color = Color(0xFF222222))
                        // v2.10.8 — El motivo se guarda en castellano (dato del dataset, incluido el
                        // prefijo [sub-umbral]); con la interfaz en inglés se traduce solo al mostrarlo.
                        val englishUi = LocalConfiguration.current.locales[0].language != "es"
                        Text(
                            if (englishUi) localizeTerminalLine(incident.reason) else incident.reason,
                            color = Color(0xFFCCCCCC), fontFamily = FontFamily.Monospace, fontSize = 9.sp
                        )
                        Text(incident.heuristicSnapshot, color = Color(0xFF777777), fontFamily = FontFamily.Monospace, fontSize = 8.sp)
                        if (incident.endedAt != null) {
                            OutlinedButton(
                                onClick = { selectedForDelete = incident },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFCF6679)),
                                border = BorderStroke(1.dp, Color(0xFFCF6679).copy(alpha = .45f)),
                                shape = RoundedCornerShape(4.dp)
                            ) {
                                Icon(Icons.Default.Delete, null, Modifier.size(14.dp)); Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.delete_incident), fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 3.0 (UI1) — Estado del panel de estadísticas. */
private sealed interface IntelState {
    data object Loading : IntelState
    data object Empty : IntelState
    data object Failed : IntelState
    data class Ready(val stats: com.alexisgordr.icdetector.storage.IntelStats) : IntelState
}

@Composable
fun IntelPanel(dbHelper: CellDbHelper) {
    // 3.0 (UI1) — Cifras agregadas en SQL, en IO. Antes se leía el historial entero y se agrupaba
    // en Compose. Salir de la pantalla cancela la corrutina; la cancelación no es un error.
    var state by remember { mutableStateOf<IntelState>(IntelState.Loading) }
    LaunchedEffect(dbHelper) {
        state = IntelState.Loading
        state = try {
            withContext(Dispatchers.IO) {
                val stats = dbHelper.getIntelStats(checkpoint = { ensureActive() })
                if (stats == null) IntelState.Empty else IntelState.Ready(stats)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            IntelState.Failed
        }
    }

    val message = when (state) {
        IntelState.Loading -> stringResource(R.string.intel_loading)
        IntelState.Empty -> stringResource(R.string.no_data_yet)
        IntelState.Failed -> stringResource(R.string.intel_load_error)
        is IntelState.Ready -> null
    }
    if (message != null) {
        Box(modifier = Modifier.fillMaxWidth().padding(16.dp),
            contentAlignment = Alignment.Center) {
            Text(message, color = if (state == IntelState.Failed) Color(0xFFCF6679) else Color(0xFF444444),
                fontFamily = FontFamily.Monospace, fontSize = 11.sp)
        }
        return
    }
    val stats = (state as IntelState.Ready).stats

    val totalCells = stats.cells
    val totalObservations = stats.observations
    val avgScore = stats.averageScore
    // Puntuación baja (< umbral) en alguna observación: NO es una alarma confirmada.
    val lowScoreCells = stats.lowScoreCells
    val recordsWithGps = stats.observationsWithGps
    val mostSeenCell = stats.mostSeen
    // Celdas con algún motivo guardado (no limpio, no sub-umbral). Incluye alarmas aún en
    // confirmación: no son solo alarmas confirmadas, de ahí la etiqueta «CON MOTIVO».
    val cellsWithReason = stats.cellsWithReason
    val networkTypes = stats.networkTypes
    val dateFrom = stats.dateFrom ?: "N/A"
    val dateTo = stats.dateTo ?: "N/A"

    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp)
    ) {
        HorizontalDivider(color = Color(0xFF1A1A1A))
        Spacer(Modifier.height(8.dp))

        Text(
            stringResource(R.string.intel_title),
            color = Color(0xFF555555),
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold
        )

        Spacer(Modifier.height(8.dp))

        // Grid 2x3 uniforme
        Row(modifier = Modifier.fillMaxWidth()) {
            IntelCell(Modifier.weight(1f), stringResource(R.string.intel_cells), totalCells.toString())
            IntelCell(Modifier.weight(1f), stringResource(R.string.intel_connections), totalObservations.toString())
            IntelCell(Modifier.weight(1f), stringResource(R.string.intel_avg_score), String.format(java.util.Locale.ROOT, "%.1f%%", avgScore))
        }

        Spacer(Modifier.height(6.dp))
        HorizontalDivider(color = Color(0xFF1A1A1A))
        Spacer(Modifier.height(6.dp))

        // 3.1.0 — Sin verificación externa: ya no hay contadores de registradas / sin registro.
        Row(modifier = Modifier.fillMaxWidth()) {
            IntelCell(
                Modifier.weight(1f), stringResource(R.string.intel_suspicious, com.alexisgordr.icdetector.core.ScoreThreshold.SUSPICIOUS_BELOW), lowScoreCells.toString(),
                if (lowScoreCells > 0) Color(0xFFCF6679) else Color(0xFF4CAF50)
            )
            IntelCell(Modifier.weight(1f), stringResource(R.string.intel_with_gps), recordsWithGps.toString())
            IntelCell(
                Modifier.weight(1f), stringResource(R.string.intel_anomalies), cellsWithReason.toString(),
                if (cellsWithReason > 0) Color(0xFFFFA000) else Color(0xFF4CAF50)
            )
        }

        Spacer(Modifier.height(6.dp))
        HorizontalDivider(color = Color(0xFF1A1A1A))
        Spacer(Modifier.height(6.dp))

        Row(modifier = Modifier.fillMaxWidth()) {
            // Período en 2 líneas para que no se corte
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(stringResource(R.string.period), color = Color(0xFF555555), fontSize = 7.sp,
                    fontFamily = FontFamily.Monospace)
                Text(dateFrom, color = Color.White, fontSize = 8.sp,
                    fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                Text(dateTo, color = Color(0xFF888888), fontSize = 8.sp,
                    fontFamily = FontFamily.Monospace)
            }
        }

        Spacer(Modifier.height(6.dp))
        HorizontalDivider(color = Color(0xFF1A1A1A))
        Spacer(Modifier.height(6.dp))

        // MÁS VISTA — fila completa centrada
        mostSeenCell?.let { (cid, seen) ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.most_seen), color = Color(0xFF555555),
                    fontSize = 8.sp, fontFamily = FontFamily.Monospace)
                Text(cid, color = Color.White,
                    fontSize = 9.sp, fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold)
                Text("${seen}x", color = Color(0xFF4CAF50),
                    fontSize = 9.sp, fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(6.dp))
            HorizontalDivider(color = Color(0xFF1A1A1A))
            Spacer(Modifier.height(6.dp))
        }

        // REDES
        if (networkTypes.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.networks), color = Color(0xFF555555),
                    fontSize = 8.sp, fontFamily = FontFamily.Monospace)
                networkTypes.forEach { (type, count) ->
                    Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(type ?: "?", color = Color(0xFF888888),
                            fontSize = 8.sp, fontFamily = FontFamily.Monospace)
                        Text(":$count", color = Color.White,
                            fontSize = 8.sp, fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun IntelCell(
    modifier: Modifier = Modifier,
    label: String,
    value: String,
    valueColor: Color = Color.White
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(label, color = Color(0xFF555555), fontSize = 7.sp,
            fontFamily = FontFamily.Monospace)
        Text(value, color = valueColor, fontSize = 11.sp,
            fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
    }
}
