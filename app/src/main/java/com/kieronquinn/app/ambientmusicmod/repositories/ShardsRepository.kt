package com.kieronquinn.app.ambientmusicmod.repositories

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.google.gson.Gson
import com.kieronquinn.app.ambientmusicmod.R
import com.kieronquinn.app.ambientmusicmod.model.shards.CachedShardManifest
import com.kieronquinn.app.ambientmusicmod.model.shards.ShardManifest
import com.kieronquinn.app.ambientmusicmod.model.shards.ShardPackManifest
import com.kieronquinn.app.ambientmusicmod.model.shards.totalBytesFor
import com.kieronquinn.app.ambientmusicmod.providers.ShardsProvider
import com.kieronquinn.app.ambientmusicmod.repositories.ShardsRepository.LocalShardsState
import com.kieronquinn.app.ambientmusicmod.repositories.ShardsRepository.RemoteShardsState
import com.kieronquinn.app.ambientmusicmod.repositories.ShardsRepository.ShardCheckResult
import com.kieronquinn.app.ambientmusicmod.repositories.ShardsRepository.ShardCheckStep
import com.kieronquinn.app.ambientmusicmod.repositories.ShardsRepository.ShardCountry
import com.kieronquinn.app.ambientmusicmod.repositories.ShardsRepository.ShardsState
import com.kieronquinn.app.ambientmusicmod.utils.extensions.contentReceiverAsFlow
import com.kieronquinn.app.ambientmusicmod.utils.extensions.isArmv7
import com.kieronquinn.app.ambientmusicmod.utils.extensions.map
import com.kieronquinn.app.ambientmusicmod.utils.extensions.safeQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import retrofit2.Call
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

interface ShardsRepository {

    suspend fun isUpdateAvailable(clearCache: Boolean = false): Boolean
    fun getCurrentDownloads(): Flow<Int>
    fun getShardsState(clearCache: Boolean = false): Flow<ShardsState>

    enum class ShardDownloadState {
        DOWNLOADING, WAITING_FOR_NETWORK, WAITING_FOR_CHARGING
    }

    /**
     * The stages an update check passes through, in the order they run. Reporting the step a
     * check stopped on is what makes a silent failure diagnosable from the UI.
     */
    enum class ShardCheckStep(@StringRes val label: Int) {
        FETCH_MANIFEST(R.string.updates_shards_step_fetch_manifest),
        VERIFY_HOST(R.string.updates_shards_step_verify_host),
        PARSE_MANIFEST_URL(R.string.updates_shards_step_parse_url),
        READ_LOCAL_INDEX(R.string.updates_shards_step_read_local)
    }

    /**
     * Outcome of the most recent update check.
     *
     * Previously every non-success path collapsed to `remote == null`, so an unreachable
     * manifest, a rejected host and a genuinely current database all rendered as
     * "Up to date". [Failed] keeps the step and reason so those cases are distinguishable.
     */
    sealed class ShardCheckResult {
        /** The check has not run yet (first launch, or still collecting). */
        object NotChecked: ShardCheckResult()

        /** A newer manifest was fetched and understood. */
        data class Available(val remote: RemoteShardsState): ShardCheckResult()

        /** The check completed and the installed database is already current. */
        object UpToDate: ShardCheckResult()

        /** The check stopped early: [step] is where, [reason] is why. */
        data class Failed(val step: ShardCheckStep, val reason: String): ShardCheckResult()
    }

    data class ShardsState(
        val local: LocalShardsState,
        val remote: RemoteShardsState?,
        val updateAvailable: Boolean,
        var downloadState: ShardDownloadState? = null,
        /** Where the last update check got to, including why it stopped. */
        val checkResult: ShardCheckResult = ShardCheckResult.NotChecked,
        /** Number of files Now Playing reports as actively downloading. */
        var downloadCount: Int = 0,
        /**
         * Bytes the active download has to move, read from the shard pack manifest, or -1
         * when it could not be determined. Now Playing's provider only reports how many
         * downloads are active, so this is the only way to show a real percentage.
         */
        var downloadTotalBytes: Long = -1,
        /** Bytes received so far, or -1 when the platform will not report them. */
        var downloadedBytes: Long = -1,
        /** Average transfer rate since the download started, or -1 when unknown. */
        var downloadRate: Long = -1,
        /** How long the current download has been running, or -1 when not downloading. */
        var downloadElapsed: Long = -1,
        /** True when a download is active but no bytes have arrived for a while. */
        var downloadStalled: Boolean = false,
        /** Set once the update has been handed to Now Playing; tracks whether it ever started. */
        var updateRequest: ShardUpdateRequest? = null
    )

    /**
     * Records that the update was handed to Now Playing, and whether a download was ever
     * observed afterwards. Without this the card flips straight to "Up to date" the moment
     * the index URL is written - because that immediately makes local == remote - which
     * looks identical to nothing happening at all.
     *
     * [deliveredToPAM] is the honest part: it is only true when Now Playing's service was
     * actually reached and accepted the change, so the UI cannot claim a hand-off that
     * never happened.
     */
    data class ShardUpdateRequest(
        val atMillis: Long,
        val downloadStarted: Boolean,
        val deliveredToPAM: Boolean
    )

    data class LocalShardsState(
        val versionCode: Int,
        val date: LocalDateTime,
        val selectedCountries: List<ShardCountry>,
        val trackCount: Int,
        val personalisedTrackCount: Int
    )

    data class RemoteShardsState(
        val versionCode: Int,
        val date: LocalDateTime,
        val url: String
    )

    /**
     *  List of countries in the Shards manifest. New countries must be added manually.
     */
    enum class ShardCountry(
        val code: String,
        @StringRes val countryName: Int,
        @DrawableRes val icon: Int
    ) {
        AR("ar", R.string.shard_country_argentina, R.drawable.ic_flag_ar),
        AU("au", R.string.shard_country_australia, R.drawable.ic_flag_au),
        BR("br", R.string.shard_country_brazil, R.drawable.ic_flag_br),
        CA("ca", R.string.shard_country_canada, R.drawable.ic_flag_ca),
        CH("ch", R.string.shard_country_switzerland, R.drawable.ic_flag_ch),
        DE("de", R.string.shard_country_germany, R.drawable.ic_flag_de),
        ES("es", R.string.shard_country_spain, R.drawable.ic_flag_es),
        FR("fr", R.string.shard_country_france, R.drawable.ic_flag_fr),
        GB("gb", R.string.shard_country_united_kingdom, R.drawable.ic_flag_gb),
        IE("ie", R.string.shard_country_ireland, R.drawable.ic_flag_ie),
        IN("in", R.string.shard_country_india, R.drawable.ic_flag_in),
        IT("it", R.string.shard_country_italy, R.drawable.ic_flag_it),
        JP("jp", R.string.shard_country_japan, R.drawable.ic_flag_jp),
        MX("mx", R.string.shard_country_mexico, R.drawable.ic_flag_mx),
        NL("nl", R.string.shard_country_netherlands, R.drawable.ic_flag_nl),
        RU("ru", R.string.shard_country_russia, R.drawable.ic_flag_ru),
        US("us,xa", R.string.shard_country_united_states, R.drawable.ic_flag_us);

        companion object {
            const val CORE_SHARED_FILENAME = "matcher_tah.leveldb"

            fun takeIfCountry(code: String): String? {
                return if(values().any { it.codes().contains(code.lowercase()) }) code else null
            }

            fun forCode(code: String): ShardCountry {
                return values().first { it.codes().contains(code.lowercase()) }
            }
        }

        fun codes(): List<String> {
            return if(code.contains(",")){
                listOf(code) + code.split(",")
            }else listOf(code)
        }
    }

}

/**
 * Returns true only when a manifest index URL points at the expected Google Storage host (I6).
 *
 * Manifest URLs are stored as "<versionCode>:<url>" (e.g. the DEFAULT_MANIFEST_V3 constant).
 * Handing that straight to Uri.parse() produces an *opaque* reference with no authority, so
 * getHost() returns null and every legitimate manifest would be rejected - silently blocking
 * all music database downloads. The numeric prefix is therefore stripped before the authority
 * is read, and the host is compared case-insensitively.
 */
fun String.isTrustedShardsHost(): Boolean {
    return describeShardsHost().equals("storage.googleapis.com", ignoreCase = true)
}

/**
 * The host a manifest URL points at, with the "<versionCode>:" prefix removed first so the
 * authority can be read at all. Used both for the trust check and to report what was
 * actually found when that check rejects a manifest.
 */
fun String.describeShardsHost(): String {
    val url = substringAfter(':', "").takeIf { it.startsWith("http") } ?: this
    return url.substringAfter("://", "").substringBefore('/').substringAfterLast('@').substringBefore(':')
}

class ShardsRepositoryImpl(
    private val gson: Gson,
    private val context: Context,
    private val deviceConfigRepository: DeviceConfigRepository
): ShardsRepository {

    companion object {
        private const val TAG = "ShardsRepository"

        private val REGEX_INDEX_URLS = setOf(
            "(.*):https://storage.googleapis.com/music-iq-db/updatable_db_v3/(.*)-(.*)/manifest.json"
                .toRegex(),
            "(.*):https://storage.googleapis.com/music-iq-db/updatable_ytm_db/(.*)-(.*)/manifest.json"
                .toRegex()
        )

        private const val AUTHORITY = "com.google.android.as.pam.ambientmusic.leveldbprovider"
        private const val SCHEME = "content"
        private const val METHOD_COUNT = "count"
        private const val METHOD_COUNT_LEVELDB = "leveldb"
        private const val METHOD_COUNT_LINEAR = "linear"
        private const val METHOD_DOWNLOAD_STATE = "downloadstate"
        private const val TYPE_LINEAR_NORMAL = "linear.db"
        private const val TYPE_LINEAR_V3 = "linear_v3.db"

        private val CACHE_TIMEOUT = Duration.ofHours(12).toMillis()
        private const val CACHE_FILENAME = "shards_manifest_v3"

        private val URI_DOWNLOAD_STATE = Uri.Builder().apply {
            scheme(SCHEME)
            authority(AUTHORITY)
            path(METHOD_DOWNLOAD_STATE)
        }.build()

        val URI_LINEAR = Uri.Builder().apply {
            scheme(SCHEME)
            authority(AUTHORITY)
            path(METHOD_COUNT_LINEAR)
        }.build()
    }

    private val contentResolver = context.contentResolver
    private val shardsProvider = ShardsProvider.getShardsProvider()
    private val scope = MainScope()

    private val updatesCacheDir = File(context.cacheDir, "updates").apply {
        mkdirs()
    }

    private val linearChangeBus = context.contentReceiverAsFlow(URI_LINEAR)
        .map { System.currentTimeMillis() }
        .stateIn(scope, SharingStarted.Eagerly, System.currentTimeMillis())

    private fun queryActiveDownloads(): Int {
        val cursor = contentResolver.safeQuery(
            URI_DOWNLOAD_STATE, null, null, null, null
        )
        if(cursor == null){
            //Indistinguishable from "no downloads" to the UI, so at least make it visible
            //in logcat when Now Playing's provider cannot be reached at all.
            Log.w(TAG, "Could not query Now Playing download state - provider unavailable")
            return 0
        }
        return try {
            cursor.map {
                it.getInt(0)
            }.firstOrNull() ?: 0
        } finally {
            cursor.close()
        }
    }

    /**
     * How many downloads Now Playing reports as active.
     *
     * The provider only notifies when that *number* changes - never as bytes arrive - so
     * relying on the observer alone would leave the UI frozen on the same count for the
     * entire download, which reads as a stall even when data is flowing. Polling while a
     * download is active keeps elapsed time and transfer rate moving.
     */
    override fun getCurrentDownloads(): Flow<Int> = flow {
        var last = -1
        while(true) {
            val current = queryActiveDownloads()
            //Always emit a change; while downloading, emit every tick regardless so the
            //caller can recompute elapsed time and rate against an unchanged count.
            if(current != last || current > 0){
                last = current
                emit(current)
            }
            delay(if(current > 0) 1000L else 5000L)
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun isUpdateAvailable(clearCache: Boolean): Boolean = withContext(Dispatchers.IO) {
        val localShard = deviceConfigRepository.indexManifest.get().getUrlData() ?: run {
            Log.w(TAG, "Update check stopped at READ_LOCAL_INDEX: stored index URL was unparseable")
            return@withContext false
        }
        val remoteShard = (getRemoteShards(clearCache).first() as? ShardCheckResult.Available)?.remote
            ?: return@withContext false
        remoteShard.versionCode != localShard.first
    }

    private suspend fun getDatabaseTracksCount(): Int = withContext(Dispatchers.IO) {
        val uri = Uri.Builder().apply {
            scheme(SCHEME)
            authority(AUTHORITY)
            path(METHOD_COUNT)
            appendPath(METHOD_COUNT_LEVELDB)
        }.build()
        val cursor = contentResolver.safeQuery(
            uri, null, null, null, null
        ) ?: return@withContext 0
        val count = cursor.map {
            it.getInt(0)
        }.firstOrNull() ?: 0
        count.also {
            cursor.close()
        }
    }

    private fun getLinearTracksCount() = linearChangeBus.mapLatest {
        val type = if (isArmv7) {
            TYPE_LINEAR_NORMAL
        } else {
            TYPE_LINEAR_V3
        }
        val uri = Uri.Builder().apply {
            scheme(SCHEME)
            authority(AUTHORITY)
            path(METHOD_COUNT)
            appendPath(METHOD_COUNT_LINEAR)
            appendPath(type)
        }.build()
        val cursor = contentResolver.safeQuery(
            uri, null, null, null, null
        ) ?: return@mapLatest 0
        val count = cursor.map {
            it.getInt(0)
        }.firstOrNull() ?: 0
        count.also {
            cursor.close()
        }
    }.flowOn(Dispatchers.IO)

    private val localShards = combine(
        deviceConfigRepository.deviceCountry.asFlow(),
        deviceConfigRepository.extraLanguages.asFlow(),
        deviceConfigRepository.indexManifest.asFlow(),
        getLinearTracksCount()
    ) { _, _, index, personalisedTrackCount ->
        val primaryCountry = getPrimaryCountry()
        //If the primary is on automatic and changes, it may invalidate the extras
        val extraCountries = getExtraCountries()
            .filterNot { it == primaryCountry }
            .distinct()
        val trackCount = getDatabaseTracksCount()
        //A corrupt stored index URL degrades to a neutral default rather than crashing the
        //shards screen (C1).
        val urlData = index.getUrlData() ?: Pair(-1, LocalDateTime.now())
        LocalShardsState(
            urlData.first,
            urlData.second,
            listOf(primaryCountry) + extraCountries,
            trackCount,
            personalisedTrackCount
        )
    }.flowOn(Dispatchers.IO)

    private suspend fun getPrimaryCountry(): ShardCountry {
        return ShardCountry.forCode(deviceConfigRepository.getPrimaryLanguage())
    }

    private suspend fun getExtraCountries(): List<ShardCountry> {
        return deviceConfigRepository.getExtraLanguages().map {
            ShardCountry.forCode(it)
        }
    }

    /**
     * Obtains a manifest without doing any validation, so the caller can report exactly
     * which stage failed rather than collapsing every problem into a null.
     */
    private sealed class ManifestFetch {
        data class Ok(val manifest: ShardManifest, val fromCache: Boolean): ManifestFetch()
        data class Failed(val reason: String): ManifestFetch()
    }

    private fun fetchManifest(ignoreCache: Boolean): ManifestFetch {
        if(!ignoreCache){
            getShardsCache()?.let { return ManifestFetch.Ok(it, true) }
        }
        return try {
            val response = shardsProvider.getCompatibleShardsManifest().execute()
            when {
                !response.isSuccessful -> ManifestFetch.Failed("GitHub returned HTTP ${response.code()}")
                response.body() == null -> ManifestFetch.Failed("GitHub returned an empty manifest")
                else -> {
                    val body = response.body()!!
                    body.cacheManifest()
                    ManifestFetch.Ok(body, false)
                }
            }
        }catch (e: Exception){
            ManifestFetch.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    private var cachedDownloadTotal: Pair<String, Long>? = null

    /**
     * Sums the compressed size of the packs this device will fetch, so the UI can show a
     * real percentage. Now Playing's provider only reports how many downloads are active -
     * never how far along they are - so the pack manifest is the only source of a total.
     *
     * Returns -1 when the total could not be worked out, which leaves the bar indeterminate
     * rather than showing a number that would be wrong.
     */
    private suspend fun fetchDownloadTotalBytes(
        indexUrl: String,
        countries: List<ShardCountry>
    ): Long = withContext(Dispatchers.IO) {
        cachedDownloadTotal?.let { if(it.first == indexUrl) return@withContext it.second }
        //Stored as "<versionCode>:<url>"; the version prefix is not part of the URL.
        val url = indexUrl.substringAfter(':', "").takeIf { it.startsWith("http") } ?: indexUrl
        val json = try {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.inputStream.use { it.readBytes().decodeToString() }
        }catch (e: Exception){
            Log.w(TAG, "Could not read the shard pack manifest: ${e.message}")
            return@withContext -1L
        }
        val total = try {
            gson.fromJson(json, ShardPackManifest::class.java)
                ?.totalBytesFor(countries.map { it.code })
        }catch (e: Exception){
            Log.w(TAG, "Could not parse the shard pack manifest: ${e.message}")
            null
        }
        if(total == null){
            Log.w(TAG, "No shard pack total available for ${countries.map { it.code }}")
            return@withContext -1L
        }
        Log.i(TAG, "Shard pack download total is $total bytes")
        cachedDownloadTotal = indexUrl to total
        total
    }

    private fun getRemoteShards(ignoreCache: Boolean): Flow<ShardCheckResult> = flow {
        //Step 1 of 4: get a manifest, preferring the on-disk cache. Bound through a `when`
        //rather than an `if (is Failed) return`, so the success branch is typed explicitly
        //and the members below do not depend on an implicit smart cast.
        val ok = when(val fetch = fetchManifest(ignoreCache)){
            is ManifestFetch.Failed -> {
                Log.w(TAG, "Update check stopped at FETCH_MANIFEST: ${fetch.reason}")
                emit(ShardCheckResult.Failed(ShardCheckStep.FETCH_MANIFEST, fetch.reason))
                return@flow
            }
            is ManifestFetch.Ok -> fetch
        }
        Log.d(TAG, "Manifest ${if(ok.fromCache) "loaded from cache" else "fetched from network"}")
        val shards = ok.manifest

        //Step 2 of 4: only trust manifests served from the expected Google Storage host (I6).
        //A manifest pointing elsewhere (tampered/MITM) must not be acted on.
        if(!shards.url.isTrustedShardsHost()){
            val found = shards.url.describeShardsHost()
            Log.w(TAG, "Update check stopped at VERIFY_HOST: expected storage.googleapis.com, found '$found'")
            emit(ShardCheckResult.Failed(
                ShardCheckStep.VERIFY_HOST,
                "Expected storage.googleapis.com, found ${found.ifEmpty { "no host" }}"
            ))
            return@flow
        }

        //Step 3 of 4: the URL must carry a version code and build date we understand.
        val urlData = shards.url.getUrlData() ?: run {
            Log.w(TAG, "Update check stopped at PARSE_MANIFEST_URL: ${shards.url.take(120)}")
            emit(ShardCheckResult.Failed(
                ShardCheckStep.PARSE_MANIFEST_URL,
                "Manifest URL was not in the expected format"
            ))
            return@flow
        }
        Log.i(TAG, "Update check passed: remote database v${urlData.first}")
        emit(ShardCheckResult.Available(RemoteShardsState(
            urlData.first,
            urlData.second,
            shards.url
        )))
    }.flowOn(Dispatchers.IO)

    private fun ShardsProvider.getCompatibleShardsManifest(): Call<ShardManifest> {
        return if (isArmv7) {
            getShardsManifest()
        } else {
            getShardsManifestV3()
        }
    }

    override fun getShardsState(clearCache: Boolean): Flow<ShardsState> = flow {
        emit(combine(
            localShards, getRemoteShards(clearCache)
        ) { local, result ->
            val available = (result as? ShardCheckResult.Available)?.remote
            //Step 4 of 4: an unreadable stored index stops the check even when the remote
            //manifest was fine. Only reported once the earlier steps have passed, so the
            //step shown is genuinely the first one that failed.
            val checkResult = when {
                result is ShardCheckResult.Failed -> result
                local.versionCode < 0 -> {
                    Log.w(TAG, "Update check stopped at READ_LOCAL_INDEX: stored index URL was unparseable")
                    ShardCheckResult.Failed(
                        ShardCheckStep.READ_LOCAL_INDEX,
                        "Stored database index could not be read"
                    )
                }
                available != null && local.versionCode == available.versionCode -> {
                    ShardCheckResult.UpToDate
                }
                else -> result
            }
            //The pack manifest is only worth fetching when there is a remote to fetch, and
            //it is cached by URL so a reload does not repeat the request.
            val totalBytes = available?.let {
                fetchDownloadTotalBytes(it.url, local.selectedCountries)
            } ?: -1L
            ShardsState(
                local = local,
                remote = available,
                updateAvailable = available != null && local.versionCode != available.versionCode,
                checkResult = checkResult,
                downloadTotalBytes = totalBytes
            )
        }.first())
    }

    private fun String.getUrlData(): Pair<Int, LocalDateTime>? {
        val result = parseShardsUrl() ?: return null
        return try {
            val version = result.groupValues[1].toInt()
            val date = result.groupValues[2]
            val time = result.groupValues[3]
            val parsedDate = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
                .withZone(ZoneId.systemDefault())
                .parse(date + time)
            val localDate = Instant.from(parsedDate).let {
                LocalDateTime.ofInstant(it, ZoneId.systemDefault())
            }
            Pair(version, localDate)
        } catch (e: Exception) {
            //A corrupt/stale stored manifest URL should never crash the updater (C1);
            //callers fall back to "no update" / a neutral default instead.
            null
        }
    }

    private fun String.parseShardsUrl(): MatchResult? {
        REGEX_INDEX_URLS.forEach {
            if(it.matches(this)){
                return it.find(this)
            }
        }
        return null
    }

    private fun getShardsCache(): ShardManifest? {
        val file = File(updatesCacheDir, CACHE_FILENAME)
        if(!file.exists()) return null
        val cachedShardManifest = try {
            gson.fromJson(file.readText(), CachedShardManifest::class.java)
        }catch (e: Exception){
            null
        } ?: return null
        val cacheAge = Duration.between(
            Instant.ofEpochMilli(cachedShardManifest.timestamp), Instant.now()
        ).toMillis()
        if(cacheAge > CACHE_TIMEOUT) return null
        return cachedShardManifest.shardManifest
    }

    private fun ShardManifest.cacheManifest() {
        val file = File(updatesCacheDir, CACHE_FILENAME)
        val cachedRelease = gson.toJson(CachedShardManifest(System.currentTimeMillis(), this))
        file.writeText(cachedRelease)
    }

}