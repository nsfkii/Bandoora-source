package com.example.bandoora

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupExclusionRulesTest {
    private val allAppDataDomains = setOf(
        "root", "file", "database", "sharedpref", "external",
        "device_root", "device_file", "device_database", "device_sharedpref"
    )

    @Test
    fun manifestDisablesBackupAndReferencesBothPlatformRuleFiles() {
        val manifest = xml("src/main/AndroidManifest.xml")
        val application = manifest.getElementsByTagName("application").item(0)
        assertNotNull(application)
        assertEquals("false", application.attributes.getNamedItem("android:allowBackup").nodeValue)
        assertEquals("@xml/backup_rules", application.attributes.getNamedItem("android:fullBackupContent").nodeValue)
        assertEquals("@xml/data_extraction_rules", application.attributes.getNamedItem("android:dataExtractionRules").nodeValue)
    }

    @Test
    fun legacyBackupRulesExcludeEveryAppDataDomainRecursively() {
        val doc = xml("src/main/res/xml/backup_rules.xml")
        val excludes = doc.getElementsByTagName("exclude")
        val found = (0 until excludes.length).map { index ->
            val node = excludes.item(index)
            assertEquals(".", node.attributes.getNamedItem("path").nodeValue)
            node.attributes.getNamedItem("domain").nodeValue
        }.toSet()
        assertEquals(allAppDataDomains, found)
    }

    @Test
    fun android12CloudAndDeviceTransferRulesExcludeEveryAppDataDomain() {
        val doc = xml("src/main/res/xml/data_extraction_rules.xml")
        val cloud = doc.getElementsByTagName("cloud-backup").item(0)
        val transfer = doc.getElementsByTagName("device-transfer").item(0)
        assertNotNull(cloud)
        assertNotNull(transfer)
        assertEquals(allAppDataDomains, excludedDomains(cloud))
        assertEquals(allAppDataDomains, excludedDomains(transfer))
    }

    private fun excludedDomains(section: org.w3c.dom.Node): Set<String> {
        val found = mutableSetOf<String>()
        val children = section.childNodes
        for (index in 0 until children.length) {
            val node = children.item(index)
            if (node.nodeName == "exclude") {
                assertEquals(".", node.attributes.getNamedItem("path").nodeValue)
                found += node.attributes.getNamedItem("domain").nodeValue
            }
        }
        assertFalse(found.isEmpty())
        return found
    }

    private fun xml(relativePath: String): org.w3c.dom.Document {
        val source = File(relativePath)
        assertTrue("Missing $relativePath", source.isFile)
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(source)
    }
}
