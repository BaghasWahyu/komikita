package eu.kanade.presentation.more.settings

import eu.kanade.presentation.more.settings.Preference.PreferenceGroup
import eu.kanade.presentation.more.settings.Preference.PreferenceItem.TextPreference
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class PreferenceSearchTest {
    private val preferences = listOf(
        TextPreference("Reading mode"),
        PreferenceGroup("E-Ink", visible = false, preferenceItems = listOf(TextPreference("Flash"))),
        PreferenceGroup("Paged", preferenceItems = listOf(TextPreference("Crop borders"))),
        PreferenceGroup(
            "Webtoon",
            preferenceItems = listOf(
                TextPreference("Side padding", visible = false),
                TextPreference("Crop borders"),
            ),
        ),
    )

    @Test
    fun targetsTheSelectedGroupWhenTitlesRepeat() {
        preferences.findHighlightedIndex(PreferenceKey("Crop borders", "Paged")) shouldBe 2
        preferences.findHighlightedIndex(PreferenceKey("Crop borders", "Webtoon")) shouldBe 6
        preferences.findHighlightedIndex(PreferenceKey("Crop borders", "Other")) shouldBe -1
    }

    @Test
    fun targetsTopLevelPreferencesAndGroupHeadings() {
        preferences.findHighlightedIndex(PreferenceKey("Reading mode")) shouldBe 0
        preferences.findHighlightedIndex(PreferenceKey("Webtoon")) shouldBe 4
        preferences.findHighlightedIndex(PreferenceKey("E-Ink")) shouldBe -1
    }
}
