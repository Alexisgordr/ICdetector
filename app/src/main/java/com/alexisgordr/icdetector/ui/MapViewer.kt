package com.alexisgordr.icdetector.ui

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Map
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.alexisgordr.icdetector.R
import com.alexisgordr.icdetector.core.MapLink
import androidx.core.net.toUri

/**
 * Map button of a history row.
 *
 * 3.2.0 — It used to open the OpenStreetMap website at once with the full-precision position in
 * the URL: one stray tap handed a stored position (home, usually) to a third-party server and to the
 * browser history, the only place in the app where a position left it without a warning. Now it
 * asks first and offers a map app on the phone (a `geo:` link, no request made by this app) before
 * the website.
 */
@Composable
fun LocationButton(lat: Double?, lon: Double?, cellId: String) {
    // Si no hay coordenadas válidas, no mostrar nada
    if (!MapLink.valid(lat, lon)) return

    val context = LocalContext.current
    var asking by remember { mutableStateOf(false) }
    val noMapApp = stringResource(R.string.map_open_no_app)

    IconButton(
        onClick = { asking = true },
        modifier = Modifier.size(32.dp)
    ) {
        Icon(
            Icons.Default.Map,
            contentDescription = stringResource(R.string.openstreetmap_location),
            tint = Color(0xFF4CAF50),
            modifier = Modifier.size(18.dp)
        )
    }

    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text(stringResource(R.string.map_open_title)) },
            text = { Text(stringResource(R.string.map_open_body)) },
            confirmButton = {
                TextButton(onClick = {
                    asking = false
                    // Sin app de mapas instalada, startActivity lanza: se avisa en vez de cerrar la app.
                    val opened = MapLink.geoUri(lat, lon)?.let { geo ->
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, geo.toUri())) }.isSuccess
                    } ?: false
                    if (!opened) Toast.makeText(context, noMapApp, Toast.LENGTH_LONG).show()
                }) { Text(stringResource(R.string.map_open_app)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    asking = false
                    // v2.10.8 — Sin navegador instalado, startActivity lanzaba una excepción y cerraba la app.
                    MapLink.webUri(lat, lon)?.let { web ->
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, web.toUri())) }
                    }
                }) { Text(stringResource(R.string.map_open_web)) }
            }
        )
    }
}
