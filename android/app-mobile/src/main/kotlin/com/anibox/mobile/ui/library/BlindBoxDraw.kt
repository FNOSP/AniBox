package com.anibox.mobile.ui.library

import androidx.compose.ui.graphics.Color
import com.anibox.core.model.DiscoverMediaItem
import com.anibox.core.model.FnMediaItem
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * 1:1 对齐桌面端 blindBoxDraw.ts + packThemes.ts 的 6 档稀有度与视觉色板：
 * N(10) / R(17) / SR(20) / SSR(22) / UR(19) / 隐藏款(12)
 */
enum class BlindBoxRarity(
    val rank: Int,
    val label: String,
    val weight: Int,
    val minScore: Double,
    val maxScore: Double,
    val peekName: String,
    val auraColor: Color,
    val shockColor: Color,
    val frameColors: List<Color>,
    val edgeColor: Color,
    val textColor: Color,
    val windowStart: Color,
    val windowEnd: Color,
) {
    N(
        rank = 1,
        label = "N",
        weight = 10,
        minScore = 1.0,
        maxScore = 3.0,
        peekName = "片库常规",
        auraColor = Color(0x57CED6E2),
        shockColor = Color(0xFFE8EDF5),
        frameColors = listOf(Color(0xFFE6EAF0), Color(0xFFC8D0DA), Color(0xFF9AA6B4)),
        edgeColor = Color(0xFF8B96A4),
        textColor = Color.White,
        windowStart = Color(0xFF2A3038),
        windowEnd = Color(0xFF171B21),
    ),
    R(
        rank = 2,
        label = "R",
        weight = 17,
        minScore = 3.5,
        maxScore = 5.0,
        peekName = "银闪",
        auraColor = Color(0xFFCFD8E4),
        shockColor = Color(0xFFDBE4F0),
        frameColors = listOf(Color(0xFFDFE6EF), Color(0xFFAAB6C6), Color(0xFF7D8A9C)),
        edgeColor = Color(0xFF6F7D90),
        textColor = Color.White,
        windowStart = Color(0xFF262C36),
        windowEnd = Color(0xFF14181F),
    ),
    SR(
        rank = 3,
        label = "SR",
        weight = 20,
        minScore = 5.5,
        maxScore = 7.0,
        peekName = "蓝紫微光",
        auraColor = Color(0xFF6F7BFF),
        shockColor = Color(0xFF8F9BFF),
        frameColors = listOf(Color(0xFF4A4FD8), Color(0xFF2B2A86), Color(0xFF14123F)),
        edgeColor = Color(0xFF6F7BFF),
        textColor = Color.White,
        windowStart = Color(0xFF1A1D5C),
        windowEnd = Color(0xFF0A0A28),
    ),
    SSR(
        rank = 4,
        label = "SSR",
        weight = 22,
        minScore = 7.5,
        maxScore = 8.5,
        peekName = "金色烫印",
        auraColor = Color(0xFFFFC02E),
        shockColor = Color(0xFFFFD454),
        frameColors = listOf(
            Color(0xFFFFE9A8),
            Color(0xFFE0A83A),
            Color(0xFFFFF3CC),
            Color(0xFFC98A22),
            Color(0xFFF2CE78),
        ),
        edgeColor = Color(0xFFD69A28),
        textColor = Color(0xFFFFF6D8),
        windowStart = Color(0xFF3F2410),
        windowEnd = Color(0xFF1C0E06),
    ),
    UR(
        rank = 5,
        label = "UR",
        weight = 19,
        minScore = 9.0,
        maxScore = 9.5,
        peekName = "全息虹彩",
        auraColor = Color(0xFFFF5CD6),
        shockColor = Color(0xFFFF7AE6),
        frameColors = listOf(
            Color(0xFF2A2440),
            Color(0xFF4B3A78),
            Color(0xFF1D1A30),
            Color(0xFF36517A),
            Color(0xFF191627),
        ),
        edgeColor = Color(0xFFD4AF5A),
        textColor = Color(0xFFFFF5D6),
        windowStart = Color(0xFF12101F),
        windowEnd = Color(0xFF2A1D48),
    ),
    HIDDEN(
        rank = 6,
        label = "隐藏款",
        weight = 12,
        minScore = 9.6,
        maxScore = 9.9,
        peekName = "秘藏编号款",
        auraColor = Color(0xFFFFB347),
        shockColor = Color(0xFFFFD27A),
        frameColors = listOf(
            Color(0xFF17151C),
            Color(0xFF2B2733),
            Color(0xFF0C0B10),
            Color(0xFF332C26),
            Color(0xFF12100F),
        ),
        edgeColor = Color(0xFFD9A95C),
        textColor = Color(0xFFFFE9C4),
        windowStart = Color(0xFF0E0D12),
        windowEnd = Color(0xFF241F1C),
    ),
}

enum class BlindBoxFilterMode(val label: String) {
    UNWATCHED("片库未看"),
    MIXED("混合盲盒"),
    TRENDING("热门新剧"),
}

enum class BlindBoxSource {
    LIBRARY,
    TRENDING,
}

enum class BlindBoxFoilVariant(val label: String) {
    REVERSE("逆闪典藏"),
    PRISM("棱镜星尘"),
}

data class BlindBoxPackTheme(
    val name: String,
    val code: String,
    val color: Color,
    val highlight: Color,
    val shadow: Color,
)

val BLIND_BOX_THEMES = listOf(
    BlindBoxPackTheme("COBALT", "CBL-01", Color(0xFF1E38DC), Color(0xFF7BA2FF), Color(0xFF081042)),
    BlindBoxPackTheme("CRIMSON", "CRM-02", Color(0xFFCC292B), Color(0xFFFF8566), Color(0xFF3D070C)),
    BlindBoxPackTheme("VIOLET", "VLT-03", Color(0xFF5928DB), Color(0xFFB594FF), Color(0xFF180742)),
    BlindBoxPackTheme("EMERALD", "EMR-04", Color(0xFF0B7D5E), Color(0xFF63EBB9), Color(0xFF04291F)),
    BlindBoxPackTheme("OBSIDIAN", "OBS-05", Color(0xFF1D2336), Color(0xFF8A9BC4), Color(0xFF070912)),
    BlindBoxPackTheme("ROSE", "RSE-06", Color(0xFFC42B74), Color(0xFFFF91C7), Color(0xFF3D0823)),
)

data class BlindBoxCardEntry(
    val key: String,
    val source: BlindBoxSource,
    val title: String,
    val posterPath: String?,
    val libraryItem: FnMediaItem? = null,
    val discoverItem: DiscoverMediaItem? = null,
    val rarity: BlindBoxRarity,
    val cardScore: Double,
    val realRating: Double,
    val watched: Boolean,
    val mediaKind: String, // "movie" | "tv"
    val year: String,
    val kindLabel: String,
    val metaLine: String,
    val serialText: String,
    val foilVariant: BlindBoxFoilVariant? = null,
) {
    val foilLabel: String? get() = foilVariant?.label
}

data class BlindBoxPackRoll(
    val entries: List<BlindBoxCardEntry>,
    val isGodPack: Boolean,
    val maxRank: Int,
    val topRarity: BlindBoxRarity,
)

/**
 * 1:1 对齐桌面端 blindBoxDraw.ts 的 5 连盲盒抽取纯函数引擎：
 * - 支持 recentKeys 防连续重复
 * - 电影 / 剧集均衡交替，有海报优先
 * - 混合盲盒优先 3 张片库未看 + 2 张热门榜单
 * - 最高稀有度自动安排在中间第 2~4 槽
 */
fun drawBlindBoxPack(
    libItems: List<FnMediaItem>,
    trendingItems: List<DiscoverMediaItem>,
    libIndex: Map<String, FnMediaItem>,
    mode: BlindBoxFilterMode,
    recentKeys: Set<String> = emptySet(),
    count: Int = 5,
): BlindBoxPackRoll {
    val libPool = libItems.distinctBy { it.guid }.filter { it.guid.isNotBlank() && it.title.isNotBlank() }
    val unwatched = libPool.filter { it.watchedSec <= 5.0 }
    val watched = libPool.filter { it.watchedSec > 5.0 }
    val notInLibTrending = trendingItems
        .distinctBy { "${it.mediaType}_${it.tmdbId}" }
        .filter { it.title.isNotBlank() && DiscoverMatcher.findInLib(libIndex, it) == null }

    val pickedKeys = mutableSetOf<String>()
    val rawEntries = mutableListOf<BlindBoxCardEntry>()

    when (mode) {
        BlindBoxFilterMode.TRENDING -> {
            val pickedT = pickFromTrending(notInLibTrending, count, pickedKeys, recentKeys)
            rawEntries += pickedT.map(::makeTrendingEntry)
            if (rawEntries.size < count) {
                val fill = pickFromLibrary(unwatched, count - rawEntries.size, pickedKeys, recentKeys)
                rawEntries += fill.map(::makeLibraryEntry)
            }
            if (rawEntries.size < count) {
                val fillW = pickFromLibrary(watched, count - rawEntries.size, pickedKeys, recentKeys)
                rawEntries += fillW.map(::makeLibraryEntry)
            }
        }
        BlindBoxFilterMode.MIXED -> {
            val libTarget = if (notInLibTrending.isNotEmpty()) minOf(3, count) else count
            val pickedL = pickFromLibrary(unwatched, libTarget, pickedKeys, recentKeys)
            rawEntries += pickedL.map(::makeLibraryEntry)
            val pickedT = pickFromTrending(notInLibTrending, count - rawEntries.size, pickedKeys, recentKeys)
            rawEntries += pickedT.map(::makeTrendingEntry)
            if (rawEntries.size < count) {
                val fillL = pickFromLibrary(libPool, count - rawEntries.size, pickedKeys, recentKeys)
                rawEntries += fillL.map(::makeLibraryEntry)
            }
        }
        BlindBoxFilterMode.UNWATCHED -> {
            val pickedU = pickFromLibrary(unwatched, count, pickedKeys, recentKeys)
            rawEntries += pickedU.map(::makeLibraryEntry)
            if (rawEntries.size < count && watched.isNotEmpty()) {
                val fillW = pickFromLibrary(watched, count - rawEntries.size, pickedKeys, recentKeys)
                rawEntries += fillW.map(::makeLibraryEntry)
            }
            if (rawEntries.size < count && notInLibTrending.isNotEmpty()) {
                val fillT = pickFromTrending(notInLibTrending, count - rawEntries.size, pickedKeys, recentKeys)
                rawEntries += fillT.map(::makeTrendingEntry)
            }
        }
    }

    if (rawEntries.isEmpty()) {
        return BlindBoxPackRoll(
            entries = emptyList(),
            isGodPack = false,
            maxRank = 1,
            topRarity = BlindBoxRarity.N,
        )
    }

    // 最高稀有度偏向中间位置（第 2~4 槽）
    val sorted = rawEntries.sortedBy { it.rarity.rank }.toMutableList()
    val topCard = sorted.removeLastOrNull()
    sorted.shuffle()
    if (topCard != null) {
        val centerIdx = if (sorted.size >= 2) 1 + Random.nextInt(minOf(3, sorted.size - 1)) else 0
        sorted.add(centerIdx.coerceIn(0, sorted.size), topCard)
    }

    var maxRank = 1
    var topRarity = BlindBoxRarity.N
    var highCount = 0
    for (e in sorted) {
        if (e.rarity.rank > maxRank) {
            maxRank = e.rarity.rank
            topRarity = e.rarity
        }
        if (e.rarity.rank >= 4) highCount++
    }
    val isGodPack = sorted.size >= 5 && highCount >= 4 && maxRank >= 5

    return BlindBoxPackRoll(
        entries = sorted,
        isGodPack = isGodPack,
        maxRank = maxRank,
        topRarity = topRarity,
    )
}

private fun pickFromLibrary(
    candidates: List<FnMediaItem>,
    need: Int,
    pickedKeys: MutableSet<String>,
    recentKeys: Set<String>,
): List<FnMediaItem> {
    if (need <= 0 || candidates.isEmpty()) return emptyList()
    val out = mutableListOf<FnMediaItem>()

    fun takeBalanced(src: List<FnMediaItem>) {
        val avail = src.filter { "lib_${it.guid}" !in pickedKeys }
        if (avail.isEmpty()) return
        val tvs = avail.filter { !it.type.equals("Movie", ignoreCase = true) }.shuffled()
            .sortedByDescending { !it.posterPath.isNullOrBlank() }.toMutableList()
        val movies = avail.filter { it.type.equals("Movie", ignoreCase = true) }.shuffled()
            .sortedByDescending { !it.posterPath.isNullOrBlank() }.toMutableList()

        fun takeOne(bucket: MutableList<FnMediaItem>): FnMediaItem? {
            if (bucket.isEmpty()) return null
            val noPosterIdx = bucket.indexOfFirst { it.posterPath.isNullOrBlank() }
            val window = if (noPosterIdx == -1) bucket.size else maxOf(1, noPosterIdx)
            return bucket.removeAt(Random.nextInt(window))
        }

        var preferTv = true
        while (out.size < need && (tvs.isNotEmpty() || movies.isNotEmpty())) {
            val next = if (preferTv) takeOne(tvs) ?: takeOne(movies) else takeOne(movies) ?: takeOne(tvs)
            if (next == null) break
            pickedKeys += "lib_${next.guid}"
            out += next
            preferTv = !preferTv
        }
    }

    val fresh = candidates.filter { "lib_${it.guid}" !in recentKeys }
    val used = candidates.filter { "lib_${it.guid}" in recentKeys }
    takeBalanced(fresh)
    if (out.size < need) takeBalanced(used)
    return out
}

private fun pickFromTrending(
    candidates: List<DiscoverMediaItem>,
    need: Int,
    pickedKeys: MutableSet<String>,
    recentKeys: Set<String>,
): List<DiscoverMediaItem> {
    if (need <= 0 || candidates.isEmpty()) return emptyList()
    val out = mutableListOf<DiscoverMediaItem>()

    fun take(src: List<DiscoverMediaItem>) {
        val avail = src.filter { "tmdb_${it.mediaType}_${it.tmdbId}" !in pickedKeys }
        val ordered = avail.filter { it.mediaType != "movie" }.shuffled() +
            avail.filter { it.mediaType == "movie" }.shuffled()
        for (item in ordered) {
            if (out.size >= need) break
            pickedKeys += "tmdb_${item.mediaType}_${item.tmdbId}"
            out += item
        }
    }

    val fresh = candidates.filter { "tmdb_${it.mediaType}_${it.tmdbId}" !in recentKeys }
    val used = candidates.filter { "tmdb_${it.mediaType}_${it.tmdbId}" in recentKeys }
    take(fresh)
    if (out.size < need) take(used)
    return out
}

private fun makeLibraryEntry(raw: FnMediaItem): BlindBoxCardEntry {
    val rarity = rollRarity()
    val cardScore = ((rarity.minScore + Random.nextDouble() * (rarity.maxScore - rarity.minScore)) * 10.0).roundToInt() / 10.0
    val foilChance = if (rarity == BlindBoxRarity.HIDDEN || rarity == BlindBoxRarity.UR) 0.55 else 0.22
    val foil = if (Random.nextDouble() < foilChance) BlindBoxFoilVariant.entries.random() else null
    val isMovie = raw.type.equals("Movie", ignoreCase = true)
    val watched = raw.watchedSec > 5.0
    val kindLabel = if (isMovie) "电影" else "剧集"
    val metaLine = listOf(raw.releaseYear, kindLabel).filter { it.isNotBlank() }.joinToString("  ")

    return BlindBoxCardEntry(
        key = "lib_${raw.guid}",
        source = BlindBoxSource.LIBRARY,
        title = raw.title,
        posterPath = raw.posterPath ?: raw.backdropPath,
        libraryItem = raw,
        rarity = rarity,
        cardScore = cardScore,
        realRating = raw.voteAverage,
        watched = watched,
        mediaKind = if (isMovie) "movie" else "tv",
        year = raw.releaseYear,
        kindLabel = kindLabel,
        metaLine = metaLine,
        serialText = if (watched) "库内重温" else "片库新发现",
        foilVariant = foil,
    )
}

private fun makeTrendingEntry(raw: DiscoverMediaItem): BlindBoxCardEntry {
    val rarity = rollRarity()
    val cardScore = ((rarity.minScore + Random.nextDouble() * (rarity.maxScore - rarity.minScore)) * 10.0).roundToInt() / 10.0
    val foilChance = if (rarity == BlindBoxRarity.HIDDEN || rarity == BlindBoxRarity.UR) 0.55 else 0.26
    val foil = if (Random.nextDouble() < foilChance) BlindBoxFoilVariant.entries.random() else null
    val isMovie = raw.mediaType == "movie"
    val kindLabel = if (isMovie) "电影" else "剧集"
    val metaLine = listOf(raw.year, if (isMovie) "热门电影" else "热门剧集").filter { it.isNotBlank() }.joinToString("  ")

    return BlindBoxCardEntry(
        key = "tmdb_${raw.mediaType}_${raw.tmdbId}",
        source = BlindBoxSource.TRENDING,
        title = raw.title,
        posterPath = raw.posterUrl ?: raw.backdropUrl,
        discoverItem = raw,
        rarity = rarity,
        cardScore = cardScore,
        realRating = raw.voteAverage,
        watched = false,
        mediaKind = if (isMovie) "movie" else "tv",
        year = raw.year,
        kindLabel = kindLabel,
        metaLine = metaLine,
        serialText = "热门榜单 未入库",
        foilVariant = foil,
    )
}

private fun rollRarity(): BlindBoxRarity {
    val total = BlindBoxRarity.entries.sumOf { it.weight }
    var acc = Random.nextInt(total)
    for (r in BlindBoxRarity.entries) {
        acc -= r.weight
        if (acc < 0) return r
    }
    return BlindBoxRarity.N
}
