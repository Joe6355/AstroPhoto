package com.joe6355.astrophoto

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class PlannerPlacesTest {
    @Test fun bundledCatalogueFindsCitiesByRussianOrLatinNameAndSuppliesTheirZone() {
        val index = readPlannerCities(File("src/main/assets/planner-cities.tsv.gz").inputStream())
        for ((query, expectedName, timeZone) in listOf(
            Triple(" сысер ", "Сысерть", "Asia/Yekaterinburg"),
            Triple("королев", "Королёв", "Europe/Moscow"),
            Triple("SYDNEY", "Сидней", "Australia/Sydney"),
            Triple("берлин", "Берлин", "Europe/Berlin")
        )) {
            val result = searchPlannerCities(index, query).first()
            assertEquals(expectedName, result.place.name)
            assertEquals(timeZone, result.place.zone.id)
            assertTrue(result.area.isNotBlank())
        }
        assertTrue(searchPlannerCities(index, "").isEmpty())
        assertTrue(searchPlannerCities(index, "неизвестныйгород123").isEmpty())
        assertTrue(searchPlannerCities(index, "сан", limit = 5).size <= 5)
    }
}
