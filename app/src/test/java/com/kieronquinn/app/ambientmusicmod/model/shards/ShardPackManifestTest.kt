package com.kieronquinn.app.ambientmusicmod.model.shards

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShardPackManifestTest {

    private val gson = Gson()

    //Shape matches the real manifest served from storage.googleapis.com: a core pack plus
    //one shard pack per country chunk, each carrying its compressed size.
    private val json = """{"packs":[
        {"name":"core","compressed_size":53966013,"size":53966013,"extra_type":"core"},
        {"name":"AR0fd","compressed_size":9268878,"extra_country_codes":"ar","extra_type":"shard"},
        {"name":"GB123","compressed_size":1000000,"extra_country_codes":"gb","extra_type":"shard"},
        {"name":"USab","compressed_size":2000000,"extra_country_codes":"us,xa","extra_type":"shard"}
    ]}"""

    private val manifest = gson.fromJson(json, ShardPackManifest::class.java)

    @Test
    fun `core pack plus the matching country shards are summed`() {
        //53966013 core + 9268878 AR
        assertEquals(53966013L + 9268878L, manifest.totalBytesFor(listOf("ar")))
    }

    @Test
    fun `a country stored as a comma list still matches its single token`() {
        //The United States is stored as "us,xa" but may be requested as "us"
        assertEquals(53966013L + 2000000L, manifest.totalBytesFor(listOf("us")))
        assertEquals(53966013L + 2000000L, manifest.totalBytesFor(listOf("us,xa")))
        assertEquals(53966013L + 2000000L, manifest.totalBytesFor(listOf("xa")))
    }

    @Test
    fun `several selected countries are all included`() {
        assertEquals(
            53966013L + 9268878L + 1000000L,
            manifest.totalBytesFor(listOf("ar", "gb"))
        )
    }

    @Test
    fun `no matching shard returns null rather than a core-only total`() {
        //A total built from the core pack alone would be far too small and would push the
        //bar to 100% while the download was still going, so refuse to guess instead.
        assertNull(manifest.totalBytesFor(listOf("fr")))
        assertNull(manifest.totalBytesFor(emptyList()))
    }

    @Test
    fun `country matching ignores case and surrounding space`() {
        assertEquals(53966013L + 9268878L, manifest.totalBytesFor(listOf(" AR ")))
    }
}
