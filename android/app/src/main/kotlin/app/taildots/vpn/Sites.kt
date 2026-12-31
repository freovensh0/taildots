package app.taildots.vpn

import java.net.IDN
import java.text.Normalizer
import java.util.Locale

// Website rule normalization, shared endings and matching adapted from Unbraid Sites and SiteImport, GPL-3.0-or-later.

object Sites {
    const val MAX = 5000
    const val PASTE = 2000
    const val IMPORT_CAP = 256 * 1024
    val MAX_TEXT: String = String.format(Locale.ROOT, "%,d", MAX)
    private val LABEL = Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")
    private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.\\-]*:/+")
    private val DROPPED = setOf(0xad, 0x34f, 0x180b, 0x180c, 0x180d, 0x200b, 0x2060, 0xfeff)

    private val sharedRules: Set<String>? by lazy {
        rules(runCatching {
            (Sites::class.java.getResourceAsStream("/shared_suffixes.txt")
                ?: Sites::class.java.getResourceAsStream("/raw/shared_suffixes.txt"))?.bufferedReader()?.readLines()
        }.getOrNull())
    }

    internal fun rules(lines: List<String>?): Set<String>? {
        if (lines == null) return null
        val rules = lines.filter { it.isNotBlank() && !it.startsWith("//") }.toHashSet()
        return rules.takeIf { lines.lastOrNull() == "// RULES: ${it.size}" && it.size > 5000 }
    }

    fun sharedEnding(name: String): Boolean {
        val rules = sharedRules ?: return false
        if (name.startsWith("*.")) {
            val inner = name.substring(2)
            return shared(inner, rules)
        }
        return shared(name, rules)
    }

    private fun shared(name: String, rules: Set<String>): Boolean =
        '.' !in name || name in rules || "*.$name" in rules || "*.${name.substringAfter('.', "")}" in rules && "!$name" !in rules

    private fun under(name: String, suffix: String): Boolean = name == suffix || name.endsWith(".$suffix")

    fun clean(raw: String): String? = read(raw).first

    fun refusal(raw: String, endings: Set<String>? = sharedRules): String? {
        val (name, why) = read(raw)
        if (name == null) return why
        val bare = if (name.startsWith("*.")) name.substring(2) else name
        if (under(bare, "localhost")) return "$name is this phone itself, so it can't have a website rule"
        if (under(bare, "arpa") && !under(bare, "home.arpa")) return "$name is a lookup of an address, not a website"
        val rules = endings ?: return "Website names can't be checked right now, so no new website can be added."
        return if (shared(bare, rules)) {
            "$bare is a shared ending: many unrelated websites end in it, so one rule would cover them all. Add one website under it instead"
        } else null
    }

    private fun read(raw: String): Pair<String?, String> {
        if (raw.length > PASTE) return null to "That is too long for an address. Paste the link alone."
        val trimmed = raw.trim().trim { it <= ' ' }.filter { it !in "\t\n\r" }.replace('\\', '/')
        val wildcard = trimmed.startsWith("*.") || trimmed.startsWith("*．")
        var host = trimmed.replace(SCHEME, "").removePrefix("*.").removePrefix("*．")
        host = host.substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@')
        if (host.startsWith("[") || host.count { it == ':' } > 1) return null to "An IP address can't have a rule. Add the website's name"
        val port = host.substringAfter(':', "").trimStart('0')
        if (!port.all { it in '0'..'9' } || port.length > 5 || (port.toIntOrNull() ?: 0) > 65535) {
            return null to "That isn't a website address. Try one like example.com"
        }
        host = host.substringBefore(':').trim('.')
        if (host.isEmpty()) return null to "Enter a website name."
        if (host.any { it.isISOControl() || it in "\u200E\u200F\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069" }) {
            return null to "That isn't a website address. Try one like example.com"
        }
        val normalized = runCatching { Normalizer.normalize(host, Normalizer.Form.NFC) }.getOrDefault(host)
        var name = runCatching { IDN.toASCII(normalized).lowercase(Locale.US) }.getOrNull()
            ?: return null to "That isn't a website address. Try one like example.com"
        while (name.startsWith("www.") && name.count { it == '.' } >= 2 && sharedRules?.let { shared(name.drop(4), it) } == false) {
            val candidate = name.drop(4)
            if (candidate.count { it == '.' } < 1) break
            if (candidate.endsWith("home.arpa") && candidate == "home.arpa") break
            name = candidate
        }
        val labels = name.split('.')
        val last = labels.last()
        if (last.all { it in '0'..'9' } || (last.startsWith("0x") && last.drop(2).all { it in "0123456789abcdef" })) {
            return null to "An IP address can't have a rule. Add the website's name"
        }
        if (name.length > 253 || !labels.all { LABEL.matches(it) }) return null to "That isn't a website address. Try one like example.com"
        if (under(name, "localhost")) return null to "$name is this phone itself, so it can't have a website rule"
        if (under(name, "arpa") && !under(name, "home.arpa")) return null to "$name is a lookup of an address, not a website"
        if (labels.size < 2) {
            val rules = sharedRules
            if (rules == null || !shared(name, rules)) return null to "Add the whole name, such as $name.com"
        }
        return (if (wildcard) "*.$name" else name) to ""
    }

    fun stored(name: String): Boolean = name.length <= 253 && name.split('.').let { list ->
        list.size >= 2 && list.all { LABEL.matches(it) && it.isNotEmpty() } && !list.last().all { it in '0'..'9' }
    }

    /** [name] stripped of a leading wildcard marker when matching. */
    private fun baseKey(key: String): String = if (key.startsWith("*.")) key.substring(2) else key

    fun match(host: String, sites: Collection<String>): String? {
        val h = host.lowercase(Locale.US).trimEnd('.')
        return sites.filter { key ->
            val base = baseKey(key)
            if (key.startsWith("*.")) h.endsWith(".$base") && h != base
            else h == base || h.endsWith(".$base")
        }.maxWithOrNull(compareBy<String>({ baseKey(it).length }, { if (it.startsWith("*.")) 1 else 0 }))
    }

    fun validateNew(raw: String, existing: Map<String, String>, exceptKey: String? = null, confirmShared: Boolean): String? {
        val clean = clean(raw) ?: return null
        val bare = baseKey(clean)
        if (existing.containsKey(clean) && clean != exceptKey) return null
        val refusal = refusal(raw)
        if (refusal != null) {
            if (!(refusal.contains("shared ending") && confirmShared)) return refusal
        }
        if (existing.size >= MAX && clean != exceptKey && !existing.containsKey(clean)) return "You can keep up to $MAX_TEXT websites in a profile."
        return null
    }

    data class Skipped(val line: Int, val reason: String)
    data class Preview(
        val names: Set<String>,
        val changed: Set<String>,
        val duplicates: Set<String>,
        val skipped: List<Skipped>,
        val shared: List<String>,
    )

    fun importPreview(text: String, sites: Map<String, String>): Preview? {
        if (text.length > IMPORT_CAP || (text.length > IMPORT_CAP / 3 && text.toByteArray(Charsets.UTF_8).size > IMPORT_CAP)) return null
        val names = linkedSetOf<String>()
        val changed = linkedSetOf<String>()
        val duplicates = linkedSetOf<String>()
        val skipped = mutableListOf<Skipped>()
        val shared = linkedSetOf<String>()
        val addresses = setOf("0.0.0.0", "127.0.0.1", "::1", "::")
        text.removePrefix("\uFEFF").lineSequence().forEachIndexed { index, raw ->
            val hash = raw.indexOf('#')
            val line = (if (hash < 0) raw else raw.substring(0, hash)).trim()
            if (line.isEmpty()) return@forEachIndexed
            val parts = line.split(Regex("\\s+"))
            val candidates = if (parts.size > 1 && parts.first() in addresses) parts.drop(1) else listOf(line)
            for (candidate in candidates) {
                val reason = runCatching { refusal(candidate) }.getOrNull()
                val cleaned = if (reason == null) runCatching { clean(candidate) }.getOrNull() else null
                if (cleaned == null) {
                    if (reason?.contains("shared ending") == true) shared += candidate.trim().lowercase(Locale.US)
                    skipped += Skipped(index + 1, reason?.substringBefore(": ") ?: "Invalid website name")
                    continue
                }
                if (sharedEnding(cleaned)) shared += baseKey(cleaned)
                val existing = sites[cleaned]
                when {
                    existing == null -> names += cleaned
                    existing == BLOCK -> duplicates += cleaned
                    else -> changed += cleaned
                }
            }
        }
        return Preview(names, changed, duplicates, skipped, shared.toList())
    }

    fun withRule(profile: VpnProfile, key: String, target: String): VpnProfile {
        require(profile.sites.size <= MAX) { "Too many websites" }
        if (key !in profile.sites && profile.sites.size >= MAX) throw IllegalArgumentException("You can keep up to $MAX_TEXT websites in a profile.")
        return profile.copy(sites = profile.sites + (key to target))
    }

    fun removeRule(profile: VpnProfile, key: String): VpnProfile = profile.copy(sites = profile.sites - key)

    fun referencingProfiles(setup: VpnSetup, routeId: String): List<String> =
        setup.profiles.mapNotNull { profile ->
            val sites = profile.sites.filterValues { it == routeId }.keys.sorted()
            if (sites.isEmpty()) null else "${profile.name} (websites: ${sites.take(3).joinToString(", ")}${if (sites.size > 3) " and ${sites.size - 3} more" else ""})"
        }

    fun shadowReason(setup: VpnSetup, key: String, tailscaleMagic: String? = null): String? {
        val bare = baseKey(key)
        val ts = listOfNotNull("ts.net", tailscaleMagic?.trim()?.trim('.')?.takeIf { it.isNotEmpty() })
        if (ts.any { under(bare, it) }) return "Tailscale answers this name already"
        val local = setup.dnsRules.firstOrNull { under(bare, it.names) } ?: return null
        return "A local DNS rule for ${local.names} answers this name"
    }

    /** [sites], most specific first, grouped into consecutive runs sharing a route. */
    fun runs(sites: Map<String, String>): List<Pair<String, List<String>>> =
        sites.entries.sortedWith(compareBy({ -it.key.count { c -> c == '.' } }, { it.value }, { it.key }))
            .fold(mutableListOf<Pair<String, MutableList<String>>>()) { runs, (site, id) ->
                if (runs.lastOrNull()?.first == id) runs.last().second += site else runs += id to mutableListOf(site)
                runs
            }.map { it.first to it.second.toList() }
}
