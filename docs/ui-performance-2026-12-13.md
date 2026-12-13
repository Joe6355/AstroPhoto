# AstroPhoto · Интерфейс и скорость, 13 декабря 2026

Рабочая ветка `codex/night-planner` на `9fc8524`. За исходную версию взята локальная сборка вместе с уже начатыми карточками объектов. Перед работой сохранена копия 22 локально изменённых и новых файлов в `artifacts/ui-perf-1213/before/`. Версию приложения и настройки подписи не меняли. Телефон и черновик RuStore не использовали.

## Интерфейс

- В «Настройки → Интерфейс» добавлен переключатель «Плавные переходы». По умолчанию включён. Сохраняется при перезапуске и при сохранении параметров камеры. Реагирует вся строка. При выключении экраны сменяются, разделы раскрываются и стрелки переключают фотографии без анимации. Звёздный фон на главном экране становится неподвижным. Сохраняются прокрутка пальцем, индикаторы выполнения и системная обратная связь.
- Экран появляется за 210 мс с небольшим сдвигом и изменением прозрачности. Предыдущий экран с камерой или просмотрщиком при этом не удерживается. У звёздного фона основная часть вынесена в статические слои. Обновления прогресса обработки не требуют пересчёта всей навигации. Гистограмма получает новые отсчёты внутри своего компонента.
- Для основных, контурных и текстовых кнопок используются общие размеры, отступы, шрифт и скругления. Минимальная высота 48 dp. Выбранные варианты, подписи, предупреждения и состояние файлов используют цвета текущей темы. В галерее и журнале одинаковые стрелки.
- Исправлены переносы в самопроверке и настройках, выравнивание кнопок съёмки, перекрытие верхней панели камеры и гистограммы. Длинные имена в окнах удаления вынесены из заголовка, содержимое доступно для прокрутки. После экспорта путь показан один раз. В ручном режиме карты можно вернуться к северу. На широких экранах навигация находится сбоку, а длинные строки справки и настроек ограничены по ширине.
- Редактор показывает исходный кадр, пока готовится первый предпросмотр. Первая обработка начинается без задержки. Устаревший расчёт при новом движении ползунка прерывается по строкам или блокам.

## Обработка

- Декодирование небольших копий JPEG повторно использует поток для EXIF, размеров и пикселей. Перемотка ограничена 128 КиБ, при большем заголовке файл открывается повторно. Для полноразмерного кеша подбираются широкие полосы с учётом бюджета памяти. Строки ARGB копируются через типизированный буфер.
- При ручном сложении рабочие массивы используются повторно. Для обычного среднего без тёмных кадров применяется таблица прежнего преобразования, только если она помещается в доступный бюджет. Правила отбора, выравнивания, сигма-отсечения и калибровки не менялись.
- Детектор переиспользует массив локального фона и останавливает отбор при достижении лимита. Для сопоставления звёзд добавлен пространственный индекс с прежней точной проверкой скалярного произведения. Отбрасываются только несовместимые зеркальные треугольники с запасом на допуск. Каталог переиспользуется в пределах галереи.
- Таймлапс переиспользует текстуру. Подходящий по размеру непрозрачный sRGB-кадр загружается без промежуточного холста. Для остальных сохраняются подгонка и чёрные поля. Контекст EGL закреплён за потоком кодирования, включая паузы обратного вызова. Разрешение видео, частота, битрейт и выбор кадров сохранены.

## Условия и проверка

Для проверок использовали изолированный Android Emulator `UiPerf`, API 34 x86_64, программная графика SwiftShader и эмулируемая камера, пакет `com.joe6355.astrophoto.qa20261017`. Загруженные на эмулятор копии не связаны с основной установкой. После проверки удалены созданный для неё эмулятор и четыре временных тестовых APK с копиями архивных JPEG. Исходные фотографии не менялись. Журналы и галерея доступны локально, в Git не добавлены.

Проверены портретный режим 360 × 640 dp, альбомный 640 × 360 dp, планшет около 914 × 686 dp, шрифт 100 и 200 %, светлая, тёмная, очень тёмная и красная темы. Проверены отдельные сочетания параметров, полного перебора не было. Локальная галерея из 48 снимков лежит в `artifacts/ui-perf-1213/interface.html`. В ней кадры из автоматических сценариев, без личных фотографий. На экранах фотосъёмки эмулятор может показывать белый фон и цветную тестовую таблицу.

- Переключатель проверен в работающем приложении через переход в настройки, нажатие, принудительную остановку и повторный запуск. Значение сохранилось. Проверены открытие и закрытие панелей с выключенными переходами. При отключении переходов нижняя панель открывается без ручки перетаскивания. Её можно закрыть кнопкой, касанием снаружи или системной командой «Назад», если операция разрешает закрытие.
- По снимкам исправлены раздельный перенос величины и единицы размера файла, сдвиг миниатюр на широком экране и дублирование имени при экспорте. Тест гистограммы последовательно передал три состояния и проверил неизменность счётчика обновлений родительского компонента.
- Обработка проверена на JPEG со всеми восемью вариантами ориентации EXIF, неполной последней полосой и увеличенным заголовком. Проверены закрытие потоков, экспорт и повторное чтение кадров MP4, поворот, смешанные размеры и приостановка обработчика прогресса.
- Две проверки превышали время ожидания. Одна открывала пустую сессию, другая — карточку звезды. Задержка карточки воспроизведена и на исходной сборке. Снимок во время сбоя показал открывшуюся карточку Chara с индикатором вместо данных. Теперь краткое состояние чтения альбома занимает ту же строку, что сообщение о пустой сессии, а справочник звёзд читается на фоне один раз для галереи после подтверждения звёзд. На входе в карточку используется готовая таблица. Во время поиска под действия заранее отводится место. Масштаб тестового снимка в портретном режиме оставался 83 % вместо скачка с 91 до 83 %. Проверена прокрутка инструментов при высоте окна просмотра 160 dp.

## Сборка и тесты

Успешно собраны `assembleDebug` и `assembleDebugAndroidTest`. В `testDebugUnitTest` прошли 1 447 из 1 451 теста, ошибок нет. Четыре диагностики требуют явного указания локальных копий и в обычном прогоне пропущены. В `lintDebug` нет ошибок, 23 предупреждения. Из них 13 касаются расширений KTX, 5 — порядка параметров Compose, 3 — версий зависимостей, по одному для целевой версии Android и конструктора View. Все отмеченные строки найдены в исходниках до этой задачи.

Отладочный APK `app/build/outputs/apk/debug/app-debug.apk` имеет версию 0.10.23 (34), SHA-256 `0f5800029d888446b2c73dc69ded485ef21063dca4f4c7e9cc881f9e81091f19`. На телефон эту сборку не устанавливали.

Для воспроизведения из корня проекта с установленными зависимостями и JDK Android Studio выполнить `.\gradlew.bat --offline --max-workers=1 --no-configuration-cache assembleDebug assembleDebugAndroidTest testDebugUnitTest lintDebug --continue`. Журнал сборки сохранён в `artifacts/ui-perf-1213/final.log`. В обычных отладочных APK нет временных сценариев сбора снимков и проверки архива. Релизный APK не выпускался.

В отдельном прогоне прошли **4 из 4** пропущенных тестов. Имена классов и методов сверены с XML основного прогона. Итого без ошибок и пропусков за два запуска — 1 451 уникальный модульный тест. На локальных копиях проверены анализ с ограничением длинной стороны до 960, 1280 и 1920 пикселей, сопоставление по 10 полноразмерных кадров из пяти серий, выбор опорного кадра и сравнение дефектов на сохранённых результатах. Общий SHA-256 по путям и содержимому 357 файлов до и после совпал. Журнал `audit.log`, локальный сценарий `audit.init.gradle` и контрольная сумма `audit-input.sha256` находятся в `artifacts/ui-perf-1213/`. Эти проверки используют ImageIO на компьютере.

Сопоставление кадров в серии и определение участка неба на одном снимке — разные задачи. В пяти архивных сериях число кадров с надёжным сопоставлением составило от 1 до 10 из 10 с учётом опорного. Проверка не требует принять каждый кадр. Порог допуска не ослабляли.

Из-за разброса результатов сопоставления дополнительно проверен сам детектор. Для каждого из 50 полноразмерных JPEG из тех же пяти серий сравнили два режима оценки фона, общий и локальный. На JVM отдельно загрузили сохранённый класс детектора из сборки от 07.12 и текущий класс, остальные зависимости и декодированные пиксели одинаковы. Во всех **100 из 100** сравнений полностью совпали список звёзд с порядком и параметрами каждой точки, фон, шум и оценка достоверности. Использованы полная маска и предел 260 звёзд. Входные JPEG не изменились. Протокол с хешами классов — `artifacts/ui-perf-1213/detector-real.log`, программа сравнения — `DetectorComparison.java` в той же папке.

На эмуляторе прошли следующие серии проверок. Они частично пересекаются и выполнялись по ходу работы, поэтому их количества не суммируются.

| Серия | Пройдено | Локальный журнал в `artifacts/ui-perf-1213/` |
| --- | ---: | --- |
| Основные экраны, длинные надписи, ориентация, шрифт и кнопки | 48 из 48 | `ui-full.log` |
| Ночная навигация и сравнение снимков при системном шрифте 200 % | 2 из 2 | `ui-200.log` |
| Хранилище, выравнивание кадров, дополнительные действия, галерея и подписи | 17 из 17 | `pre-extra.log` |
| Видео, EXIF, чтение JPEG и редактор | 5 из 5 | `layout-media.log` |
| Переключатель, гистограмма, съёмка, планировщик, альбом, поворот и справка после доработок | 37 из 37 | `polish-ui.log` |
| Итоговые проверки просмотра, карточек объектов, галереи и альбома | 17 из 17 | `card-core.log` |

Оба сценария с прежними задержками прошли по четыре раза после исправления, включая прогон с сохранением снимков. Время ожидания не увеличивали. Журналы — `card-first.log`, `card-review.log`, `card-core.log`, `card-last.log`.

## Замеры

На одном эмуляторе с двумя виртуальными ядрами последовательно запущены исходная, новая, новая, исходная сборки. Во всех четырёх запусках использован один и тот же тестовый APK. Код обработки в новой сборке совпадает с итоговым. Более поздние доработки затронули интерфейс. Каждый раз выполнены шесть повторов. Первые два отведены под прогрев, медиана рассчитана по восьми оставшимся замерам на версию. Уменьшение времени рассчитано по формуле `(до − после) / до × 100 %`. Время указано в миллисекундах.

| Операция | До | После | Сокращение времени |
| --- | ---: | ---: | ---: |
| Обнаружение 176 звёзд на изображении | 325,5 | 161,5 | 50,4 % |
| Сопоставление с каталогом без решения | 12 427,5 | 3 382,5 | 72,8 % |
| Декодирование четырёх JPEG в файловый кеш | 555 | 176 | 68,3 % |
| Сложение четырёх кадров, ручной режим Average | 1 809 | 860,5 | 52,4 % |
| Экспорт 12 кадров в MP4 при 5 кадр/с | 827,5 | 599,5 | 27,6 % |

Измеряются разные этапы. Для сложения не учитываются декодирование, выравнивание и сохранение конечного PNG. Использовано синтетическое поле 1280 × 960 с фиксированным начальным значением 381. Для видео и сложения повторялся один JPEG. У случайного поля нет соответствия в каталоге. Время поиска без решения не показывает, насколько ускорилось успешное распознавание. Во всех повторах совпали хеш списка звёзд `245253016` и CRC32 результата сложения `4025423822`. Время видеокодирования колебалось от 767 до 3080 мс в исходной версии и от 530 до 811 мс в новой после прогрева.

Методика доступна в [SessionTimelapseExporterDeviceTest](../app/src/androidTest/java/com/joe6355/astrophoto/SessionTimelapseExporterDeviceTest.kt). Для повторения на тестовом эмуляторе запустить `compareMediaStages` с аргументом инструментария `-e mediaTiming true`, предварительно применив `cmd package compile -m speed -f` к обоим пакетам. Метка Logcat — `AstroTiming`. Локальные журналы — `bench-a1-times.log`, `bench-b1-times.log`, `bench-b2-times.log`, `bench-a2-times.log` в `artifacts/ui-perf-1213/`.

Отдельный замер прокрутки на промежуточной сборке с четырьмя виртуальными ядрами через `dumpsys gfxinfo` показал медианы 40 и 38 мс до изменения, 34 и 34 мс после. Доля задержанных кадров колебалась от 1,35 до 8,72 % до изменения и от 3,95 до 4,64 % после. По этим данным нельзя утверждать, что задержки исчезли. Исходные журналы — `scroll-base-1.log`, `scroll-perf-2.log`, `scroll-perf-3.log`, `scroll-base-4.log`.

## Проверка распознавания

На 18 из 18 архивных JPEG с независимо известными центрами область неба распознана. Максимальное угловое отклонение 0,05903°. Медиана времени 948 мс, от 32 до 175 совпавших звёзд. На 8 контрольных снимках нет ложных подтверждений. Пять сложных кадров из окна дошли до сохранённого ограничения 16 секунд. Копия с поворотом 90° и удалённым фокусным расстоянием в EXIF дала 118 совпадений, проверены семь опорных звёзд. Тест сравнил хеши входных файлов до и после. Протоколы находятся в `archive2-check.log` и `archive2-results.log` в локальной папке проверки.

## Ограничения

Результаты эмулятора не позволяют предсказать скорость конкретного телефона. Не проверялись оптика, показания физических датчиков, аппаратный видеокодек, нагрев и длительные ночные серии. Если владелец вернётся к проверке на телефоне, следующий шаг — сравнить прокрутку, распознавание, сложение серии и экспорт MP4 на одинаковых исходных данных. Повторять пройденные сценарии на том же эмуляторе без изменений не требуется.

## Файлы

В локальной рабочей копии затронуты 59 файлов Kotlin, включая 11 файлов тестов. Обновлены этот отчёт и [точка продолжения](../CONTINUE_HERE_RU.md). Ниже перечислены только изменения относительно состояния папки перед этой задачей.

<details>
<summary>Открыть список файлов</summary>

| Раздел | Файлы |
| --- | --- |
| Тема, кнопки и навигация | [MainActivity.kt](../app/src/main/java/com/joe6355/astrophoto/MainActivity.kt), [AstroComponents.kt](../app/src/main/java/com/joe6355/astrophoto/ui/AstroComponents.kt), [OrbitArtwork.kt](../app/src/main/java/com/joe6355/astrophoto/ui/OrbitArtwork.kt), [Color.kt](../app/src/main/java/com/joe6355/astrophoto/ui/theme/Color.kt), [Theme.kt](../app/src/main/java/com/joe6355/astrophoto/ui/theme/Theme.kt), [HomeScreen.kt](../app/src/main/java/com/joe6355/astrophoto/HomeScreen.kt), [AppSettingsScreen.kt](../app/src/main/java/com/joe6355/astrophoto/AppSettingsScreen.kt), [CameraSettingsStore.kt](../app/src/main/java/com/joe6355/astrophoto/CameraSettingsStore.kt) |
| Съёмка и справка | [CameraScreen.kt](../app/src/main/java/com/joe6355/astrophoto/CameraScreen.kt), [CameraSettingsPanel.kt](../app/src/main/java/com/joe6355/astrophoto/CameraSettingsPanel.kt), [HistogramOverlay.kt](../app/src/main/java/com/joe6355/astrophoto/HistogramOverlay.kt), [CaptureStorageWarningDialog.kt](../app/src/main/java/com/joe6355/astrophoto/CaptureStorageWarningDialog.kt), [ExposureAssistant.kt](../app/src/main/java/com/joe6355/astrophoto/ExposureAssistant.kt), [TestShot.kt](../app/src/main/java/com/joe6355/astrophoto/TestShot.kt), [SelfCheckScreen.kt](../app/src/main/java/com/joe6355/astrophoto/SelfCheckScreen.kt), [HelpScreen.kt](../app/src/main/java/com/joe6355/astrophoto/HelpScreen.kt), [AboutScreen.kt](../app/src/main/java/com/joe6355/astrophoto/AboutScreen.kt), [PrivacyPolicyScreen.kt](../app/src/main/java/com/joe6355/astrophoto/PrivacyPolicyScreen.kt) |
| План, карта и наведение | [NightPlanner.kt](../app/src/main/java/com/joe6355/astrophoto/NightPlanner.kt), [NightPlannerScreen.kt](../app/src/main/java/com/joe6355/astrophoto/NightPlannerScreen.kt), [PlannerPlacePicker.kt](../app/src/main/java/com/joe6355/astrophoto/PlannerPlacePicker.kt), [SkyMapScreen.kt](../app/src/main/java/com/joe6355/astrophoto/SkyMapScreen.kt), [FinderPhotoTray.kt](../app/src/main/java/com/joe6355/astrophoto/FinderPhotoTray.kt) |
| Альбом, просмотр и карточки | [SessionBrowser.kt](../app/src/main/java/com/joe6355/astrophoto/SessionBrowser.kt), [SessionAlbum.kt](../app/src/main/java/com/joe6355/astrophoto/SessionAlbum.kt), [SessionFrames.kt](../app/src/main/java/com/joe6355/astrophoto/SessionFrames.kt), [SavedPhotoGallery.kt](../app/src/main/java/com/joe6355/astrophoto/SavedPhotoGallery.kt), [PhotoViewer.kt](../app/src/main/java/com/joe6355/astrophoto/PhotoViewer.kt), [PhotoAnnotationExport.kt](../app/src/main/java/com/joe6355/astrophoto/PhotoAnnotationExport.kt), [PhotoFigureJournal.kt](../app/src/main/java/com/joe6355/astrophoto/PhotoFigureJournal.kt), [PhotoObjectSheet.kt](../app/src/main/java/com/joe6355/astrophoto/PhotoObjectSheet.kt) |
| Редактор, результаты и выбор кадров | [CropEditor.kt](../app/src/main/java/com/joe6355/astrophoto/CropEditor.kt), [CroppedFramesRepository.kt](../app/src/main/java/com/joe6355/astrophoto/CroppedFramesRepository.kt), [JpegAutoSelection.kt](../app/src/main/java/com/joe6355/astrophoto/JpegAutoSelection.kt), [JpegProcessingScreen.kt](../app/src/main/java/com/joe6355/astrophoto/JpegProcessingScreen.kt), [ProcessedImageEditor.kt](../app/src/main/java/com/joe6355/astrophoto/ProcessedImageEditor.kt), [ProcessedResults.kt](../app/src/main/java/com/joe6355/astrophoto/ProcessedResults.kt), [ResultProcessingSummaryDialog.kt](../app/src/main/java/com/joe6355/astrophoto/ResultProcessingSummaryDialog.kt) |
| Декодирование, сложение и видео | [JpegOrientation.kt](../app/src/main/java/com/joe6355/astrophoto/JpegOrientation.kt), [JpegStacker.kt](../app/src/main/java/com/joe6355/astrophoto/JpegStacker.kt), [FileBackedImageReader.kt](../app/src/main/java/com/joe6355/astrophoto/processing/jpeg/v2/storage/FileBackedImageReader.kt), [FileBackedImageWriter.kt](../app/src/main/java/com/joe6355/astrophoto/processing/jpeg/v2/storage/FileBackedImageWriter.kt), [TiledManualStacking.kt](../app/src/main/java/com/joe6355/astrophoto/TiledManualStacking.kt), [SessionTimelapseExporter.kt](../app/src/main/java/com/joe6355/astrophoto/SessionTimelapseExporter.kt) |
| Поиск и сопоставление звёзд | [JpegStarDetector.kt](../app/src/main/java/com/joe6355/astrophoto/processing/jpeg/v2/analysis/JpegStarDetector.kt), [StarFrameAlignment.kt](../app/src/main/java/com/joe6355/astrophoto/StarFrameAlignment.kt), [PhotoStarMatcher.kt](../app/src/main/java/com/joe6355/astrophoto/PhotoStarMatcher.kt), [PhotoStarRecognition.kt](../app/src/main/java/com/joe6355/astrophoto/PhotoStarRecognition.kt) |
| Модульные тесты | [CameraFormatDefaultTest.kt](../app/src/test/java/com/joe6355/astrophoto/CameraFormatDefaultTest.kt), [NightPlannerTest.kt](../app/src/test/java/com/joe6355/astrophoto/NightPlannerTest.kt), [PhotoStarMatcherTest.kt](../app/src/test/java/com/joe6355/astrophoto/PhotoStarMatcherTest.kt) |
| Проверки на эмуляторе | [CameraSettingsPanelTest.kt](../app/src/androidTest/java/com/joe6355/astrophoto/CameraSettingsPanelTest.kt), [HomeScreenTest.kt](../app/src/androidTest/java/com/joe6355/astrophoto/HomeScreenTest.kt), [NightLargeFontNavigationDeviceTest.kt](../app/src/androidTest/java/com/joe6355/astrophoto/NightLargeFontNavigationDeviceTest.kt), [NightPlannerScreenTest.kt](../app/src/androidTest/java/com/joe6355/astrophoto/NightPlannerScreenTest.kt), [PhotoViewerDeviceTest.kt](../app/src/androidTest/java/com/joe6355/astrophoto/PhotoViewerDeviceTest.kt), [SessionAlbumDeviceTest.kt](../app/src/androidTest/java/com/joe6355/astrophoto/SessionAlbumDeviceTest.kt), [SessionTimelapseExporterDeviceTest.kt](../app/src/androidTest/java/com/joe6355/astrophoto/SessionTimelapseExporterDeviceTest.kt), [SupportScreensDeviceTest.kt](../app/src/androidTest/java/com/joe6355/astrophoto/SupportScreensDeviceTest.kt) |

</details>

## Установка на Redmi

После проверок на эмуляторе владелец запросил обновление телефона. В [app/build.gradle.kts](../app/build.gradle.kts) версия повышена до 0.10.24 (35). Контрольные суммы 59 проверенных файлов Kotlin остались прежними. Из-за нехватки памяти при сборке оптимизацию R8 и проверку релиза выполнили последовательно. Успешны assembleRelease и lintVitalRelease.

Локальный APK `artifacts/ui-perf-1213/phone/AstroPhoto-0.10.24.apk`, SHA-256 `3ADBE41B184828A4C9F32350B555B0034E4E5EF4AD4528BB05BB2AB49E20BF74`. Сертификат совпадает с 0.10.23. На Redmi Note 12 обновили приложение через adb install -r. Сверены установленный APK, версия и холодный запуск MainActivity. UID 10505 и inode 1468230 пользователя 0 сохранились. До и после совпали пути и SHA-256 всех 1351 файлов в Pictures/AstroPhoto. Закрытые данные побайтно не сравнивали. Производительность на телефоне не измеряли. Публикации не было.
