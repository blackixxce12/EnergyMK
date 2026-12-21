package ua.mk.energy.app.i18n

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Pure-JVM contract tests for the uk/ru string resources that back the five
 * official statuses, notification templates and macro-category terminology.
 * No Android framework classes are loaded.
 */
class ResourceStringsTest {

    private fun parseStrings(relativePath: String): Map<String, String> {
        val file = File(relativePath)
        assertTrue("Missing resource file: ${file.absolutePath}", file.isFile)
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = false
        val doc = factory.newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val result = LinkedHashMap<String, String>()
        for (index in 0 until nodes.length) {
            val element = nodes.item(index) as? Element ?: continue
            val name = element.getAttribute("name")
            if (name.isNotEmpty()) result[name] = element.textContent
        }
        return result
    }

    private fun parseTranslatableFlags(relativePath: String): Map<String, Boolean> {
        val file = File(relativePath)
        assertTrue("Missing resource file: ${file.absolutePath}", file.isFile)
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = false
        val doc = factory.newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val result = LinkedHashMap<String, Boolean>()
        for (index in 0 until nodes.length) {
            val element = nodes.item(index) as? Element ?: continue
            val name = element.getAttribute("name")
            if (name.isNotEmpty()) {
                result[name] = element.getAttribute("translatable") != "false"
            }
        }
        return result
    }

    private fun placeholders(value: String): Set<String> =
        Regex("""%\d+\$[sd]""").findAll(value).map { it.value }.toSet()

    private val resourceFiles = listOf(
        "strings.xml",
        "strings_notif_ext.xml",
        "strings_history_ext.xml",
        "strings_profiles_ext.xml",
        "strings_settings_ext.xml",
        "strings_tile.xml",
        "strings_export_data.xml",
    )

    @Test
    fun fiveOfficialFullLabelsMatchTheAdrTableInBothLocales() {
        val uk = parseStrings("src/main/res/values/strings.xml")
        val ru = parseStrings("src/main/res/values-ru/strings.xml")
        val expectedUk = mapOf(
            "status_full_on" to "Є світло",
            "status_full_possible" to "Відключення можливе",
            "status_full_probably" to "Заживлення/знеструмлення",
            "status_full_off" to "Прогнозоване відключення",
            "status_full_sure_off" to "Додаткове відключення",
        )
        val expectedRu = mapOf(
            "status_full_on" to "Есть свет",
            "status_full_possible" to "Отключение возможно",
            "status_full_probably" to "Подача/снятие напряжения",
            "status_full_off" to "Прогнозируемое отключение",
            "status_full_sure_off" to "Дополнительное отключение",
        )
        expectedUk.forEach { (key, value) -> assertEquals("uk $key", value, uk[key]) }
        expectedRu.forEach { (key, value) -> assertEquals("ru $key", value, ru[key]) }
    }

    @Test
    fun statusShortLabelsAreDistinctAndUseNoAmbiguousRuAbbreviation() {
        val uk = parseStrings("src/main/res/values/strings.xml")
        val ru = parseStrings("src/main/res/values-ru/strings.xml")
        val shortKeys = listOf(
            "status_short_on",
            "status_short_possible",
            "status_short_probably",
            "status_short_off",
            "status_short_sure_off",
        )
        for ((locale, map) in listOf("uk" to uk, "ru" to ru)) {
            val labels = shortKeys.map { key ->
                val label = map[key]
                assertTrue("$locale $key missing", !label.isNullOrBlank())
                label!!
            }
            assertEquals("$locale short labels must be distinct: $labels", 5, labels.toSet().size)
        }
        assertFalse(ru.getValue("status_short_probably").contains("Вкл./откл."))
    }

    @Test
    fun ukAndRuPlaceholdersMatchForEverySharedString() {
        for (name in resourceFiles) {
            val uk = parseStrings("src/main/res/values/$name")
            val ru = parseStrings("src/main/res/values-ru/$name")
            val translatable = parseTranslatableFlags("src/main/res/values/$name")
            for ((key, ukValue) in uk) {
                val ruValue = ru[key]
                if (ruValue == null) {
                    assertFalse(
                        "$name:$key missing in ru but not marked translatable=false",
                        translatable[key] ?: true,
                    )
                    continue
                }
                assertEquals(
                    "$name:$key placeholder mismatch between uk and ru",
                    placeholders(ukValue),
                    placeholders(ruValue),
                )
            }
        }
    }

    @Test
    fun notificationTemplatesCarryExactFiveStateArguments() {
        val uk = parseStrings("src/main/res/values/strings_notif_ext.xml")
        val ru = parseStrings("src/main/res/values-ru/strings_notif_ext.xml")
        val expectedCounts = mapOf(
            "ne_change_detail" to 3,
            "ne_uncertainty_title" to 1,
            "ne_uncertainty_body" to 5,
            "ne_outage_start_body" to 5,
            "ne_warn_body" to 5,
        )
        for ((locale, map) in listOf("uk" to uk, "ru" to ru)) {
            for ((key, count) in expectedCounts) {
                val value = map[key] ?: error("$locale $key missing")
                assertEquals("$locale $key placeholder count", count, placeholders(value).size)
            }
            // Warning text must not hardcode the forecast label; it receives the
            // official five-state label as an argument.
            val warn = map.getValue("ne_warn_body")
            assertFalse("$locale ne_warn_body must not hardcode Прогноз", warn.contains("Прогноз"))
        }
    }

    @Test
    fun macroCategoryLabelsDoNotCollideWithAnyOfficialFiveStateLabel() {
        val macroKeys = listOf(
            "widget_summary_probably",
            "support_no_probably",
            "support_probably_slots",
            "kind_all_probably",
            "hist_counts_probably",
            "prof_summary_uncertainty",
            "nset_flag_uncertainty",
        )
        for (dir in listOf("values", "values-ru")) {
            val main = parseStrings("src/main/res/$dir/strings.xml")
            val history = parseStrings("src/main/res/$dir/strings_history_ext.xml")
            val profiles = parseStrings("src/main/res/$dir/strings_profiles_ext.xml")
            val settings = parseStrings("src/main/res/$dir/strings_settings_ext.xml")
            val all = main + history + profiles + settings
            val official = (listOf(
                "status_short_on", "status_short_possible", "status_short_probably",
                "status_short_off", "status_short_sure_off",
                "status_full_on", "status_full_possible", "status_full_probably",
                "status_full_off", "status_full_sure_off",
            )).mapNotNull { main[it] }.toSet()
            for (key in macroKeys) {
                val value = all[key] ?: error("$dir $key missing")
                assertFalse("$dir $key collides with an official status label: $value", value in official)
            }
        }
    }
}
