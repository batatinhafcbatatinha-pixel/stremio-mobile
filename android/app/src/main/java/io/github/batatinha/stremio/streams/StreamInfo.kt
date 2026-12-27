package io.github.batatinha.stremio.streams

import android.media.MediaCodecList
import io.github.batatinha.stremio.core.StreamItem
import kotlin.math.ln
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.log2

/**
 * What a stream's name and description say about it (Torrentio and most
 * addons write it as text): resolution, HDR, codec, source, audio, size,
 * seeders and dubbed audio. Read once per stream; plain regexes, no I/O.
 */
data class StreamInfo(
    val resolution: Int?,          // vertical lines: 2160, 1080, 720, 480
    val hdr: String?,              // "DV", "HDR10+", "HDR10", "HDR", "HLG"
    val dolbyVisionOnly: Boolean,  // DV without an HDR10 base layer: wrong colors here
    val codec: String?,            // "HEVC", "AV1", "H.264"
    val source: String?,           // "REMUX", "BluRay", "WEB-DL", "WEBRip", "HDTV", "CAM"
    val audio: String?,            // "Atmos", "TrueHD", "DTS", "DD+", "DD", "AAC" + channels
    val sizeBytes: Long?,
    val seeders: Int?,
    val portugueseAudio: Boolean,  // dubbed / dual audio with Portuguese
    val title: String?,            // the release name, first line of the description
    val debrid: Debrid?,           // served by a debrid service: seeders do not matter
    val listedSeeders: Int? = null, // the addon's number, when [seeders] was counted now
) {
    /** [RD+] / ⚡: already in the debrid cache, plays at once. [RD⬇️]: it would have to download first. */
    enum class Debrid { Cached, Uncached }

    /** Why the phone may not play it smoothly; null when it should. */
    val warning: Warning?
        get() = when {
            dolbyVisionOnly -> Warning.DolbyVision
            codec == "AV1" && !Decoders.av1 -> Warning.SoftwareAv1
            codec == "HEVC" && !Decoders.hevc -> Warning.SoftwareHevc
            resolution == 2160 && !Decoders.uhd(codec) -> Warning.No4k
            source == "CAM" -> Warning.Cam
            else -> null
        }

    /** Higher is better for a phone: 1080p, seeded, Portuguese audio, decodes in hardware. */
    val score: Double
        get() {
            var s = when (resolution) {
                1080 -> 40.0
                2160 -> 34.0 // sharp, but heavy on data and battery for a 6" screen
                720 -> 30.0
                null -> 18.0
                else -> 12.0
            }
            when (debrid) {
                Debrid.Cached -> s += 45 // straight from the debrid server: beats any swarm
                Debrid.Uncached -> s -= 25
                null -> seeders?.let { s += if (it == 0) -40.0 else ln(it + 1.0) * 5 }
            }
            if (portugueseAudio) s += 8
            if (source == "REMUX") s -= 6 // huge files, no visible gain on a phone
            if (source == "CAM") s -= 50
            warning?.let { s -= if (it == Warning.DolbyVision || it == Warning.SoftwareAv1 || it == Warning.No4k) 30 else 15 }
            return s
        }

    /** The picture would come out wrong or never keep up: colors of Dolby Vision alone, 4K without a decoder for it. */
    val unplayable: Boolean
        get() = dolbyVisionOnly || resolution == 2160 && !Decoders.uhd(codec)

    /** About how much the file takes, in Mbps. */
    fun mbps(runtimeMs: Long?): Double {
        val res = resolution ?: 480
        return bitrateMbps(runtimeMs) ?: when {
            res >= 2160 -> 20.0
            res >= 1080 -> 8.0
            res >= 720 -> 4.0
            else -> 1.5
        }
    }

    enum class Warning { DolbyVision, SoftwareAv1, SoftwareHevc, No4k, Cam }

    /** Video bitrate (Mbps) from the size and the runtime; null when unknown or absurd (a season pack). */
    fun bitrateMbps(runtimeMs: Long?): Double? {
        val size = sizeBytes ?: return null
        if (runtimeMs == null || runtimeMs <= 0) return null
        return (size * 8.0 / (runtimeMs / 1000.0) / 1_000_000).takeIf { it > 0.3 && it < 150 }
    }

    /**
     * Best combination, the same rule as the TV and Web apps: the best picture
     * and bitrate that will play without stopping on this connection, with
     * plenty of seeders, on this phone.
     */
    fun bestScore(runtimeMs: Long?, internetMbps: Double): Double {
        val res = resolution ?: 720
        val bitrate = bitrateMbps(runtimeMs) ?: when {
            res >= 2160 -> 20.0
            res >= 1080 -> 8.0
            res >= 720 -> 4.0
            else -> 1.5
        }
        val torrent = debrid != Debrid.Cached && seeders != null
        val listed = (if (pack) PACK_SHARE else 1.0) * (seeders ?: 0)
        // A torrent's arrival in a bad case, measured on real swarms (see torrentMbps).
        val arrival = if (torrent) torrentMbps(listed, internetMbps) else internetMbps
        // What would stop to load is out of the running; the further, the lower.
        val headroom = arrival / (bitrate * if (torrent) TORRENT_HEADROOM else LINK_HEADROOM)
        val stalls = if (headroom >= 1) 0.0 else STALL_PENALTY + 40 * (1 - headroom)
        // Among files that play, the swarm most likely to be alive.
        val swarm = if (torrent) 8 * (aliveChance(listed) - 1) - if (seeders == 0) 10 else 0 else 2.0
        val sourceScore = when (source) {
            "REMUX" -> 6.0; "BluRay" -> 5.0; "WEB-DL" -> 4.0; "WEBRip" -> 3.0; "HDTV" -> 2.0; "CAM" -> -10.0; else -> 2.0
        }
        val quality = (resolution ?: 600) / 100.0 + (if (hdr != null) 3 else 0) + (if (hdr == "DV") 1 else 0) +
            sourceScore + (sizeBytes?.let { minOf(4.0, it / (8.0 * 1024 * 1024 * 1024)) } ?: 0.0)
        val issues = when (warning) {
            null, Warning.Cam -> 0.0
            Warning.SoftwareHevc -> 4.0
            else -> 8.0
        } + (if (debrid == Debrid.Uncached) 6.0 else 0.0) +
            (if (foreign) FOREIGN_PENALTY else 0.0) - (if (portugueseAudio) 2.0 else 0.0)
        return quality + 2 * log2(1 + bitrate) + swarm - stalls - issues
    }

    /** A torrent of many films: its seeders mostly fetch the others. */
    val pack: Boolean get() = title?.let { packName.containsMatchIn(it) } == true

    /** Named in Cyrillic (a Russian tracker) without Portuguese: the first audio is a Russian dub. */
    val foreign: Boolean get() = !portugueseAudio && title?.let { cyrillic.containsMatchIn(it) } == true

    companion object {
        // Measured on real swarms (33 Torrentio torrents, 50 s each, 60 Mbps line),
        // the same constants as the web and TV apps (rank.js): with 15 listed
        // seeders or fewer most sent nothing, 16 to 60 about 10 Mbps in a bad
        // case, more than 60 about 23.
        const val TORRENT_SHARE = 0.4
        const val TORRENT_HEADROOM = 1.2
        const val LINK_HEADROOM = 1.5
        const val STALL_PENALTY = 25.0
        const val PACK_SHARE = 0.02
        const val FOREIGN_PENALTY = 10.0

        fun torrentMbps(listed: Double, internetMbps: Double): Double =
            if (listed <= 5) 0.0 else TORRENT_SHARE * internetMbps * (1 - exp(-(listed - 5) / 40))

        fun aliveChance(listed: Double): Double = if (listed <= 5) 0.0 else 1 - exp(-(listed - 5) / 25)

        private val packName = Regex("""\b(collection|cole[çc][ãa]o|pack|trilog(y|ia)|quadrilogy|saga|part \d+ of \d+|\d{2,} (movies|films|videos|filmes))\b""", RegexOption.IGNORE_CASE)
        private val cyrillic = Regex("""[\u0400-\u04FF]""")
        private val cache = HashMap<StreamItem, StreamInfo>()

        fun of(stream: StreamItem): StreamInfo = synchronized(cache) {
            if (cache.size > 3000) cache.clear()
            cache.getOrPut(stream) { parse(stream) }
        }

        private val res2160 = Regex("""\b(2160p|4k|uhd)\b""", RegexOption.IGNORE_CASE)
        private val resP = Regex("""\b(1080|720|576|480|360)p\b""", RegexOption.IGNORE_CASE)
        private val dv = Regex("""\b(dv|dovi|dolby[ .]?vision)\b""", RegexOption.IGNORE_CASE)
        private val hdr10p = Regex("""\bhdr10(\+|plus)""", RegexOption.IGNORE_CASE)
        private val hdr10 = Regex("""\bhdr10\b""", RegexOption.IGNORE_CASE)
        private val hdr = Regex("""\bhdr\b""", RegexOption.IGNORE_CASE)
        private val hlg = Regex("""\bhlg\b""", RegexOption.IGNORE_CASE)
        private val hevc = Regex("""\b(hevc|[xh][ .]?265)\b""", RegexOption.IGNORE_CASE)
        private val av1 = Regex("""\bav1\b""", RegexOption.IGNORE_CASE)
        private val vp9 = Regex("""\bvp9\b""", RegexOption.IGNORE_CASE)
        private val hdrip = Regex("""\b(hdrip|dvdrip|dvd)\b""", RegexOption.IGNORE_CASE)
        private val chN = Regex("""\b([268])ch\b""", RegexOption.IGNORE_CASE)
        private val cachedMark = Regex("""\[(RD|AD|PM|TB|DL|ED|OC|PP)\+\]|⚡""")
        private val uncachedMark = Regex("""\[(RD|AD|PM|TB|DL|ED|OC|PP)\s*(⬇️?|download)\]""", RegexOption.IGNORE_CASE)
        private val leadingIcon = Regex("""^[\p{So}\p{Cn}️\s]+""")
        private val avc = Regex("""\b(avc|[xh][ .]?264)\b""", RegexOption.IGNORE_CASE)
        private val remux = Regex("""\bremux\b""", RegexOption.IGNORE_CASE)
        private val bluray = Regex("""\b(blu-?ray|bdrip|brrip|bdremux|bd)\b""", RegexOption.IGNORE_CASE)
        private val webdl = Regex("""\bweb[ .-]?dl\b""", RegexOption.IGNORE_CASE)
        private val webrip = Regex("""\bweb[ .-]?rip\b|\bweb\b""", RegexOption.IGNORE_CASE)
        private val hdtv = Regex("""\bhdtv\b""", RegexOption.IGNORE_CASE)
        private val cam = Regex("""\b(cam|camrip|hdcam|ts|telesync|hdts)\b""", RegexOption.IGNORE_CASE)
        private val atmos = Regex("""\batmos\b""", RegexOption.IGNORE_CASE)
        private val truehd = Regex("""\btrue-?hd\b""", RegexOption.IGNORE_CASE)
        private val dts = Regex("""\bdts(-?hd|-?x)?\b""", RegexOption.IGNORE_CASE)
        private val ddp = Regex("""\b(ddp|dd\+|e-?ac-?3)""", RegexOption.IGNORE_CASE)
        private val dd = Regex("""\b(dd|ac-?3)\b""", RegexOption.IGNORE_CASE)
        private val aac = Regex("""\baac\b""", RegexOption.IGNORE_CASE)
        private val channels = Regex("""\b([257])[ .]([01])\b""")
        private val size = Regex("""([\d.,]+)\s*(TB|GB|MB)\b""", RegexOption.IGNORE_CASE)
        private val seeds = Regex("""👤\s*(\d+)""")
        private val portuguese = Regex("""\b(dublado|dual[ .-]?[áa]udio|pt-?br|portugu[eê]s|nacional)\b""", RegexOption.IGNORE_CASE)
        private val portugueseFlag = Regex("""🇧🇷|🇵🇹""")
        // A flag is two regional indicator symbols (surrogate pairs in Kotlin strings).
        private val flag = Regex("""(?:\uD83C[\uDDE6-\uDDFF]){2}""")

        private fun parse(stream: StreamItem): StreamInfo {
            val text = listOfNotNull(stream.name, stream.description).joinToString("\n")
            val resolution = when {
                res2160.containsMatchIn(text) -> 2160
                else -> resP.find(text)?.groupValues?.get(1)?.toIntOrNull()
            }
            val hasDv = dv.containsMatchIn(text)
            val hdrName = when {
                hasDv -> "DV"
                hdr10p.containsMatchIn(text) -> "HDR10+"
                hdr10.containsMatchIn(text) -> "HDR10"
                hlg.containsMatchIn(text) -> "HLG"
                hdr.containsMatchIn(text) -> "HDR"
                else -> null
            }
            val audioName = when {
                atmos.containsMatchIn(text) -> "Atmos"
                truehd.containsMatchIn(text) -> "TrueHD"
                dts.containsMatchIn(text) -> "DTS"
                ddp.containsMatchIn(text) -> "DD+"
                dd.containsMatchIn(text) -> "DD"
                aac.containsMatchIn(text) -> "AAC"
                else -> null
            }
            val ch = channels.find(text)?.let { "${it.groupValues[1]}.${it.groupValues[2]}" }
                ?: chN.find(text)?.let { m -> when (m.groupValues[1]) { "8" -> "7.1"; "6" -> "5.1"; else -> "2.0" } }
            val name = stream.name.orEmpty()
            return StreamInfo(
                resolution = resolution,
                hdr = hdrName,
                dolbyVisionOnly = hasDv && !hdr10.containsMatchIn(text) && !hdr10p.containsMatchIn(text) &&
                    !Regex("""\bhdr\b""", RegexOption.IGNORE_CASE).containsMatchIn(text),
                codec = when {
                    av1.containsMatchIn(text) -> "AV1"
                    vp9.containsMatchIn(text) -> "VP9"
                    hevc.containsMatchIn(text) -> "HEVC"
                    avc.containsMatchIn(text) -> "H.264"
                    else -> null
                },
                source = when {
                    remux.containsMatchIn(text) -> "REMUX"
                    webdl.containsMatchIn(text) -> "WEB-DL"
                    bluray.containsMatchIn(text) -> "BluRay"
                    webrip.containsMatchIn(text) -> "WEBRip"
                    hdtv.containsMatchIn(text) -> "HDTV"
                    hdrip.containsMatchIn(text) -> "HDRip"
                    cam.containsMatchIn(text) -> "CAM"
                    else -> null
                },
                audio = listOfNotNull(audioName, ch).joinToString(" ").ifEmpty { null },
                sizeBytes = size.findAll(text).lastOrNull()?.let { m ->
                    val n = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return@let null
                    val unit = when (m.groupValues[2].uppercase()) { "TB" -> 1e12; "GB" -> 1e9; else -> 1e6 }
                    (n * unit).toLong()
                },
                seeders = seeds.find(text)?.groupValues?.get(1)?.toIntOrNull(),
                // Addons list a release's languages as flags, subtitles included: a Portuguese
                // flag says "audio" only among a few (dual audio), not among twenty.
                portugueseAudio = portuguese.containsMatchIn(text) ||
                    portugueseFlag.containsMatchIn(text) && flag.findAll(text).count() <= 3,
                title = stream.description?.lineSequence()
                    ?.map { it.replace(leadingIcon, "").trim() }
                    ?.firstOrNull { it.isNotBlank() && !it.contains("👤") && !it.contains("💾") },
                debrid = when {
                    cachedMark.containsMatchIn(name) -> Debrid.Cached
                    uncachedMark.containsMatchIn(name) -> Debrid.Uncached
                    else -> null
                },
            )
        }
    }
}

/** Hardware video decoders on this phone, looked up once. */
object Decoders {
    private val decoders by lazy {
        runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { !it.isEncoder && (android.os.Build.VERSION.SDK_INT < 29 || it.isHardwareAccelerated) }
                // Before Android 10 software decoders are not marked: their names tell.
                .filter { android.os.Build.VERSION.SDK_INT >= 29 || !it.name.lowercase().let { n -> n.startsWith("omx.google.") || n.startsWith("c2.android.") } }
        }.getOrDefault(emptyList())
    }
    private val types: Set<String> by lazy {
        decoders.flatMap { it.supportedTypes.toList() }.map { it.lowercase() }.toSet()
    }
    private val uhdTypes: Set<String> by lazy {
        decoders.flatMap { info ->
            info.supportedTypes.filter { type ->
                runCatching {
                    info.getCapabilitiesForType(type).videoCapabilities?.areSizeAndRateSupported(3840, 2160, 24.0) == true
                }.getOrDefault(false)
            }
        }.map { it.lowercase() }.toSet()
    }
    fun supports(codec: String, width: Int, height: Int, fps: Double): Boolean {
        val mime = when (codec.lowercase()) {
            "h264", "avc" -> "video/avc"
            "hevc", "h265" -> "video/hevc"
            "av1" -> "video/av01"
            "vp9" -> "video/x-vnd.on2.vp9"
            else -> return true // Unknown capability must not force conversion.
        }
        return decoders.any { info ->
            runCatching { info.getCapabilitiesForType(mime).videoCapabilities
                ?.areSizeAndRateSupported(width, height, fps.takeIf { it.isFinite() && it > 0 } ?: 24.0) == true
            }.getOrDefault(false)
        }
    }

    val hevc get() = "video/hevc" in types
    val av1 get() = "video/av01" in types

    /** A hardware decoder plays 4K (2160p at 24 fps) in [codec] ("HEVC", "AV1", "H.264"...; null: unknown, HEVC assumed). */
    fun uhd(codec: String?): Boolean = when (codec) {
        "AV1" -> "video/av01" in uhdTypes
        "VP9" -> "video/x-vnd.on2.vp9" in uhdTypes
        "H.264" -> "video/avc" in uhdTypes
        else -> "video/hevc" in uhdTypes
    }
}

/** How the details page orders streams. */
enum class StreamSort { Addon, Best, Recommended, Quality, Size, Seeders }

/** A stream with where it is in the details model (group, index), for playing it. */
data class Ranked(val group: Int, val index: Int, val addon: String, val stream: StreamItem, val info: StreamInfo)

/** What one seeder sends at best, and up to how many listed ones the count is trusted (the same as core's seeders.rs). */
private const val SEEDER_MBPS = 8
private const val LISTED_FEW = 15

/**
 * Without the streams that would only end in an error: a picture this phone
 * does not play, or a torrent whose seeders right now ([counted], by hash)
 * cannot keep up. Not counted: it stays. When nothing better is left, all stay.
 */
fun playableOnly(all: List<Ranked>, counted: Map<String, Int>, runtimeMs: Long?): List<Ranked> {
    val plays = all.filterNot { it.info.unplayable }.ifEmpty { all }
    return plays.filterNot { (_, _, _, stream, info) ->
        val seeders = stream.infoHash?.let(counted::get)
        seeders != null && info.debrid != StreamInfo.Debrid.Cached && (info.listedSeeders ?: 0) <= LISTED_FEW &&
            seeders * SEEDER_MBPS < info.mbps(runtimeMs)
    }.ifEmpty { plays }
}

/** [runtimeMs] and [internetMbps] are for [StreamSort.Best]: each file's bitrate against the connection; [counted]: seeders now, by hash. */
fun rank(groups: List<io.github.batatinha.stremio.core.StreamGroup>, sort: StreamSort, runtimeMs: Long? = null, internetMbps: Double = NetworkSpeed.DEFAULT_MBPS, counted: Map<String, Int> = emptyMap()): List<Ranked> {
    val listed = groups.flatMapIndexed { g, group ->
        group.streams.mapIndexed { i, s ->
            val info = StreamInfo.of(s)
            val now = s.infoHash?.let(counted::get)
            Ranked(g, i, group.addon, s, if (now == null) info else info.copy(seeders = now, listedSeeders = info.seeders))
        }
    }
    val all = playableOnly(listed, counted, runtimeMs)
    return when (sort) {
        StreamSort.Addon -> all
        StreamSort.Best -> all.sortedByDescending { it.info.bestScore(runtimeMs, internetMbps) }
        StreamSort.Recommended -> all.sortedByDescending { it.info.score }
        StreamSort.Quality -> all.sortedWith(
            compareByDescending<Ranked> { it.info.resolution ?: 0 }
                .thenByDescending { if (it.info.hdr != null) 1 else 0 }
                .thenByDescending { it.info.sizeBytes ?: 0L },
        )
        StreamSort.Size -> all.sortedByDescending { it.info.sizeBytes ?: 0L }
        StreamSort.Seeders -> all.sortedByDescending { it.info.seeders ?: -1 }
    }
}

/**
 * The streams in the order the user saw them when they pressed play, so the
 * player can move to the next one when a stream fails to open.
 */
object StreamQueue {
    @Volatile var list: List<Ranked> = emptyList()
    @Volatile var position: Int = -1

    val hasNext get() = position + 1 in list.indices

    fun next(): Ranked? = list.getOrNull(position + 1)?.also { position++ }
}
