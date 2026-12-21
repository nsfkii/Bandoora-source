package com.example.bandoora

data class InformationSection(val title: String, val body: String)
data class InformationContactGroup(val title: String, val emailResourceIds: List<Int>)
data class InformationPageContent(
    val title: String,
    val sections: List<InformationSection>,
    val contacts: List<InformationContactGroup> = emptyList(),
    val showBranding: Boolean = false
) {
    val body: String get() = sections.joinToString("\n\n") { "${it.title}\n${it.body}" }
}

/** Indonesian copy reflects the implemented application behavior and accepted privacy disclosures. */
object InformationPages {
    fun get(page: String?): InformationPageContent? = when (page) {
        InformasiActivity.PAGE_ABOUT -> InformationPageContent(
            title = "Tentang Bandoora",
            showBranding = true,
            sections = listOf(
                InformationSection(
                    "Mengenal Bandoora",
                    "Bandoora merupakan aplikasi panduan wisata yang membantu pengguna menemukan dan menjelajahi berbagai destinasi menarik di Bandung Raya.\n\n" +
                        "Bandoora hadir untuk memudahkan perencanaan kunjungan wisata melalui informasi destinasi yang praktis dan mudah diakses."
                ),
                InformationSection(
                    "Fitur Bandoora",
                    "• Peta wisata interaktif\n• Pencarian dan filter destinasi\n• Destinasi favorit\n• Notifikasi destinasi terbaru\n• Informasi sebelum berkunjung"
                ),
                InformationSection(
                    "Pengembangan Aplikasi",
                    "Dikembangkan oleh Tim Bandoora sebagai bagian dari proyek Pemrograman Mobile."
                )
            )
        )
        InformasiActivity.PAGE_HELP -> InformationPageContent(
            title = "Bantuan",
            sections = listOf(
                InformationSection("Apakah Bandoora dapat digunakan tanpa membayar?", "Penggunaan aplikasi Bandoora tidak memerlukan pembayaran. Harga tiket atau biaya di lokasi wisata ditentukan oleh pengelola destinasi dan dapat berubah."),
                InformationSection("Apa perbedaan Guest dan USER?", "Guest dapat menjelajahi destinasi dan menyimpan favorit di perangkat. USER dapat memakai fitur yang sama dan menyinkronkan favorit ke akun saat koneksi tersedia."),
                InformationSection("Bagaimana menyimpan dan membuka favorit?", "Ketuk ikon hati pada destinasi. Buka menu Lainnya lalu pilih Favorit Saya. Favorit Guest tersimpan lokal; favorit USER disinkronkan ke akun saat online. Penyalinan favorit Guest setelah login bersifat pilihan."),
                InformationSection("Mengapa aplikasi meminta izin lokasi?", "Izin diminta saat kamu menggunakan fitur lokasi. Jika izin atau layanan lokasi tidak tersedia, katalog dan pilihan wilayah manual tetap dapat digunakan."),
                InformationSection("Apakah aplikasi dapat digunakan offline?", "Sebagian data destinasi yang pernah dimuat dapat tersedia dari cache. Peta, pembaruan data, gambar yang belum tersimpan, autentikasi, dan sinkronisasi memerlukan koneksi internet."),
                InformationSection("Bagaimana memulihkan kata sandi?", "Gunakan alur Lupa Kata Sandi pada halaman Masuk dan ikuti instruksi verifikasi yang tersedia untuk akun."),
                InformationSection("Bagaimana mengatur notifikasi?", "Buka menu Lainnya dan ubah pilihan Notifikasi push. Izin Android juga perlu aktif untuk menerima push; Pusat Notifikasi di aplikasi tetap dapat dibuka." )
            ),
            contacts = listOf(
                InformationContactGroup("Email Resmi Bandoora", listOf(R.string.official_contact_email)),
                InformationContactGroup("Tim Pengembang", listOf(R.string.developer_email_1, R.string.developer_email_2, R.string.developer_email_3))
            )
        )
        InformasiActivity.PAGE_PRIVACY -> InformationPageContent(
            title = "Kebijakan Privasi",
            sections = listOf(
                InformationSection("Pendahuluan", "Kebijakan ini menjelaskan informasi yang digunakan Bandoora dan bagaimana aplikasi memprosesnya sesuai fitur yang tersedia."),
                InformationSection("Informasi yang Dikumpulkan", "Supabase Auth memproses informasi akun untuk pendaftaran, masuk, verifikasi, pemulihan kata sandi, dan sesi. Bandoora juga menggunakan ID instalasi dan token pendaftaran Firebase Cloud Messaging (FCM) bila push diaktifkan. Aplikasi menyimpan pencarian terbaru, favorit Guest, status baca notifikasi, preferensi push, sesi lokal, cache publik, dan perubahan favorit USER yang belum tersinkron di perangkat."),
                InformationSection("Penggunaan Informasi", "Informasi digunakan untuk menjalankan autentikasi, menampilkan destinasi, mengelola favorit, mempertahankan keadaan lokal, dan menyampaikan pengumuman destinasi publik. Riwayat pencarian disimpan terpisah untuk Guest atau akun dan tidak dikirim sebagai aktivitas pencarian."),
                InformationSection("Penyimpanan dan Sinkronisasi Data", "Data akun, destinasi, media, dan favorit USER yang berhasil disinkronkan dikelola melalui Supabase Auth, database, dan Storage. Favorit Guest tetap berada di ruang lokal Guest. Favorit USER dan perubahan yang menunggu sinkronisasi dipisahkan menurut identitas akun. Penyalinan favorit Guest setelah login bersifat pilihan dan tidak menghapus daftar Guest. Favorit USER yang sudah tersimpan di Supabase dapat dimuat kembali setelah masuk ke akun yang sama dan online."),
                InformationSection("Akses Lokasi", "Izin lokasi diminta saat kamu memakai fitur yang membutuhkannya. Lokasi digunakan untuk menghitung jarak garis lurus atau menampilkan posisi di peta, disimpan sementara di memori proses aplikasi, dan tidak digunakan untuk pelacakan latar belakang."),
                InformationSection("Notifikasi", "Dengan preferensi push aktif dan izin Android diberikan, aplikasi mendaftarkan ID instalasi serta token pendaftaran Firebase Cloud Messaging (FCM) melalui Supabase untuk pengiriman pengumuman destinasi publik. Pusat Notifikasi menggunakan feed bersama dari Supabase; status baca disimpan lokal dan dipisahkan untuk Guest dan setiap akun, bukan disinkronkan antarperangkat. Menonaktifkan push atau menolak izin tidak menutup akses Pusat Notifikasi."),
                InformationSection("Layanan Pihak Ketiga", "Bandoora menggunakan Supabase untuk autentikasi, database, dan media; Firebase Cloud Messaging untuk push; MapLibre dan basemap OpenFreeMap dengan data OpenStreetMap untuk peta. Petunjuk arah dapat membuka aplikasi peta eksternal. Layanan tersebut memproses koneksi sesuai kebijakan masing-masing."),
                InformationSection("Keamanan Data", "Aplikasi menggunakan mekanisme autentikasi dan kontrol akses yang tersedia pada layanan serta sistem operasi. Rincian pemrosesan pihak ketiga mengikuti kebijakan masing-masing layanan. Tidak ada jaminan keamanan mutlak."),
                InformationSection("Kontrol dan Pilihan Pengguna", "Kamu dapat mengatur push dari menu Lainnya dan izin notifikasi melalui pengaturan Android. Kamu dapat mengelola favorit melalui aplikasi. Izin lokasi dapat diatur melalui Android; fitur katalog manual tetap tersedia tanpa lokasi."),
                InformationSection("Penyimpanan Lokal dan Penghapusan Aplikasi", "Data aplikasi dikecualikan dari fitur backup otomatis Android dan transfer perangkat Android yang menghormati aturan aplikasi. Perangkat atau alat transfer khusus produsen dapat berperilaku berbeda. Pembaruan aplikasi biasa mempertahankan data. Menghapus aplikasi, menghapus data perangkat, atau berpindah perangkat dapat menghilangkan favorit Guest, riwayat pencarian, status baca, preferensi push, sesi, cache, dan perubahan yang belum tersinkron. Favorit USER yang sudah tersimpan di Supabase dapat dimuat kembali setelah login ke akun yang sama dan tersambung internet."),
                InformationSection("Perubahan Kebijakan", "Informasi ini dapat diperbarui bila perilaku aplikasi berubah. Periksa halaman ini untuk melihat penjelasan yang berlaku."),
                InformationSection("Kontak", "Untuk pertanyaan privasi, hubungi email resmi Bandoora.")
            ),
            contacts = listOf(InformationContactGroup("Email Resmi Bandoora", listOf(R.string.official_contact_email)))
        )
        else -> null
    }
}
