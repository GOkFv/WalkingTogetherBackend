package com.walkingtogether.features.profile

import com.walkingtogether.core.http.ValidationException
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ProfileValidationTest {

    private val today = LocalDate.of(2026, 12, 17)

    @Test
    fun `date without year is valid and keeps age unknown`() {
        val value = ProfileValidation.validate(
            UpdateProfileRequest(username = "аня", birthDay = 29, birthMonth = 2),
            today,
        )
        assertEquals(29, value.birthDay)
        assertEquals(2, value.birthMonth)
        assertNull(value.birthYear)
        assertEquals("Рыбы", Zodiac.sign(value.birthMonth!!, value.birthDay!!))
    }

    @Test
    fun `future date is rejected`() {
        assertFailsWith<ValidationException> {
            ProfileValidation.validate(
                UpdateProfileRequest(username = "аня", birthDay = 18, birthMonth = 12, birthYear = 2026),
                today,
            )
        }
    }

    @Test
    fun `today birthday is accepted`() {
        val value = ProfileValidation.validate(
            UpdateProfileRequest(username = "аня", birthDay = 17, birthMonth = 12, birthYear = 2000),
            today,
        )
        assertEquals(2000, value.birthYear)
    }

    @Test
    fun `partial date validation handles leap day`() {
        val value = ProfileValidation.validate(
            UpdateProfileRequest(username = "аня", birthDay = 29, birthMonth = 2),
            today,
        )
        assertEquals(29, value.birthDay)

        assertFailsWith<ValidationException> {
            ProfileValidation.validate(
                UpdateProfileRequest(username = "аня", birthDay = 29, birthMonth = 2, birthYear = 1999),
                today,
            )
        }
    }

    @Test
    fun `zodiac boundaries cover the full year`() {
        val expected = mapOf(
            (1 to 19) to "Козерог",
            (1 to 20) to "Водолей",
            (2 to 18) to "Водолей",
            (2 to 19) to "Рыбы",
            (3 to 20) to "Рыбы",
            (3 to 21) to "Овен",
            (4 to 19) to "Овен",
            (4 to 20) to "Телец",
            (5 to 20) to "Телец",
            (5 to 21) to "Близнецы",
            (6 to 20) to "Близнецы",
            (6 to 21) to "Рак",
            (7 to 22) to "Рак",
            (7 to 23) to "Лев",
            (8 to 22) to "Лев",
            (8 to 23) to "Дева",
            (9 to 22) to "Дева",
            (9 to 23) to "Весы",
            (10 to 22) to "Весы",
            (10 to 23) to "Скорпион",
            (11 to 21) to "Скорпион",
            (11 to 22) to "Стрелец",
            (12 to 21) to "Стрелец",
            (12 to 22) to "Козерог",
        )
        for ((date, sign) in expected) {
            assertEquals(sign, Zodiac.sign(date.first, date.second), "date=$date")
        }
    }

    @Test
    fun `interests are trimmed deduplicated and only known ones are accepted`() {
        val value = ProfileValidation.validate(
            UpdateProfileRequest(username = "аня", interests = listOf(" Кофе ", "Архитектура", "Кофе", " ")),
            today,
        )
        assertEquals(listOf("Кофе", "Архитектура"), value.interests)

        assertFailsWith<ValidationException> {
            ProfileValidation.validate(
                UpdateProfileRequest(username = "аня", interests = listOf("Космос")),
                today,
            )
        }
    }

    @Test
    fun `expanded interest catalog accepts new activities and popular picks`() {
        val added = listOf(
            "Прогулка",
            "Велопрогулка",
            "Велопутешествие",
            "Стрипбар",
            "Настольные игры",
            "Уличная музыка",
            "Музыка",
            "Природа",
            "Закаты",
            "Пикники",
            "Гастрономия",
            "Экскурсии",
            "Театр",
            "Кино",
            "Книги",
            "Танцы",
            "Путешествия",
        )
        assertEquals(emptyList(), added.filterNot { it in ProfileCatalog.INTERESTS })
        val value = ProfileValidation.validate(
            UpdateProfileRequest(username = "аня", interests = added),
            today,
        )
        assertEquals(added, value.interests)
    }

    @Test
    fun `blank optional text is stored as null and username is trimmed`() {
        val value = ProfileValidation.validate(
            UpdateProfileRequest(username = "  аня  ", bio = "   ", gender = " female "),
            today,
        )
        assertEquals("аня", value.username)
        assertNull(value.bio)
        assertEquals("FEMALE", value.gender)
    }
}
