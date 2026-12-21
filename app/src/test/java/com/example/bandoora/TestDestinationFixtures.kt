package com.example.bandoora

internal object TestDestinationFixtures {
    val canonical = listOf(
        item("e397430e-10a9-56e1-bb82-941b8fc9ea7f", "Kawah Putih", "Kabupaten Bandung", "Alam", -7.166, 107.4022),
        item("6ea9fb8c-4081-52af-8e59-c0fd471acb4e", "Ranca Upas", "Kabupaten Bandung", "Keluarga", -7.1384309, 107.3914975),
        item("1777f2af-3ad2-541f-8dff-a88ab46c2f76", "Situ Patenggang", "Kabupaten Bandung", "Rekreasi", -7.167, 107.358056),
        item("0576a7ef-6520-5304-80c0-cafb5783c11f", "Taman Hutan Raya Djuanda", "Kota Bandung", "Alam", -6.85884, 107.63073),
        item("838593a0-d8b6-584d-860e-fcb487f94eb6", "Museum Geologi", "Kota Bandung", "Edukasi", -6.90071, 107.621496),
        item("a22f4e93-2724-5b36-a261-6bd88bb1a002", "Gedung Sate", "Kota Bandung", "Sejarah", -6.902559, 107.618749),
        item("8ed3d746-e0a1-5b89-afc7-f628c1acdbc7", "Sudirman Street", "Kota Bandung", "Kuliner", null, null),
        item("ffeb8aa7-1474-5e14-891c-b092ec4f7071", "Farm House Lembang", "Kabupaten Bandung Barat", "Keluarga", -6.8329672, 107.6057262),
        item("b9b555a7-02c4-5341-b36a-bcd402b2c33d", "Orchid Forest Cikole", "Kabupaten Bandung Barat", "Rekreasi", -6.7802777, 107.6361084),
        item("7b2a3ff7-42e2-59ec-9af8-e6781bb9ea2c", "The Great Asia Africa", "Kabupaten Bandung Barat", "Edukasi", -6.83297, 107.60446),
        item("d5b77cda-a699-5cde-8e2f-a534733df669", "Alun-Alun Cimahi", "Kota Cimahi", "Rekreasi", -6.8733111, 107.5419944),
        item("da9ff7f3-4033-5168-942f-bb261684cfa2", "Taman Kartini Cimahi", "Kota Cimahi", "Keluarga", -6.888486, 107.536737)
    )

    private fun item(id: String, name: String, region: String, category: String, lat: Double?, lon: Double?) =
        Destination(name, region, category, "Berbayar", id = id, latitude = lat, longitude = lon)
}
