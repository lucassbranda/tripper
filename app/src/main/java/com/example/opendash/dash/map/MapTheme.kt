package com.example.opendash.dash.map

enum class MapTheme {
    LIGHT, DARK, AUTO;
    fun isDark(systemDark: Boolean): Boolean = when (this) {
        LIGHT -> false
        DARK -> true
        AUTO -> systemDark
    }
    companion object {
        fun fromPreference(value: String?): MapTheme =
            entries.firstOrNull { it.name == value } ?: DARK
    }
}
