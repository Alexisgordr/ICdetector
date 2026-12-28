package com.alexisgordr.icdetector.forensics

import android.content.Context
import android.net.Uri
import com.alexisgordr.icdetector.storage.CellDbHelper
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object StableSiteExporter {
    fun export(context: Context, db: CellDbHelper, uri: Uri) {
        // v2.10.10 — Todas las tablas de Stable-Site en la misma instantánea.
        val files=StableSiteExportNote.withPrivacyNote(db.readConsistently { db.getStableSiteExportFiles() })
        // 3.2.0 — "wt": truncate. Plain "w" does not guarantee it since Android 10, so writing over a
        // larger existing file left its old tail after the new ZIP (a corrupt archive).
        com.alexisgordr.icdetector.utils.ExportUtils.openTruncating(context.contentResolver, uri)?.use { raw ->
            ZipOutputStream(raw).use { zip -> files.forEach { (name,text) ->
                zip.putNextEntry(ZipEntry(name));zip.write(text.toByteArray());zip.closeEntry()
            } }
        } ?: error("Unable to open Stable-Site export destination")
    }
}
