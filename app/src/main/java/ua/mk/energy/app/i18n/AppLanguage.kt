package ua.mk.energy.app.i18n

/** Supported interface languages. Ukrainian is the default. */
object AppLanguage {
    const val UK = "uk"
    const val RU = "ru"

    fun normalize(language: String?): String = if (language == RU) RU else UK
}
