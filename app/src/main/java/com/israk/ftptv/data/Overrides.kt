package com.israk.ftptv.data

/**
 * Corrections for streams a server labels wrongly (found by watching them on the TV, Nov 2026).
 * Applied per server after the normal name match: a rule can send one server's stream to another
 * channel, or drop it.
 */
object Overrides {
    private const val DROP = "-"

    /** [name]: the server's own label (compared loosely); [from]: the channel it would normally match. One of the two is set. */
    private class Rule(val sources: Set<String>, val name: String?, val from: String?, val to: String)

    private fun r(source: String, name: String? = null, from: String? = null, to: String) = Rule(setOf(source), name, from, to)

    private val rules = listOf(
        // Red Force "MAX 1" plays Iran TV, "MAX 2" plays Unites Sports 2
        r("redforce", name = "MAX 1", to = DROP),
        r("redforce", name = "MAX 2", to = "unites2"),
        // 172.16.60.2's "NICK" card is Nick Jr
        r("flu60", name = "NICK", to = "nickjr"),
        // separate feeds kept as their own channels
        r("flu60", from = "stargold", to = "stargoldsd"),
        Rule(setOf("redforce", "appolo", "s1099"), null, "zeecinema", "zeecinema2"),
        r("famelack", from = "sonymax", to = "sonymaxsd"),
        r("famelack", from = "cartoonnetwork", to = "cnpk"),
        r("funtime", from = "cartoonnetwork", to = "cnsd"),
        r("funtime", from = "disney", to = "disneysd"),
    )

    private val nameKeys: Map<Rule, Set<String>> by lazy {
        rules.filter { it.name != null }.associateWith { Catalog.variants(it.name!!).toSet() }
    }

    /** The channel a stream really belongs to, or null to leave it out. */
    fun resolve(sourceId: String, rawName: String, matched: CatalogChannel?): CatalogChannel? {
        val keys by lazy { Catalog.variants(rawName).toSet() }
        for (rule in rules) {
            if (sourceId !in rule.sources) continue
            val hit = if (rule.name != null) nameKeys[rule]?.any { it in keys } == true
            else matched?.id == rule.from
            if (hit) return if (rule.to == DROP) null else Catalog.byId[rule.to]
        }
        return matched
    }
}
