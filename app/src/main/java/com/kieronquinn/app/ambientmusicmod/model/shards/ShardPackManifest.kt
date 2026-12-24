package com.kieronquinn.app.ambientmusicmod.model.shards

import com.google.gson.annotations.SerializedName

/**
 * The pack list Now Playing downloads from, read from the manifest URL that sits alongside
 * the stored index (the `3099:https://…/manifest.json` value).
 *
 * Every pack carries the number of bytes it occupies on the wire, so summing the packs a
 * device will actually fetch produces a real total for a progress bar - something the
 * content provider does not expose, as it only reports how many downloads are active.
 */
data class ShardPackManifest(
    @SerializedName("packs")
    val packs: List<ShardPack>
)

data class ShardPack(
    @SerializedName("name")
    val name: String,
    @SerializedName("compressed_size")
    val compressedSize: Long,
    @SerializedName("extra_type")
    val extraType: String?,
    @SerializedName("extra_country_codes")
    val extraCountryCodes: String?
) {
    companion object {
        const val TYPE_CORE = "core"
        const val TYPE_SHARD = "shard"
    }
}

/**
 * Bytes this device will transfer: the core pack plus every shard pack belonging to one of
 * [countryCodes].
 *
 * Returns null when no shard matched. A total built from the core pack alone would be far
 * too small, which would push the progress bar to 100% while the download was still going -
 * it is better to show no percentage at all than a wrong one.
 *
 * Country matching is deliberately lenient: both sides may be a comma-separated list (the
 * United States is stored as `us,xa`), so any shared token counts as a match.
 */
fun ShardPackManifest.totalBytesFor(countryCodes: Collection<String>): Long? {
    val wanted = countryCodes
        .flatMap { it.split(',') }
        .map { it.trim().lowercase() }
        .filter { it.isNotEmpty() }
        .toSet()
    if(wanted.isEmpty()) return null

    val shards = packs.filter { pack ->
        if(pack.extraType != ShardPack.TYPE_SHARD) return@filter false
        val codes = (pack.extraCountryCodes ?: "")
            .split(',')
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
        codes.any { it in wanted }
    }
    //No shard matched - the country codes did not line up, so refuse to guess.
    if(shards.isEmpty()) return null

    val core = packs.filter { it.extraType == ShardPack.TYPE_CORE }
    return (core + shards).sumOf { it.compressedSize }
}
