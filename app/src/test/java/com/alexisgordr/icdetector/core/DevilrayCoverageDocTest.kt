package com.alexisgordr.icdetector.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 3.2.1 — The coverage page must not go stale: what it cites exists, and it does not overclaim. */
class DevilrayCoverageDocTest {
    private val root = listOf(File("."), File("..")).first { it.resolve("docs/devilray-coverage.md").exists() }
    private val doc = root.resolve("docs/devilray-coverage.md").readText()
    private val tests = root.resolve("app/src/test/java/com/alexisgordr/icdetector")

    @Test fun `every test class it cites exists`() {
        val cited = Regex("`(\\w+Test)`").findAll(doc).map { it.groupValues[1] }.toSet()
        assertTrue("it cites its scenarios", cited.size >= 6 && "AdaptiveAdversaryScenarioTest" in cited)
        for (name in cited) {
            assertTrue(name, tests.walkTopDown().any { it.name == "$name.kt" })
        }
    }

    @Test fun `the table has its eleven rows and each says how it was checked`() {
        val rows = doc.lines().filter { Regex("^\\| \\d+ \\|").containsMatchIn(it) }
        assertEquals((1..11).toList(), rows.map { it.split("|")[1].trim().toInt() })
        for (row in rows) assertEquals("six columns: $row", 6, row.trim().trim('|').split("|").size)
    }

    @Test fun `it says first that nothing reaches an alarm, and never that the app detects`() {
        assertTrue(doc.contains("None of the variants reproduced on the test bench reaches an alarm in ICdetection today."))
        assertTrue(doc.indexOf("None of the variants reproduced on the test bench") < doc.indexOf("| # |"))
        assertTrue("it does not claim to have run all of them", doc.contains("Not all 2,592 configurations were reproduced"))
        assertFalse(doc.contains("No variant of the study"))
        assertFalse("no row claims an alarm", doc.lines().filter { it.startsWith("| ") && Regex("^\\| \\d+ \\|").containsMatchIn(it) }
            .any { it.split("|")[4].trim().startsWith("Alarm") })
        assertTrue(doc.contains("Not tested") && doc.contains("contains no known attack"))
    }

    @Test fun `the signals under test are described as the code has them`() {
        // Rows 1 and 2 are the two checks of IdentityConsistencyShadow; if a third is added or one
        // leaves shadow, this page has to be rewritten, and this test says so.
        assertTrue(doc.contains("two signals *under test*"))
        assertEquals("Notify signals under test", "Notify signals under test".also { assertTrue(doc.contains(it)) })
        assertEquals(setOf("TAC", "BANDWIDTH_KHZ"), IdentitySignalEvidence.Kind.entries.map { it.name }.toSet())
    }

    @Test fun `the README links to it and it carries no real data`() {
        assertTrue(root.resolve("README.md").readText().contains("(docs/devilray-coverage.md)"))
        assertFalse("no coordinates", Regex("\\b\\d{1,2}\\.\\d{4,}\\b").containsMatchIn(doc))
        assertFalse("no cell identities", Regex("\\b\\d{7,9}\\b").containsMatchIn(doc))
    }
}
