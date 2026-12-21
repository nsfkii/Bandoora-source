package com.example.bandoora

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InformationPagesTest {
    @Test fun informationPagesDescribeCurrentCapabilitiesAndCloudFavoriteBehavior() {
        val about = InformationPages.get(InformasiActivity.PAGE_ABOUT)!!
        val help = InformationPages.get(InformasiActivity.PAGE_HELP)!!
        val privacy = InformationPages.get(InformasiActivity.PAGE_PRIVACY)!!
        assertTrue(about.body.contains("Peta wisata interaktif"))
        assertTrue(help.body.contains("offline"))
        assertTrue(help.body.contains("pilihan", ignoreCase = true))
        assertTrue(privacy.body.contains("Supabase Auth"))
        assertTrue(privacy.body.contains("favorit Guest"))
        assertFalse((about.body + help.body + privacy.body).contains("tidak menyediakan sinkronisasi cloud"))
    }

    @Test fun privacyCopyCoversTemporaryLocationAndExternalMapServicesWithoutGuarantees() {
        val privacy = InformationPages.get(InformasiActivity.PAGE_PRIVACY)!!.body
        assertTrue(privacy.contains("Izin lokasi diminta saat kamu memakai"))
        assertTrue(privacy.contains("disimpan sementara"))
        assertTrue(privacy.contains("MapLibre"))
        assertTrue(privacy.contains("OpenFreeMap"))
        assertTrue(privacy.contains("aplikasi peta eksternal"))
        assertTrue(privacy.contains("kebijakan masing-masing"))
        assertFalse(privacy.contains("selalu aman"))
        assertFalse(privacy.contains("tidak pernah dibagikan"))
    }

    @Test fun privacyCopyDescribesPushReadStateBackupAndReinstallBehavior() {
        val privacy = InformationPages.get(InformasiActivity.PAGE_PRIVACY)!!.body
        assertTrue(privacy.contains("Firebase Cloud Messaging"))
        assertTrue(privacy.contains("ID instalasi"))
        assertTrue(privacy.contains("token pendaftaran"))
        assertTrue(privacy.contains("feed bersama dari Supabase"))
        assertTrue(privacy.contains("status baca disimpan lokal"))
        assertTrue(privacy.contains("dikecualikan dari fitur backup otomatis Android"))
        assertTrue(privacy.contains("Favorit USER yang sudah tersimpan di Supabase"))
        assertTrue(privacy.contains("Menghapus aplikasi"))
    }

    @Test fun helpListsApprovedContactsAndAccountActionsRemainNamedByResources() {
        val help = InformationPages.get(InformasiActivity.PAGE_HELP)!!
        assertTrue(help.contacts.any { it.title == "Email Resmi Bandoora" && it.emailResourceIds == listOf(R.string.official_contact_email) })
        assertTrue(help.contacts.any { it.title == "Tim Pengembang" && it.emailResourceIds.size == 3 })
        assertTrue(help.body.contains("penyalinan favorit Guest setelah login bersifat pilihan", ignoreCase = true))
    }

    @Test fun unknownInformationPageIsRejected() {
        assertNotNull(InformationPages.get(InformasiActivity.PAGE_ABOUT))
        assertTrue(InformationPages.get("unknown") == null)
    }
}
