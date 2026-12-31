package vn.voicepebble.notebook

import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class PrivacyTest {
    private fun parse(name: String) =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/$name"))

    @Test fun sourceManifestRequestsOnlyMicrophoneAndOptsOutOfBackup() {
        val doc = parse("AndroidManifest.xml")
        val permissions = doc.getElementsByTagName("uses-permission")
        assertEquals(1, permissions.length)
        assertEquals("android.permission.RECORD_AUDIO", (permissions.item(0) as Element).getAttribute("android:name"))
        val app = doc.getElementsByTagName("application").item(0) as Element
        for (attr in listOf("allowBackup", "fullBackupContent", "usesCleartextTraffic")) {
            assertEquals("false", app.getAttribute("android:$attr"))
        }
        assertEquals("@xml/data_extraction_rules", app.getAttribute("android:dataExtractionRules"))
    }

    @Test fun allDomainsExcludedFromCloudAndDeviceTransfer() {
        val rules = parse("res/xml/data_extraction_rules.xml")
        val domains = setOf("root", "file", "database", "sharedpref", "external",
            "device_root", "device_file", "device_database", "device_sharedpref")
        for (mode in listOf("cloud-backup", "device-transfer")) {
            val nodes = (rules.getElementsByTagName(mode).item(0) as Element).getElementsByTagName("exclude")
            val excluded = (0 until nodes.length).map {
                val node = nodes.item(it) as Element
                assertEquals(".", node.getAttribute("path"))
                node.getAttribute("domain")
            }
            assertEquals(domains, excluded.toSet())
        }
    }

    @Test fun noLoggingNetworkOrPlaybackInAppSources() {
        val forbidden = listOf("android.util.Log", "println(", "java.net.", "android.media.MediaPlayer",
            "android.media.AudioTrack", "android.speech.SpeechRecognizer", "android.webkit.", "Firebase")
        File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.forEach { source ->
            val text = source.readText()
            for (token in forbidden) assertFalse("${source.name} $token", text.contains(token))
        }
    }
}
