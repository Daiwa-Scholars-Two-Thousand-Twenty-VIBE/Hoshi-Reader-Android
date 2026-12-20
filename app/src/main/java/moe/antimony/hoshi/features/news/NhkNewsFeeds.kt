package moe.antimony.hoshi.features.news

/**
 * NHK ONE's official RSS feeds (checked 20 Dec 2026). The old `www3.nhk.or.jp/rss/news/catN.xml`
 * feeds stopped updating in Aug 2026. Each item carries only the headline and the lead paragraph;
 * Shiori never fetches the article pages.
 *
 * cat0 主要, cat1 社会, cat2 暮らし, cat3 科学・文化, cat4 政治, cat5 経済, cat6 国際, cat7 スポーツ.
 */
internal data class NhkNewsSection(
    val id: String,
    /** Heading shown in the issue and its contents. */
    val label: String,
    val url: String,
    /** Most items this section takes before other sections get a turn. */
    val limit: Int,
)

internal object NhkNewsFeeds {
    private const val BASE = "https://news.web.nhk/n-data/conf/na/rss"

    /** Issue order. 経済 comes first; an item in several feeds stays in the first one. Sports is left out. */
    val sections: List<NhkNewsSection> = listOf(
        NhkNewsSection("economy", "経済", "$BASE/cat5.xml", limit = 12),
        NhkNewsSection("society", "社会", "$BASE/cat1.xml", limit = 8),
        NhkNewsSection("politics", "政治", "$BASE/cat4.xml", limit = 7),
        NhkNewsSection("international", "国際", "$BASE/cat6.xml", limit = 7),
        NhkNewsSection("science", "科学・文化", "$BASE/cat3.xml", limit = 6),
    )
}
