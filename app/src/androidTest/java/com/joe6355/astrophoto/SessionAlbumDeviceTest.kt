package com.joe6355.astrophoto

import android.content.ContentUris
import android.content.ContentValues
import android.os.Build
import android.provider.MediaStore
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso.pressBack
import androidx.test.platform.app.InstrumentationRegistry
import com.joe6355.astrophoto.ui.theme.AstroPhotoTheme
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class SessionAlbumDeviceTest {
    @get:Rule(order = 0) val foreground = AstroUiForegroundRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<AstroUiTestActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "AlbumQA" + UUID.randomUUID().toString().replace("-", "").take(12)
    private val folder = "Session_20260805_035331_$name"
    private val path = "Pictures/AstroPhoto/$folder/"
    private val session = SessionSummary(folder, name, path, 0, 6, 0, 0L, "")
    private var resultAds = 0

    private fun openAlbum(count: Int = 6, transitionsEnabled: Boolean = true) {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val sky = File.createTempFile("album-", ".jpg", context.cacheDir)
        val jpeg = try { makeStarField(context, sky); sky.readBytes() } finally { sky.delete() }
        val resolver = context.contentResolver
        repeat(count) { i ->
            val uri = checkNotNull(resolver.insert(processedImagesCollection(), ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "AstroSeries_20260805_035331_${(i + 1).toString().padStart(3, '0')}.jpg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${path}Lights/JPEG/")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }))
            resolver.openOutputStream(uri)!!.use { it.write(jpeg) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        }
        compose.setContent {
            AstroPhotoTheme(transitionsEnabled = transitionsEnabled) {
                SessionDetailsScreen(session.copy(lightsJpeg = count), {}, {}, {}, {}, {},
                    onShowResultAd = { source ->
                        assertTrue(source.isAttachedToWindow && source.hasWindowFocus())
                        resultAds++
                    })
            }
        }
        waitFor("Все $count")
    }

    private fun waitFor(label: String) {
        compose.waitUntil(45_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }

    @After fun removeOwnCopies() {
        if (Build.VERSION.SDK_INT < 29) return
        runBlocking { SessionFileManager(context).deleteSession(session).getOrThrow() }
        val files = MediaStore.Files.getContentUri("external")
        val resolver = context.contentResolver
        resolver.query(files, arrayOf("_id", "_display_name", "relative_path"),
            "_display_name LIKE ?", arrayOf("%$name%"), null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val export = cursor.getString(1).startsWith("AstroPhoto_${name}_")
                if (export && cursor.getString(2) in setOf("Movies/AstroPhoto/", "Documents/AstroPhoto/Exports/")) {
                    resolver.delete(ContentUris.withAppendedId(files, cursor.getLong(0)), null, null)
                }
            }
        }
    }

    @Test fun thumbnailsAndGridOpenTheRightFrameAndReturnToTheirOrigin() {
        openAlbum(10)
        compose.onNodeWithText("5 августа 2026").assertIsDisplayed()
        val bounds = compose.onNodeWithTag("session-details-list").getUnclippedBoundsInRoot()
        val more = if (bounds.bottom - bounds.top >= 696.dp) "+5" else "+8"
        compose.onNodeWithText(more).assertIsDisplayed()
        compose.onNodeWithTag("album-frame-0").assertWidthIsAtLeast(88.dp)
        compose.onNodeWithTag("album-frame-1").performClick()
        waitFor("2 / 10")
        compose.onNodeWithTag("session-frame-pager").performTouchInput { swipeLeft() }
        compose.onNodeWithTag("session-frame-position").assertTextEquals("3 / 10")
        compose.onNodeWithContentDescription("Назад").performClick()
        compose.onNodeWithText(more).performClick()
        compose.onNodeWithTag("album-grid").assertIsDisplayed()
        compose.onNodeWithTag("album-frame-9").performClick()
        waitFor("10 / 10")
        compose.onNodeWithContentDescription("Назад").performClick()
        compose.onNodeWithText("Отбор и обрезка").performClick()
        compose.onNodeWithText("Автоотбор JPEG").assertIsDisplayed()
        pressBack()
        compose.onNodeWithTag("session-details-list").assertIsDisplayed()
    }

    @Test fun instantPanelsKeepAlbumNavigationAndDismissalAvailable() {
        openAlbum(transitionsEnabled = false)
        compose.onNodeWithContentDescription("Меню сессии").performClick()
        compose.onNodeWithText("Сведения о съёмке").assertIsDisplayed()
        compose.onNodeWithContentDescription("Закрыть").performClick()
        compose.onNodeWithText("Улучшить фото").performClick()
        waitFor("Доступно кадров: 6")
        compose.onNodeWithText("Создать снимок").performScrollTo().assertIsEnabled()
        pressBack()
        compose.onNodeWithText("Все 6").assertIsDisplayed()
    }

    @Test fun onlyCompletedScanRequestsAnAdOnce() {
        openAlbum()
        compose.onNodeWithText("Распознать объекты").performClick()
        compose.onNodeWithText("Начать").performClick()
        waitFor("Остановить")
        compose.onNodeWithText("Остановить").performClick()
        waitFor("Распознавание остановлено")
        compose.onNodeWithText("Готово").performClick()
        compose.runOnIdle { assertEquals(0, resultAds) }
        compose.onNodeWithText("Распознать объекты").performClick()
        compose.onNodeWithText("Начать").performClick()
        waitFor("Распознавание завершено")
        compose.onNodeWithText("Проверено 6 из 6").assertIsDisplayed()
        compose.onNodeWithText("Готово").performClick()
        compose.runOnIdle { assertEquals(1, resultAds) }
    }

    @Test fun albumSheetsCreateVideoAndArchive() {
        openAlbum()
        compose.runOnIdle { assertEquals(0, resultAds) }
        compose.onNodeWithText("Создать таймлапс").performClick()
        compose.onNodeWithText("5 кадр/с", substring = true).performClick()
        compose.onNodeWithText("2 кадр/с").performClick()
        compose.onNodeWithText("6 кадров · ≈ 3 с · без брака").assertIsDisplayed()
        compose.onNodeWithText("Создать MP4").performClick()
        waitFor("Поделиться MP4")
        compose.runOnIdle { assertEquals(1, resultAds) }
        compose.onNodeWithContentDescription("Закрыть").performClick()
        compose.onNodeWithText("Создать таймлапс").performClick()
        compose.onNodeWithText("Поделиться MP4").assertIsDisplayed()
        compose.onNodeWithContentDescription("Закрыть").performClick()
        compose.runOnIdle { assertEquals(1, resultAds) }
        compose.onNodeWithContentDescription("Меню сессии").performClick()
        compose.onNodeWithText("Экспорт ZIP").performClick()
        compose.onNodeWithText("Создать архив").performClick()
        waitFor("Поделиться ZIP")
        compose.runOnIdle { assertEquals(1, resultAds) }
        compose.onNodeWithContentDescription("Закрыть").performClick()
        compose.onNodeWithText("Результаты обработки").performClick()
        waitFor("Результатов пока нет")
    }

    @Test fun starTrailsSheetCreatesSeparatePngAndOpensEditor() {
        openAlbum(2, transitionsEnabled = false)
        compose.onNodeWithTag("session-details-list").performScrollToNode(hasText("Звёздные треки"))
        compose.onNodeWithText("Звёздные треки").performClick()
        waitFor("Кадров для треков · 2")
        compose.onNodeWithText("Ручная обработка").assertDoesNotExist()
        compose.onNodeWithTag("trails-start").performScrollTo().assertIsEnabled()
        compose.waitForIdle()
        saveSkyScreen("trails")
        compose.onNodeWithTag("trails-start").performClick()
        waitFor("Редактор")
        compose.onNodeWithText("Не удалось прочитать изображение").assertDoesNotExist()
        val resolver = context.contentResolver
        val names = mutableListOf<String>()
        resolver.query(processedImagesCollection(), arrayOf("_display_name", "mime_type"),
            "relative_path = ?", arrayOf("${path}Processed/"), null)!!.use { cursor ->
            while (cursor.moveToNext()) {
                names += cursor.getString(0)
                assertEquals("image/png", cursor.getString(1))
            }
        }
        assertTrue(names.toString(), names.single().let { it.startsWith("StarTrails_") && it.endsWith(".png") })
        assertEquals(2, runBlocking { SessionFramesRepository(context).loadFrames(session) }.count {
            it.category == SessionFrameCategory.LIGHTS_JPEG
        })
    }

    @Test fun manualProcessingFromSheetOpensEditor() {
        openAlbum()
        compose.onNodeWithText("Улучшить фото").performClick()
        waitFor("Доступно кадров: 6")
        compose.onNodeWithText("Создать снимок").assertIsEnabled()
        compose.onNodeWithText("Ручная обработка").performClick()
        compose.onNodeWithText("OFF").performScrollTo().performClick()
        compose.onNodeWithText("Сложить JPEG").performScrollTo().performClick()
        waitFor("Редактор")
        compose.onNodeWithText("Не удалось прочитать изображение").assertDoesNotExist()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription("После обработки").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("После обработки").assertIsDisplayed()
        pressBack()
        waitFor("Результаты обработки")
        pressBack()
        waitFor("Все 6")
        compose.runOnIdle { assertEquals(0, resultAds) }
    }

    @Test fun emptySessionOffersManagementButCannotStartVideoOrScan() {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        compose.setContent {
            AstroPhotoTheme { SessionDetailsScreen(session.copy(lightsJpeg = 0), {}, {}, {}, {}, {}) }
        }
        waitFor("Основных кадров пока нет")
        compose.onNodeWithText("Распознать объекты").assertDoesNotExist()
        compose.onNodeWithText("Создать таймлапс").performClick()
        compose.onNodeWithText("Создать MP4").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Закрыть").performClick()
        compose.onNodeWithContentDescription("Меню сессии").performClick()
        compose.onNodeWithText("Переименовать").performClick()
        compose.onNodeWithText("Новое имя").assertIsDisplayed()
        compose.onNodeWithText("Отмена").performClick()
        compose.onNodeWithContentDescription("Меню сессии").performClick()
        compose.onNodeWithText("Удалить сессию").performClick()
        compose.onNodeWithText("Удалить сессию?").assertIsDisplayed()
        compose.onNode(hasText(name) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNodeWithText("Продолжить").assertIsDisplayed()
        compose.onNodeWithText("Отмена").performClick()
        compose.onNodeWithTag("session-details-list").assertIsDisplayed()
    }
}
