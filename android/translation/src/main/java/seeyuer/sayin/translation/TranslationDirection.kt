package seeyuer.sayin.translation

import java.util.Locale

data class TranslationDirection(val source: String, val target: String) {
    fun reversed() = if (source == AUTOMATIC_SOURCE) null else TranslationDirection(target, source)

    fun encode() = "$source:$target"

    companion object {
        const val AUTOMATIC_SOURCE = "auto"
        val Default = TranslationDirection(AUTOMATIC_SOURCE, "en")
        val ChineseToEnglish = TranslationDirection("zh-Hans", "en")

        fun decode(value: String?): TranslationDirection? {
            val tags = value?.split(':', limit = 2) ?: return null
            if (tags.size != 2 || tags[0] == tags[1] || tags[1] !in translationLanguagesByTag) return null
            if (tags[0] != AUTOMATIC_SOURCE && tags[0] !in translationLanguagesByTag) return null
            return TranslationDirection(tags[0], tags[1])
        }
    }
}

class TranslationLanguage internal constructor(val tag: String, val english: String, val chinese: String) {
    fun displayName(locale: Locale) = if (locale.language == "zh") chinese else english
}

enum class TranslationLanguageProfile {
    HyMt3, Index, QwenMt, Azure, Google;

    private val tags: Set<String> get() = when (this) {
        HyMt3 -> translationLanguagesByTag.keys
        Index -> indexLanguageTags
        QwenMt -> qwenMtLanguageTags
        Azure -> azureLanguageTags
        Google -> googleLanguageTags
    }

    val languages: List<TranslationLanguage> by lazy {
        tags.map(translationLanguagesByTag::getValue)
    }

    fun language(tag: String) = translationLanguagesByTag[tag]?.takeIf { tag in tags }

    fun supports(direction: TranslationDirection) =
        direction.source != direction.target && supportsSource(direction.source) && direction.target in tags

    fun resolve(direction: TranslationDirection): TranslationDirection {
        val (defaultSource, defaultTarget) = TranslationDirection.Default
        val source = direction.source.takeIf(::supportsSource) ?: defaultSource
        val target = direction.target.takeIf { it in tags && it != source }
            ?: if (source == defaultTarget) TranslationDirection.ChineseToEnglish.source else defaultTarget
        return TranslationDirection(source, target)
    }

    private fun supportsSource(tag: String) = tag == TranslationDirection.AUTOMATIC_SOURCE || tag in tags
}

// Qwen-MT Flash languages available in the app's language catalog.
private val qwenMtLanguageTags = """
    af ar as az be bg bn ca ceb cs cy da de el en es et eu fa fi fr gl gu he hi hr hu hy
    id is it ja jv ka km kn ko lo lt lv mk ml mr ms mt my nb ne nl nn or pl pt ro ru
    sd si sk sl sr sv sw ta te th tl tr uk ur uz vi yue zh-Hans zh-Hant
""".trim().split(Regex("\\s+")).toSet()

// Azure Translator v3 languages available in the app's language catalog.
private val azureLanguageTags = """
    af am ar as az ba be bg bn bo ca ceb ckb cs cy da de el en es et eu fa fi fr ga gl
    gu he hi hr ht hu hy id is it ja jv ka kk-Cyrl km kn ko ky lb lo lt lv mg mk ml
    mn-Cyrl mn-Mong mr ms mt my nb ne nl or pa pl ps pt ro ru sa sd si sk sl so sq sr
    su sv sw ta te tg th tk tl tr tt ug uk ur uz vi yue zh-Hans zh-Hant
""".trim().split(Regex("\\s+")).toSet()

// Google Cloud Translation Basic NMT languages available in the app's catalog.
private val googleLanguageTags = """
    af am ar as az ba be bg bn ca ceb ckb cs cy da de el en eo es et eu fa fi fr ga
    gd gl gu he hi hr ht hu hy id is it ja jv ka kk-Cyrl km kn ko ku ky lb lo lt lv
    mg mk ml mn-Cyrl mr ms mt my nb ne nl or pa pl ps pt ro ru sa sd si sk sl so sq
    sr su sv sw ta te tg th tk tl tr tt ug uk ur uz vi yi yue zh-Hans zh-Hant
""".trim().split(Regex("\\s+")).toSet()

internal data class TranslationPrompt(val prefix: String, val suffix: String)

internal fun TranslationModel.prompt(direction: TranslationDirection): TranslationPrompt? {
    if (!languageProfile.supports(direction)) return null
    val source = languageProfile.language(direction.source)
    return when (template) {
        TranslationTemplate.Hunyuan -> {
            val instruction = if (direction == TranslationDirection.ChineseToEnglish) {
                "将以下文本翻译成英语,注意只需要输出翻译后的结果,不要额外解释:"
            } else {
                val target = translationLanguagesByTag.getValue(direction.target).english
                val from = source?.let { " from ${it.english}" }.orEmpty()
                "Translate the following text$from into $target. Only output the translation without explanation:"
            }
            TranslationPrompt("<｜hy_begin▁of▁sentence｜><｜hy_User｜>$instruction\n\n", "<｜hy_Assistant｜>")
        }
        TranslationTemplate.Index -> {
            val from = source?.chinese.orEmpty()
            val target = translationLanguagesByTag.getValue(direction.target).chinese
            TranslationPrompt(
                "<|im_start|>user\n请将以下${from}文本翻译为${target}，直接输出翻译结果，不要进行任何解释。\n\n",
                "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n",
            )
        }
    }
}

// Language names and coverage from the model cards pinned in translation-artifacts.json.
private val translationLanguagesByTag = """
    af|Afrikaans|南非荷兰语
    am|Amharic|阿姆哈拉语
    ar|Arabic|阿拉伯语
    as|Assamese|阿萨姆语
    az|Azerbaijani|阿塞拜疆语
    ba|Bashkir|巴什基尔语
    be|Belarusian|白俄罗斯语
    bg|Bulgarian|保加利亚语
    bn|Bengali|孟加拉语
    bo|Tibetan|藏语
    ca|Catalan|加泰罗尼亚语
    ceb|Cebuano|宿务语
    ckb|Central Kurdish|中库尔德语
    cs|Czech|捷克语
    cy|Welsh|威尔士语
    da|Danish|丹麦语
    de|German|德语
    el|Greek|希腊语
    en|English|英语
    eo|Esperanto|世界语
    es|Spanish|西班牙语
    et|Estonian|爱沙尼亚语
    eu|Basque|巴斯克语
    fa|Persian|波斯语
    fi|Finnish|芬兰语
    fr|French|法语
    ga|Irish|爱尔兰语
    gd|Scottish Gaelic|苏格兰盖尔语
    gl|Galician|加利西亚语
    gu|Gujarati|古吉拉特语
    he|Hebrew|希伯来语
    hi|Hindi|印地语
    hr|Croatian|克罗地亚语
    ht|Haitian Creole|海地克里奥尔语
    hu|Hungarian|匈牙利语
    hy|Armenian|亚美尼亚语
    id|Indonesian|印尼语
    is|Icelandic|冰岛语
    it|Italian|意大利语
    ja|Japanese|日语
    jv|Javanese|爪哇语
    ka|Georgian|格鲁吉亚语
    kk-Arab|Arabic Kazakh|阿拉伯字母哈萨克语
    kk-Cyrl|Cyrillic Kazakh|西里尔哈萨克语
    km|Khmer|高棉语
    kn|Kannada|卡纳达语
    ko|Korean|韩语
    ku|Kurdish|库尔德语
    ky|Kyrgyz|吉尔吉斯语
    lb|Luxembourgish|卢森堡语
    lo|Lao|老挝语
    lt|Lithuanian|立陶宛语
    lv|Latvian|拉脱维亚语
    mg|Malagasy|马达加斯加语
    mk|Macedonian|马其顿语
    ml|Malayalam|马拉雅拉姆语
    mn-Cyrl|Cyrillic Mongolian|西里尔蒙古语
    mn-Mong|Traditional Mongolian|传统蒙古语
    mr|Marathi|马拉地语
    ms|Malay|马来语
    mt|Maltese|马耳他语
    my|Burmese|缅甸语
    nb|Norwegian|挪威语
    ne|Nepali|尼泊尔语
    nl|Dutch|荷兰语
    nn|Norwegian Nynorsk|新挪威语
    or|Odia|奥里亚语
    pa|Punjabi|旁遮普语
    pl|Polish|波兰语
    ps|Pashto|普什图语
    pt|Portuguese|葡萄牙语
    ro|Romanian|罗马尼亚语
    ru|Russian|俄语
    sa|Sanskrit|梵语
    sd|Sindhi|信德语
    si|Sinhala|僧伽罗语
    sk|Slovak|斯洛伐克语
    sl|Slovenian|斯洛文尼亚语
    so|Somali|索马里语
    sq|Albanian|阿尔巴尼亚语
    sr|Serbian|塞尔维亚语
    su|Sundanese|巽他语
    sv|Swedish|瑞典语
    sw|Swahili|斯瓦希里语
    ta|Tamil|泰米尔语
    te|Telugu|泰卢固语
    tg|Tajik|塔吉克语
    th|Thai|泰语
    tk|Turkmen|土库曼语
    tl|Filipino|菲律宾语
    tr|Turkish|土耳其语
    tt|Tatar|鞑靼语
    ug|Uyghur|维吾尔语
    uk|Ukrainian|乌克兰语
    ur|Urdu|乌尔都语
    uz|Uzbek|乌兹别克语
    vi|Vietnamese|越南语
    war|Waray|瓦瑞语
    yi|Yiddish|意第绪语
    yue|Cantonese|粤语
    zh-Hans|Simplified Chinese|简体中文
    zh-Hant|Traditional Chinese|繁体中文
""".trimIndent().lineSequence().map { entry ->
    val (tag, english, chinese) = entry.split('|')
    TranslationLanguage(tag, english, chinese)
}.associateBy { it.tag }

// Languages accepted by the official Index-Translate CLI, mapped to SayIn's BCP 47 tags.
private val indexLanguageTags = """
    ar bg cs da de el en es fa fi fr hi hu id it ja ko ms
    nb nl pl pt ro ru sk sv th tl tr uk vi zh-Hans
""".trimIndent().lines().flatMap { it.split(' ') }.toSet()
