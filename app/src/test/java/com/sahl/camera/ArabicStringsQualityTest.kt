package com.sahl.camera

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Test
import org.w3c.dom.Element

class ArabicStringsQualityTest {
    private val res = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
        .flatMap { sequenceOf(File(it, "src/main/res"), File(it, "app/src/main/res")) }
        .first { File(it, "values/strings.xml").isFile }

    private fun strings(locale: String): Map<String, String> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            isExpandEntityReferences = false
        }
        val nodes = factory.newDocumentBuilder().parse(File(res, "$locale/strings.xml"))
            .getElementsByTagName("string")
        val result = linkedMapOf<String, String>()
        for (i in 0 until nodes.length) {
            val node = nodes.item(i) as Element
            val key = node.getAttribute("name")
            check(key.isNotBlank() && !result.containsKey(key)) { "Invalid or duplicate key: $key" }
            result[key] = node.textContent
        }
        return result
    }

    private val format = Regex("""%(?:\d+\$)?[-#+ 0,(<]*\d*(?:\.\d+)?[tT]?[a-zA-Z%]""")
    private fun formats(value: String) = format.findAll(value).map { it.value }.sorted().toList()

    @Test fun arabicKeysAndPlaceholdersMatchEnglish() {
        val en = strings("values")
        val ar = strings("values-ar")
        check(en.isNotEmpty())
        check(en.keys == ar.keys) { "Missing: " + (en.keys - ar.keys) + "; extra: " + (ar.keys - en.keys) }
        for ((key, value) in ar) {
            check(value.isNotBlank()) { "$key is empty" }
            check(formats(en.getValue(key)) == formats(value)) { "$key format placeholders differ" }
        }
    }

    @Test fun arabicOrthographyAndPunctuation() {
        val corrections = mapOf(
            "اعدادات" to "إعدادات", "اشعارات" to "إشعارات", "اضافة" to "إضافة",
            "الغاء" to "إلغاء", "اغلاق" to "إغلاق", "انشاء" to "إنشاء",
            "ايقاف" to "إيقاف", "اظهار" to "إظهار", "اخفاء" to "إخفاء",
            "اعادة" to "إعادة", "ارسال" to "إرسال", "اذن" to "إذن",
            "امس" to "أمس", "او" to "أو", "اكثر" to "أكثر", "اقل" to "أقل",
            "افضل" to "أفضل", "اسبوع" to "أسبوع", "اخرى" to "أخرى",
            "اخري" to "أخرى", "الى" to "إلى", "إلي" to "إلى",
            "اضافه" to "إضافة", "إضافه" to "إضافة", "الصوره" to "الصورة",
            "جوده" to "جودة", "القبله" to "القبلة", "شبكه" to "شبكة",
            "الاعدادات" to "الإعدادات", "الاشعارات" to "الإشعارات",
            "الاذن" to "الإذن", "الافضل" to "الأفضل"
        )
        val words = Regex("""[\p{IsArabic}&&\p{L}]+""")
        val marks = Regex("""\p{M}""")
        for ((key, value) in strings("values-ar")) {
            val plain = value.replace(marks, "")
            for (word in words.findAll(plain).map { it.value }) {
                val candidates = sequenceOf(word, word.removePrefix("و"), word.removePrefix("ب"),
                    word.removePrefix("ف"), word.removePrefix("ال"))
                val bad = candidates.firstOrNull { it in corrections }
                check(bad == null) { "$key: $bad → " + corrections[bad] }
            }
            if (words.containsMatchIn(plain)) {
                val prose = format.replace(plain, "")
                check(!Regex("""[,;?]""").containsMatchIn(prose)) {
                    "$key: use Arabic punctuation (، ؛ ؟)"
                }
            }
        }
    }
}
