package com.joe6355.astrophoto

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.DateTimeException
import java.time.ZoneId
import java.util.Locale
import java.util.zip.GZIPInputStream

class PlannerPlacesTest {
    @Test fun compactReaderRetainsCatalogueOrderNamesLocationsAndRegions() {
        val source = File("src/main/assets/planner-cities.gzip")
        val cities = readPlannerCities(source.inputStream())
        val russian = Locale.forLanguageTag("ru")
        val countries = mutableMapOf<String, String>()
        var index = 0
        GZIPInputStream(source.inputStream()).bufferedReader().forEachLine { row ->
            val fields = row.split('\t')
            assertEquals(7, fields.size)
            val zone = try { ZoneId.of(fields[4]) } catch (_: DateTimeException) { return@forEachLine }
            val city = cities[index++]
            assertEquals(PlannerPlace(fields[0], fields[5].toDouble(), fields[6].toDouble(), zone), city.place)
            if (fields[1].isNotEmpty()) assertTrue(city.exact(fields[1].trim().lowercase(Locale.ROOT).replace('ё', 'е')))
            val country = countries.getOrPut(fields[2]) {
                Locale.Builder().setRegion(fields[2]).build().getDisplayCountry(russian)
            }
            assertEquals(listOf(fields[3], country).filter(String::isNotBlank).distinct().joinToString(", "), city.area)
        }
        assertEquals(index, cities.size)
    }

    @Test fun bundledCatalogueFindsCitiesByRussianOrLatinNameAndSuppliesTheirZone() {
        val index = readPlannerCities(File("src/main/assets/planner-cities.gzip").inputStream())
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
