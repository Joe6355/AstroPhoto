# AstroPhoto 0.10.3 — метка в камере и новые цели

## Как проверить

Откройте **План съёмки**, нажмите на цель над горизонтом и выберите **К съёмке**. На экране «Съёмка» появятся название цели, направление и метка поверх задней камеры. Поверните телефон, чтобы совместить кольцо с перекрестием. Крестик вверху убирает метку, а кнопка «Назад» возвращает к списку целей. Время и место по-прежнему берутся с телефона. Другой город или свои координаты можно задать через **Сменить место**.

## Каталог

- Луна, Юпитер, Венера, Марс и Сатурн. Для Луны прогноз показывает время над горизонтом, для планет — интервалы над горизонтом при Солнце под горизонтом.
- Пояс Ориона, Большой Ковш, Кассиопея, Полярная звезда и Летний треугольник.
- Плеяды, туманность Ориона, галактика Андромеды, Двойное скопление Персея, Гиады и скопление Ясли. Для этих целей и звёздных фигур прогноз по-прежнему показывает безлунные окна.

В списке сначала идут цели над горизонтом. Остальные можно раскрыть, чтобы посмотреть их прогноз. Для звёздных фигур прицел указывает на опорную звезду или центр группы. Положение Луны и планет рассчитывается для выбранного места и времени через существующую библиотеку Astronomy Engine. [Документация Astronomy Engine](https://github.com/cosinekitty/astronomy/tree/master/source/kotlin) · [Летний треугольник в справочнике NASA](https://science.nasa.gov/solar-system/skywatching/what-are-asterisms/).

Положения скоплений и звёзд брались из каталогов ICRS/J2000. Точка между NGC 869 и NGC 884 и центр Летнего треугольника вычислены как направление суммы единичных векторов. Пояс Ориона привязан к Альнилам, Большой Ковш к Мегрецу, Кассиопея к гамме Кассиопеи. [SIMBAD для Яслей](https://simbad.u-strasbg.fr/simbad/sim-basic?Ident=m44) · [SIMBAD для Гиад](https://simbad.harvard.edu/simbad/sim-id?Ident=NAME+Hyades) · [SIMBAD для двойного скопления](https://simbad.idia.ac.za/simbad/sim-ref?bibcode=2007MNRAS.375...29A&simbo=on) · [Bright Star Catalogue](https://cdsarc.cds.unistra.fr/viz-bin/cat/V/50).

## Изменённые файлы

- Выбор и расчёт целей. [NightPlanner.kt](../app/src/main/java/com/joe6355/astrophoto/NightPlanner.kt) · [NightPlannerScreen.kt](../app/src/main/java/com/joe6355/astrophoto/NightPlannerScreen.kt).
- Передача места и цели при переходе. [MainActivity.kt](../app/src/main/java/com/joe6355/astrophoto/MainActivity.kt) · [AppNavigationController.kt](../app/src/main/java/com/joe6355/astrophoto/AppNavigationController.kt).
- Отметка в видоискателе и Camera2. [SkyFinder.kt](../app/src/main/java/com/joe6355/astrophoto/SkyFinder.kt) · [SkyFinderScreen.kt](../app/src/main/java/com/joe6355/astrophoto/SkyFinderScreen.kt) · [CameraPreviewView.kt](../app/src/main/java/com/joe6355/astrophoto/CameraPreviewView.kt) · [CameraScreen.kt](../app/src/main/java/com/joe6355/astrophoto/CameraScreen.kt).
- Версия и регрессии. [build.gradle.kts](../app/build.gradle.kts) · [NightPlannerTest.kt](../app/src/test/java/com/joe6355/astrophoto/NightPlannerTest.kt) · [NightPlannerScreenTest.kt](../app/src/androidTest/java/com/joe6355/astrophoto/NightPlannerScreenTest.kt) · [AppNavigationControllerTest.kt](../app/src/test/java/com/joe6355/astrophoto/AppNavigationControllerTest.kt).

## Подписанный APK и Redmi Note 12

| Поле | Значение |
| --- | --- |
| Версия и пакет | 0.10.3 (14), `com.joe6355.astrophoto` |
| Исходники | `c0e1c2fde906198cde6008caac52a65fdc45d798` |
| APK на ПК | `artifacts/pc-signed-release-20261205_210025/AstroPhoto-0.10.3.apk` |
| SHA-256 APK | `bf35c86e1ffb7b692906300e03a78ee1dd92f27d6b0ae578b1f3b08f12a5a4cc` |
| SHA-256 сертификата | `79e37ad16c7cceaf6bae398d926e548e3f64ea0a6e248975cceb2a6e3d374f93` |

Подписанная сборка установлена поверх 0.10.2 в основной профиль Redmi Note 12 с Android 13. SHA установленного APK совпал с кандидатом. Прежняя подпись подтверждена. Сверены UID, профили и номера каталогов приложения, соседние пакеты и SHA-256 всех 1374 общих файлов. Закрытые данные релизного пакета недоступны для побайтовой сверки. Свидетельства в `artifacts/guide-in-camera-2026-12-05/redmi-upgrade.json`.

На Redmi Полярная звезда открылась в видоискателе. После **К съёмке** в «Съёмке» была видна та же цель с подсказкой «Правее», а Android показывал AstroPhoto активным клиентом камеры. Крестик убрал метку, кнопка «Назад» вернула к списку и освободила камеру. Все 1374 общих файла по-прежнему совпали. Съёмка на Redmi для проверки не запускалась. [Результат проверки](../CONTINUE_HERE_RU.md#где-мы-остановились).

## Сборка и тесты

На исходниках `c0e1c2f` собраны Debug, Release и APK инструментальных тестов. Прошли 68 связанных JVM-тестов и семь инструментальных тестов на Android 14. Оба lint завершились без ошибок, по 20 предупреждений. Для Луны и четырёх планет азимут и высота сверены с JPL Horizons на одном контрольном моменте. [JPL Horizons](https://ssd.jpl.nasa.gov/horizons/manual.html).

На отдельном Android 14 AVD в авиарежиме Полярная звезда осталась в прицеле после **К съёмке**. При изменении наклона виртуальных датчиков показались стрелка и текст «Выше». Сделан один JPEG виртуальной сцены, в файле видна только сцена. Скриншоты `capture-centred.png` и `capture-arrow.png`, JPEG, сводка JVM, lint и UI находятся в `artifacts/guide-in-camera-2026-12-05/`.

Осталась полевая проверка точности метки по видимому объекту. Прицел определяет направление по датчикам телефона и зависит от состояния компаса. Прогноз учитывает положение небесных тел, облачность и засветка оцениваются на месте.
