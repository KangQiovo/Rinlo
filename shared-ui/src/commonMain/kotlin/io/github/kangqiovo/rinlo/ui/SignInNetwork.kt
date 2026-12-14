package io.github.kangqiovo.rinlo.ui

import io.github.kangqiovo.rinlo.session.SessionLoginRegion

private val chinaLabels = setOf("中国", "中國", "中国大陆", "中國大陸", "中华人民共和国", "中華人民共和國", "china", "cn")
private val carriers = setOf("电信", "電信", "移动", "移動", "联通", "聯通", "广电", "廣電", "铁通", "鐵通")
// An ISP's registry or branch may name a different province from the exit.
// Strip only known province prefixes of exact nationwide carrier labels.
private val ispRegion = Regex(
    "^(?:中国|中國)?(?:北京|天津|上海|重庆|重慶|河北|山西|内蒙古|內蒙古|辽宁|遼寧|吉林|黑龙江|黑龍江|" +
        "江苏|江蘇|浙江|安徽|福建|江西|山东|山東|河南|湖北|湖南|广东|廣東|广西|廣西|海南|四川|贵州|貴州|" +
        "云南|雲南|西藏|陕西|陝西|甘肃|甘肅|青海|宁夏|寧夏|新疆)(?:省|市|自治区|自治區)?"
)
private val asnPrefix = Regex("""^AS\d+\s*\|\s*(?=\S)""")
private val placeSuffix = Regex("""(?:省|市|特别行政区|特別行政區|自治区|自治區)$""")
private fun String?.label() = this?.trim()?.takeUnless { it.isEmpty() || it == "0" || it.equals("unknown", true) }

/** A compact location and, only when it isn't already included, the reported network organization. */
internal class SignInNetwork(region: SessionLoginRegion?, isp: String?) {
    val location: String?
    val organization: String?

    init {
        val country = region?.country.label()
        val province = region?.province.label()
        val city = region?.city.label()
        val network = isp.label()?.replaceFirst(asnPrefix, "")
        val chineseRegion = country?.lowercase() in chinaLabels
        val parts = listOfNotNull(province, city)
        val compact = (chineseRegion || country == null) && parts.all { it.first() in '\u4e00'..'\u9fff' }
        if (compact) {
            val names = parts.map { it.replace(placeSuffix, "") }.filter(String::isNotBlank).distinct()
            val area = when {
                names.isEmpty() -> country
                names.size == 2 && names.last().startsWith(names.first()) -> names.last()
                else -> names.joinToString("")
            }
            // Keep unfamiliar organizations intact. Never infer a carrier from geography or an ASN.
            val carrierName = if (chineseRegion) network?.replaceFirst(ispRegion, "") else network
            val carrier = carrierName?.removePrefix("中国")?.removePrefix("中國")?.takeIf { it in carriers }
            if (area != null && carrier != null) {
                location = area + carrier
                organization = null
            } else {
                location = area
                organization = network
            }
        } else {
            location = listOfNotNull(country, city ?: province).distinct().joinToString(" | ").ifBlank { null }
            organization = network
        }
    }
}
