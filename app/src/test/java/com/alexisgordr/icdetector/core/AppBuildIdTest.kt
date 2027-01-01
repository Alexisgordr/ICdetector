package com.alexisgordr.icdetector.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 3.0 — AppVersion = versionName+commit, para separar en los datos las compilaciones de una beta. */
class AppBuildIdTest {

    private fun read(path: String) = listOf(File(path), File("../$path")).first { it.exists() }.readText()

    @Test fun `the version carries the commit of the build`() {
        assertEquals("3.0.0-beta4+6bb5ed3", AppBuildId.format("3.0.0-beta4", "6bb5ed3"))
        assertEquals("3.0.0-beta4+6bb5ed3-dirty", AppBuildId.format("3.0.0-beta4", "6bb5ed3-dirty"))
        assertEquals("3.0.0+0123456789abcdef", AppBuildId.format(" 3.0.0 ", " 0123456789abcdef\n"))
    }

    @Test fun `an unknown or unexpanded commit is nogit, never invented`() {
        assertEquals("3.0.0-beta4+nogit", AppBuildId.format("3.0.0-beta4", null))
        assertEquals("3.0.0-beta4+nogit", AppBuildId.format("3.0.0-beta4", ""))
        // Fichero BUILD_COMMIT en un checkout normal: git no lo ha rellenado.
        assertEquals("3.0.0-beta4+nogit", AppBuildId.format("3.0.0-beta4", "\$Format:%h\$"))
        assertEquals("3.0.0-beta4+nogit", AppBuildId.format("3.0.0-beta4", "not a commit"))
    }

    @Test fun `without a version name there is no build id, as before`() {
        assertNull(AppBuildId.format(null, "6bb5ed3"))
        assertNull(AppBuildId.format("  ", "6bb5ed3"))
    }

    @Test fun `the build label names the commit and does not depend on the state of the tree`() {
        // F-Droid borra gradle/wrapper/gradle-wrapper.jar antes de compilar: con `--dirty` el APK
        // publicado de la 3.2.0 se llamó `7ed48c7-dirty` sin tener cambios en el código.
        val gradle = read("app/build.gradle.kts")
        val command = gradle.lineSequence().single { it.contains("commandLine(\"git\", \"describe\"") }
        assertFalse(command.contains("--dirty"))
        assertTrue(gradle.contains("val commit = Regex(\"[0-9a-f]{7,40}\")"))
    }

    @Test fun `a label written by an older build is still read`() {
        // Las filas y copias de la 3.0 a la 3.2.0 llevan `-dirty`; se siguen aceptando al leerlas.
        assertEquals("3.2.0+7ed48c7-dirty", AppBuildId.format("3.2.0", "7ed48c7-dirty"))
    }

    @Test fun `gradle, git archive and the app are wired together`() {
        val gradle = read("app/build.gradle.kts")
        assertTrue(gradle.contains("buildConfig = true"))
        assertTrue(gradle.contains("buildConfigField(\"String\", \"BUILD_COMMIT\", \"\\\"\$buildCommit\\\"\")"))
        assertTrue(gradle.contains("\"git\", \"describe\", \"--always\", \"--abbrev=7\", \"--exclude=*\""))
        assertTrue(gradle.contains("file(\"BUILD_COMMIT\")"))
        // En un checkout, BUILD_COMMIT es la plantilla; en un ZIP de `git archive` ya lleva el commit.
        // Antes la prueba solo aceptaba la plantilla y fallaba al compilar desde el ZIP.
        val commit = read("BUILD_COMMIT").trim()
        val fromArchive = Regex("[0-9a-f]{7,40}").matches(commit)
        assertTrue(commit, commit == "\$Format:%h\$" || fromArchive)
        // .gitattributes es lo que hace que `git archive` rellene BUILD_COMMIT. En un checkout tiene
        // que estar; en una copia descomprimida puede faltar si el descompresor omite ficheros ocultos.
        val attributes = listOf(File(".gitattributes"), File("../.gitattributes")).firstOrNull { it.exists() }
        if (attributes != null || !fromArchive) {
            assertTrue(read(".gitattributes").contains("BUILD_COMMIT export-subst"))
        }
        val main = "app/src/main/java/com/alexisgordr/icdetector"
        assertTrue(read("$main/service/MiniICService.kt").contains("com.alexisgordr.icdetector.core.AppBuildId.current("))
        listOf("ForensicExporter", "TopologyExporter", "GeometryExporter").forEach {
            assertTrue(it, read("$main/forensics/$it.kt").contains("AppBuildId.current("))
        }
    }
}
