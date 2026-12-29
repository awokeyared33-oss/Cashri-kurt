package com.example

import com.example.data.local.KurtJamboDatabase
import com.example.data.security.KeystoreOwnerPairingStorage
import com.example.data.security.KeystoreSessionStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Source-level production configuration validation for Step 2A remediation:
 * - KJ-SEC-004: verifies backup_rules.xml and data_extraction_rules.xml exclude the Room database
 *   (including SQLite WAL/SHM/journal files) and Keystore-encrypted SharedPreferences files.
 * - Verifies exact name parity between Kotlin storage constants and XML backup exclusion rules.
 * - Verifies release manifest references both backup rule resources and keeps debug-only providers absent.
 */
class KJStep2AProductionConfigTest {

  private fun projectFile(relativePath: String): File {
    val candidates = listOf(
      File(relativePath),
      File("..", relativePath),
    )
    return candidates.firstOrNull { it.exists() }
      ?: error("Could not locate project file: $relativePath (cwd=${File(".").absolutePath})")
  }

  private fun parseXml(file: File) =
    DocumentBuilderFactory.newInstance().apply {
      isNamespaceAware = true
      setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    }.newDocumentBuilder().parse(file).apply { documentElement.normalize() }

  private fun extractExcludes(container: Element): Set<Pair<String, String>> {
    val result = mutableSetOf<Pair<String, String>>()
    val nodes = container.getElementsByTagName("exclude")
    for (i in 0 until nodes.length) {
      val el = nodes.item(i) as Element
      result.add(el.getAttribute("domain") to el.getAttribute("path"))
    }
    return result
  }

  private fun expectedSensitiveExcludes(): Set<Pair<String, String>> {
    val db = KurtJamboDatabase.DATABASE_NAME
    return setOf(
      "database" to db,
      "database" to "$db-wal",
      "database" to "$db-shm",
      "database" to "$db-journal",
      "sharedpref" to "${KeystoreSessionStorage.PREFS_NAME}.xml",
      "sharedpref" to "${KeystoreOwnerPairingStorage.PREFS_NAME}.xml",
    )
  }

  @Test
  fun backupRulesXml_excludesRoomDatabaseAndSensitiveSharedPrefs() {
    val doc = parseXml(projectFile("app/src/main/res/xml/backup_rules.xml"))
    assertEquals("full-backup-content", doc.documentElement.tagName)
    val excludes = extractExcludes(doc.documentElement)
    val expected = expectedSensitiveExcludes()
    assertTrue(
      "backup_rules.xml missing required exclusions: ${expected - excludes}",
      excludes.containsAll(expected),
    )
  }

  @Test
  fun dataExtractionRulesXml_excludesSensitiveFilesInCloudBackupAndDeviceTransfer() {
    val doc = parseXml(projectFile("app/src/main/res/xml/data_extraction_rules.xml"))
    assertEquals("data-extraction-rules", doc.documentElement.tagName)
    val expected = expectedSensitiveExcludes()

    val cloudNodes = doc.documentElement.getElementsByTagName("cloud-backup")
    assertEquals("Expected exactly one <cloud-backup> section", 1, cloudNodes.length)
    val cloudExcludes = extractExcludes(cloudNodes.item(0) as Element)
    assertTrue(
      "cloud-backup missing required exclusions: ${expected - cloudExcludes}",
      cloudExcludes.containsAll(expected),
    )

    val transferNodes = doc.documentElement.getElementsByTagName("device-transfer")
    assertEquals("Expected exactly one <device-transfer> section", 1, transferNodes.length)
    val transferExcludes = extractExcludes(transferNodes.item(0) as Element)
    assertTrue(
      "device-transfer missing required exclusions: ${expected - transferExcludes}",
      transferExcludes.containsAll(expected),
    )
  }

  @Test
  fun mainManifest_wiresBothBackupAndDataExtractionRules() {
    val doc = parseXml(projectFile("app/src/main/AndroidManifest.xml"))
    val androidNs = "http://schemas.android.com/apk/res/android"
    val appEl = doc.getElementsByTagName("application").item(0) as Element
    assertEquals("@xml/backup_rules", appEl.getAttributeNS(androidNs, "fullBackupContent"))
    assertEquals(
      "@xml/data_extraction_rules",
      appEl.getAttributeNS(androidNs, "dataExtractionRules"),
    )
  }

  @Test
  fun mergedReleaseManifest_excludesFirebaseDebugRegistrarAndUnusedComponents() {
    val candidates = listOf(
      File("app/build/intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml"),
      File("build/intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml"),
    )
    val mergedManifest = candidates.firstOrNull { it.exists() } ?: return
    val text = mergedManifest.readText()
    val forbidden = listOf(
      "FirebaseAppCheckDebugRegistrar",
      "FirebaseAppCheckRecaptchaRegistrar",
      "FirebaseAIRegistrar",
      "FirebaseInitProvider",
      "com.google.firebase.components.ComponentDiscoveryService",
    )
    forbidden.forEach { marker ->
      assertTrue(
        "Merged release manifest must not contain $marker",
        !text.contains(marker),
      )
    }
  }
}
