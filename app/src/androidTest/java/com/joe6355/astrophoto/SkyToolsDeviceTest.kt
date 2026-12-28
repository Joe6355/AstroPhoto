package com.joe6355.astrophoto

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.espresso.Espresso.pressBack
import androidx.test.platform.app.InstrumentationRegistry
import com.joe6355.astrophoto.ui.theme.AstroPhotoTheme
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.runBlocking
import java.io.File
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Only enabled for explicit UI reviews on the isolated sample-data emulator. */
internal fun saveSkyScreen(label: String) {
    if (InstrumentationRegistry.getArguments().getString("skyReport") != "1") return
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val destination = checkNotNull(instrumentation.targetContext.getExternalFilesDir(null))
    instrumentation.waitForIdleSync()
    // Let SurfaceFlinger present the frame after Compose has updated the semantics tree.
    try { instrumentation.uiAutomation.waitForIdle(250L, 3_000L) }
    catch (_: java.util.concurrent.TimeoutException) { /* Another window can emit accessibility events. */ }
    val screen = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
    try {
        File(destination, "sky-$label.png").outputStream().use {
            check(screen.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    } finally { screen.recycle() }
}

class SkyToolsDeviceTest {
    @get:Rule(order = 0) val foreground = AstroUiForegroundRule()
    // Queue IO completions on the Compose clock so they cannot resume inside the first layout.
    @OptIn(ExperimentalTestApi::class)
    @get:Rule(order = 1) val compose = createAndroidComposeRule<AstroUiTestActivity>(StandardTestDispatcher())
    private val city = plannerCities.first()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun plannerCalendarMapAndBackPreservePlaceUntilExplicitConfirmation() {
        val prefs = InstrumentationRegistry.getInstrumentation().context.getSharedPreferences(
            "sky_tools_picker_ui_test", Context.MODE_PRIVATE)
        val store = PlannerPlaceStore(prefs)
        store.select(city, false)
        compose.setContent { AstroPhotoTheme { NightPlannerScreen(store, false, {}, {}, {}) } }
        compose.onNodeWithTag("open-sky-calendar").performScrollTo().performClick()
        compose.onNodeWithTag("sky-calendar").assertIsDisplayed()
        pressBack()
        compose.onNodeWithTag("open-light-atlas").performScrollTo().performClick()
        compose.waitUntil(30_000) {
            compose.onAllNodes(hasTestTag("atlas-darker") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("atlas-use").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Приблизить").performClick()
        compose.onNodeWithTag("light-map").assert(hasContentDescription("80 км", substring = true))
        compose.onNodeWithTag("atlas-darker").performScrollTo().performClick()
        compose.waitUntil(30_000) {
            compose.onAllNodes(hasTestTag("atlas-use") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        saveSkyScreen("map")
        compose.onNodeWithTag("atlas-use").performScrollTo().performClick()
        compose.onNodeWithText("Отмена").performClick()
        assertEquals(city, store.manualOverride())
        compose.onNodeWithTag("atlas-use").performClick()
        compose.waitUntil(25_000) { compose.onAllNodes(hasText("Выбрать") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Выбрать").performClick()
        compose.onNodeWithText("Своя точка", substring = true).assertExists()
        val point = checkNotNull(store.manualOverride())
        val distance = AtlasPoint(city.latitude, city.longitude).distanceTo(AtlasPoint(point.latitude, point.longitude))
        assertTrue(distance in 5.0..80.0)
    }

    @Test fun calendarCanFilterDaysAndMoveBackAcrossYearBoundary() {
        compose.setContent { AstroPhotoTheme { SkyCalendarScreen(city, LocalDate.of(2026, 12, 31)) {} } }
        compose.onNodeWithTag("calendar-next").performClick()
        compose.onNodeWithTag("event-filter-CONJUNCTION").assertIsDisplayed().performClick().assertIsSelected()
        compose.onNodeWithTag("event-filter-SHOWER").performClick()
        compose.onNodeWithTag("calendar-day-4").performScrollTo().performClick()
        compose.waitUntil(35_000) { compose.onAllNodesWithText("Квадрантиды").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Квадрантиды").performScrollTo().assertIsDisplayed()
        compose.waitForIdle()
        saveSkyScreen("calendar")
        compose.onNodeWithTag("calendar-day-5").performScrollTo().performClick()
        compose.onNodeWithText("В этот день нет выбранных событий.").assertExists()
        compose.onNodeWithText("Весь месяц").performClick()
        compose.onNodeWithText("Квадрантиды").assertExists()
        compose.onNodeWithTag("calendar-previous").performScrollTo().performClick()
        compose.waitUntil(35_000) { compose.onAllNodesWithText("Геминиды").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("calendar-list").performScrollToNode(hasTestTag("calendar-info"))
        compose.onNodeWithTag("calendar-info").performClick()
        compose.onNodeWithText("Astronomy Engine", substring = true).assertExists()
        compose.onNodeWithText("Понятно").performClick()
        compose.onNodeWithText("Astronomy Engine", substring = true).assertDoesNotExist()
    }

    @Test fun swipingAcrossNewYearResetsTheSelectedDayButKeepsTheFilter() {
        compose.setContent { AstroPhotoTheme { SkyCalendarScreen(city, LocalDate.of(2026, 12, 27)) {} } }
        compose.waitUntil(35_000) { compose.onAllNodesWithText("Геминиды").fetchSemanticsNodes().isNotEmpty() }
        saveSkyScreen("december")
        compose.onNodeWithTag("event-filter-SHOWER").performClick()
        compose.onNodeWithTag("calendar-day-14").performClick().assertIsSelected()
        compose.onNodeWithTag("calendar-grid").performTouchInput { swipeLeft() }
        compose.onNodeWithTag("calendar-month").assertTextEquals("Январь 2027")
        compose.onNodeWithTag("event-filter-SHOWER").assertIsSelected()
        compose.onNodeWithTag("calendar-day-14").assertIsNotSelected()
        compose.waitUntil(35_000) { compose.onAllNodesWithText("Квадрантиды").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Квадрантиды").performClick().assert(hasStateDescription("Развёрнуто"))
        compose.onNodeWithTag("calendar-grid").performTouchInput { swipeRight() }
        compose.onNodeWithTag("calendar-month").assertTextEquals("Декабрь 2026")
        compose.onNodeWithTag("calendar-day-14").assertIsNotSelected()
        compose.onNodeWithTag("calendar-grid").performTouchInput { swipeRight() }
        compose.onNodeWithTag("calendar-month").assertTextEquals("Ноябрь 2026")
        compose.onNodeWithText("Сегодня").performClick()
        compose.onNodeWithTag("calendar-month").assertTextEquals("Декабрь 2026")
    }

    @Test fun holdingAnOffCentrePointOpensItsRouteOnceWithoutSavingOrUsingTheStartLocation() {
        val place = city.copy(name = "Уфа", latitude = 54.74, longitude = 55.97)
        val launches = mutableListOf<Intent>()
        val intercept = object : ContextWrapper(compose.activity) {
            override fun startActivity(intent: Intent) { launches += intent }
        }
        compose.setContent {
            CompositionLocalProvider(LocalContext provides intercept) {
                AstroPhotoTheme { LightAtlasScreen(place, {}, { fail("A route must not change the plan") }) }
            }
        }
        compose.waitUntil(25_000) {
            compose.onAllNodes(hasTestTag("atlas-route") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        val map = compose.onNodeWithTag("light-map")
        val coordinates = compose.onNodeWithTag("atlas-coordinates")
        coordinates.assertTextEquals("54.74000, 55.97000").assertHasClickAction()
        val size = map.fetchSemanticsNode().size
        val position = Offset((size.width * 2 / 3).toFloat(), (size.height / 3).toFloat())
        val expected = AtlasView(AtlasPoint(place.latitude, place.longitude), 160.0)
            .at(position.x / size.width.toDouble() - .5, (position.y - size.height * .5) / size.width)
        map.performTouchInput { longClick(position) }
        compose.waitForIdle()
        coordinates.assertTextEquals(expected.coordinates())
        val intent = launches.single()
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("ru.yandex.yandexnavi", intent.`package`)
        val uri = checkNotNull(intent.data)
        assertEquals("yandexnavi", uri.scheme)
        assertEquals("build_route_on_map", uri.host)
        assertEquals(setOf("lat_to", "lon_to"), uri.queryParameterNames)
        assertEquals(expected.coordinates(), "${uri.getQueryParameter("lat_to")}, ${uri.getQueryParameter("lon_to")}")
        compose.onNodeWithTag("atlas-route").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(2, launches.size)
            assertEquals(uri, launches.last().data)
        }
        map.performScrollTo().performTouchInput { swipeUp(durationMillis = 1100) }
        map.performTouchInput {
            down(0, center - Offset(width * .1f, 0f))
            down(1, center + Offset(width * .1f, 0f))
            advanceEventTime(950)
            up(1)
            up(0)
        }
        map.performTouchInput { doubleClick(center) }
        map.performTouchInput { click(position) }
        compose.runOnIdle { assertEquals(2, launches.size) }
    }

    @Test fun routeFallbacksKeepTheSignedCoordinatesAndHandleMissingApps() {
        val point = AtlasPoint(-12.345678, -179.987654)
        val attempts = mutableListOf<Intent>()
        assertTrue(point.openDirections { intent ->
            attempts += intent
            if (attempts.size == 1) throw SecurityException("blocked")
            if (intent.`package` != null) throw ActivityNotFoundException()
        })
        assertEquals(listOf("ru.yandex.yandexnavi", "ru.yandex.yandexmaps", "com.google.android.apps.maps", null),
            attempts.map { it.`package` })
        val browser = checkNotNull(attempts.last().data)
        assertEquals("https", browser.scheme)
        assertEquals("yandex.ru", browser.host)
        assertEquals("~-12.34568,-179.98765", browser.getQueryParameter("rtext"))
        assertEquals(browser, attempts[1].data)
        assertEquals("-12.34568,-179.98765", attempts[2].data?.getQueryParameter("destination"))
        assertFalse(point.openDirections { throw ActivityNotFoundException() })
    }

    @Test fun draggingAndPinchingMoveTheMapWithoutMovingThePageOrSavingThePoint() {
        val place = city.copy(name = "Уфа", latitude = 54.74, longitude = 55.97)
        var saved: PlannerPlace? = null
        compose.setContent { AstroPhotoTheme { LightAtlasScreen(place, {}, { saved = it }) } }
        compose.waitUntil(25_000) { compose.onAllNodesWithText("Сильная засветка").fetchSemanticsNodes().isNotEmpty() }
        val map = compose.onNodeWithTag("light-map")
        val original = map.fetchSemanticsNode()
        val centre = hasContentDescription("54.74000, 55.97000", substring = true)
        // Slow approach through touch slop, then one coalesced move on the way back.
        // Opposite drags must cancel even when the event spacing differs.
        map.performTouchInput {
            down(center)
            for (px in 1..6) moveTo(center + Offset(px.toFloat(), 0f))
            moveTo(center + Offset(width * .25f, 0f))
            up()
        }
        map.assert(!centre).performTouchInput {
            down(center + Offset(width * .25f, 0f))
            moveTo(center)
            up()
        }
        map.assert(centre)
        compose.onNodeWithTag("atlas-use").assertIsNotEnabled()
        map.performTouchInput { click(center - Offset(width * .15f, 0f)) }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("light-map") and !centre).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("К исходной точке").performClick()
        map.assert(centre).performTouchInput { swipeUp(startY = height * .78f, endY = height * .28f) }
        map.assert(!centre)
        assertEquals(original.boundsInRoot, map.fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithContentDescription("К исходной точке").performClick()
        map.assert(centre).performTouchInput {
            down(0, center - Offset(width * .08f, 0f))
            down(1, center + Offset(width * .08f, 0f))
            for (step in 1..10) {
                val radius = Offset(width * (.08f + .02f * step), 0f)
                updatePointerTo(0, center - radius)
                updatePointerTo(1, center + radius)
                move()
            }
            up(1)
            up(0)
        }
        map.assert(!hasContentDescription("160 км", substring = true))
        compose.onNodeWithContentDescription("К исходной точке").performClick()
        map.assert(centre).assert(hasContentDescription("160 км", substring = true))
        map.performTouchInput { doubleClick(center + Offset(width * .2f, 0f)) }
        map.assert(!centre).assert(hasContentDescription("80 км", substring = true))
        compose.onNodeWithContentDescription("К исходной точке").performClick()
        map.assert(centre)
        compose.onNodeWithTag("atlas-use").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Дороги и реки").assertIsOn().performClick().assertIsOff()
        compose.onNodeWithContentDescription("Дороги и реки").performClick().assertIsOn()
        compose.onNodeWithContentDescription("О карте и данных").performClick()
        compose.onNodeWithText("CC BY 4.0", substring = true).assertExists()
        compose.onNodeWithText("Понятно").performClick()
        compose.runOnIdle { assertNull(saved) }
    }

    @Test fun narrowPlannerCanReachAllToolsWithLargeTextAndRedNightMode() {
        val prefs = InstrumentationRegistry.getInstrumentation().context.getSharedPreferences(
            "sky_tools_narrow_picker", Context.MODE_PRIVATE)
        val store = PlannerPlaceStore(prefs)
        store.select(city, false)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.6f)) {
                AstroPhotoTheme(redNight = true, transitionsEnabled = false) {
                    Box(Modifier.width(320.dp)) { NightPlannerScreen(store, false, {}, {}, {}) }
                }
            }
        }
        compose.onNodeWithTag("open-sky-map").assertIsDisplayed()
        compose.onNodeWithTag("open-sky-calendar").assertIsDisplayed()
        compose.onNodeWithTag("open-light-atlas").assertIsDisplayed()
        compose.waitUntil(25_000) {
            compose.onAllNodesWithText("Над горизонтом · ", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        saveSkyScreen("planner-narrow")
        compose.onNodeWithTag("open-sky-calendar").performClick()
        compose.onNodeWithTag("calendar-day-21").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("calendar-day-21").assertIsSelected()
        compose.onNodeWithTag("event-filter-CONJUNCTION").performScrollTo().performClick().assertIsSelected()
        val firstFilter = compose.onNodeWithTag("event-filter-ALL").fetchSemanticsNode().boundsInRoot
        val meteorFilter = compose.onNodeWithTag("event-filter-SHOWER").fetchSemanticsNode().boundsInRoot
        assertEquals(firstFilter.top, meteorFilter.top, 1f)
        saveSkyScreen("calendar-narrow")
        pressBack()
        compose.onNodeWithTag("open-light-atlas").performClick()
        compose.waitUntil(35_000) {
            compose.onAllNodes(hasTestTag("atlas-darker") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("atlas-coordinates").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("atlas-route").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("atlas-use").performScrollTo().assertIsDisplayed()
        saveSkyScreen("atlas-narrow")
        pressBack()
        compose.onNodeWithTag("planner-place").assertTextContains(city.name)
    }

    @Test fun pathOverlayUsesTheActualTargetAndJpegFieldOfView() {
        val now = Instant.parse("2026-12-26T17:00:00Z")
        val target = PlannerTarget.POLARIS
        val current = targetPosition(target, city, now)
        val pointing = finderOrientation(current.azimuth, current.altitude)
        val frame = FinderFrame(FinderOptics(900.0, 900.0, 1280, 720, 1), FinderOptics(3000.0, 3000.0, 4000, 3000, 1))
        compose.setContent {
            AstroPhotoTheme {
                Box(Modifier.fillMaxSize()) {
                    MotionOverlay(SkyGuide(city, target), now, CaptureMotionPlan(0, 3_600_000), frame, pointing, 0, 0.0)
                }
            }
        }
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("camera-motion-forecast").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("camera-motion-forecast").assertIsDisplayed().assert(hasText("пикс.", substring = true))
    }

    @Test fun projectedGalaxyRequiresConfirmationAndSurvivesReindexing() {
        val photo = File.createTempFile("collection-sample-", ".jpg", context.cacheDir)
        val reference = ImageSourceReference(photo.name, null, null, photo.absolutePath)
        val galaxy = PlannerTarget.M82
        fun confirmed() = PhotoFigureJournal.entries(context).single { it.photo.displayName == photo.name }.confirmed
        try {
            makeStarField(context, photo)
            val original = photo.readBytes()
            val solution = runBlocking {
                PhotoRegionSource.open(context, reference).use {
                    checkNotNull(PhotoStarRecognizer(context.assets).recognize(it))
                }
            }
            assertTrue(solution.labels.isNotEmpty())
            assertTrue(solution.objects.any { it.target == galaxy })
            fun record() = assertEquals(PhotoIndexResult.INDEXED,
                PhotoFigureJournal.recordRecognition(context, reference, solution))
            record()
            assertTrue(confirmed().isEmpty())
            assertFalse(PhotoFigureJournal.confirm(context, reference, PlannerTarget.SIRIUS, true))
            assertFalse(PhotoFigureJournal.confirm(context, reference, PlannerTarget.ANDROMEDA, true))
            compose.setContent { AstroPhotoTheme { SkyCollectionDialog(emptyList()) {} } }
            compose.waitUntil(30_000) { compose.onAllNodesWithTag("collection-search").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("collection-count").assertIsDisplayed()
            compose.waitForIdle()
            saveSkyScreen("collection")
            compose.onNodeWithTag("collection-search").performTextReplacement("М 82")
            compose.onNodeWithTag("collection-M82").performScrollTo().performClick()
            compose.onNodeWithText("Вижу объект · добавить").performScrollTo().assertIsDisplayed()
            compose.waitUntil(20_000) {
                compose.onAllNodesWithText("JPEG", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
            }
            saveSkyScreen("collection-detail")
            compose.onNodeWithTag("finder-frame-${photo.name}").performScrollTo().performClick()
            compose.onNodeWithTag("gallery-title").assertTextEquals(photo.name)
            compose.waitUntil(30_000) {
                compose.onAllNodesWithText("Распознано звёзд", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("photo-stars-status").assertTextContains(solution.matchedStars.toString(), substring = true)
            compose.onNodeWithText("1:1").performScrollTo().performClick()
            compose.waitUntil(15_000) {
                compose.onAllNodes(hasTestTag("photo-resolution") and hasStateDescription("Детали загружены"))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("photo-viewport").assertIsDisplayed()
            compose.waitForIdle()
            saveSkyScreen("collection-photo")
            compose.onNodeWithTag("gallery-back").performClick()
            assertTrue(confirmed().isEmpty())
            compose.onNodeWithText("Вижу объект · добавить").performScrollTo().performClick()
            compose.waitUntil(30_000) { galaxy in confirmed() }
            record()
            assertTrue(galaxy in confirmed())
            compose.waitUntil(30_000) {
                compose.onAllNodesWithText("убрать отметку", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("убрать отметку", substring = true).performScrollTo().performClick()
            compose.waitUntil(30_000) { confirmed().isEmpty() }
            assertArrayEquals(original, photo.readBytes())
        } finally {
            PhotoFigureJournal.record(context, reference, emptySet())
            photo.delete()
        }
    }
}
