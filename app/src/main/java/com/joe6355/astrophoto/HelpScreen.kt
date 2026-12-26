package com.joe6355.astrophoto

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.joe6355.astrophoto.ui.AstroChevron
import com.joe6355.astrophoto.ui.animateSectionSize
import com.joe6355.astrophoto.ui.AstroPrimaryButton
import com.joe6355.astrophoto.ui.AstroScaffold
import com.joe6355.astrophoto.ui.AstroSpacing
import com.joe6355.astrophoto.ui.AstroTextButton
import com.joe6355.astrophoto.ui.screenEntrance

enum class HelpTopic {
    QUICK_START,
    SKY_MAP,
    PHOTO_OBJECTS,
    CAMERA_COMPATIBILITY,
    ISO,
    EXPOSURE,
    INFINITY_FOCUS,
    LIGHTS,
    DARKS,
    SERIES,
    STACKING,
    STACKING_METHODS,
    ALIGNMENT,
    PROCESSING,
    TIMELAPSE,
    SESSIONS,
    EXPORT,
    PROBLEMS
}

data class HelpSection(
    val topic: HelpTopic,
    val title: String,
    val text: String
)

val ASTROPHOTO_HELP_SECTIONS = listOf(
    HelpSection(
        HelpTopic.QUICK_START,
        "Быстрый старт",
        "Закрепите телефон на штативе, выберите Astro Mode или ручные ISO, " +
            "выдержку и фокус. Укажите количество кадров, " +
            "задержку и таймер, затем запустите серию. Результаты сохраняются " +
            "в сессии, где доступны отбор, обработка, таймлапс и экспорт.\n\n" +
            "Для звёздных треков снимите длинную серию с короткими паузами на неподвижном штативе. " +
            "В альбоме откройте «Звёздные треки». Нужны хотя бы два пригодных JPEG одного размера. " +
            "Яркие следы звёзд, фар и самолётов сохранятся вместе в отдельном PNG. " +
            "Чтобы убрать лишние следы, отметьте нужные кадры и включите «Только избранные»."
    ),
    HelpSection(
        HelpTopic.SKY_MAP,
        "Карта неба и наведение",
        "На главной откройте «План съёмки». Если нужно, выберите город. " +
            "Нажмите «Карта неба» и коснитесь подписи цели. Поворачивайте телефон по стрелке, " +
            "пока метка не совпадёт с перекрестием. Нажмите «К съёмке», чтобы открыть камеру с меткой. " +
            "Шторка «Мои кадры» показывает снимки выбранной цели. Откройте миниатюру и листайте влево или вправо. " +
            "На увеличенном фото жест двигает изображение. Нажмите «Вписать», чтобы снова листать. " +
            "Для поправки по звёздам держите телефон неподвижно и нажмите «Уточнить по кадру» в камере.\n\n" +
            "Включите «Путь цели», чтобы увидеть расчётный сдвиг к концу экспозиции или серии. " +
            "Прогноз предполагает неподвижную камеру. Погрешность датчиков и задержки записи могут изменить результат.\n\n" +
            "В «Календаре событий» выберите месяц и день. Время указано для места наблюдения. " +
            "На «Карте засветки» нажмите «Темнее рядом» и проверьте точку перед выбором для плана. " +
            "Карта показывает архивные ночные огни 2024 года."
    ),
    HelpSection(
        HelpTopic.PHOTO_OBJECTS,
        "Объекты на готовом фото",
        "В «Съёмки» нажмите «Открыть JPEG», выберите снимок и включите «Звёзды». " +
            "Чтобы проверить сразу все основные JPEG, откройте сессию и нажмите «Распознать объекты» → «Начать». " +
            "После распознавания нажмите «Слои», чтобы отдельно включить имена звёзд, линии созвездий или объекты дальнего космоса. " +
            "Коснитесь подписи звезды или ромба объекта, чтобы узнать о нём, открыть карту или найти другие свои кадры. " +
            "Для поиска по всем звёздам в старой сессии ещё раз нажмите «Распознать объекты». " +
            "Чтобы найти распознанный кадр, откройте «Съёмки → По объекту» и введите название или номер, например M38. " +
            "В «Все типы» выберите тип объекта. Включите «С кадрами», чтобы видеть цели из вашего архива. " +
            "Распознавание и поиск работают без интернета.\n\n" +
            "В «Съёмки → Коллекция» собраны распознанные звёзды и созвездия. " +
            "Положение галактик, скоплений и туманностей рассчитано по звёздам. " +
            "Откройте объект, проверьте фото и нажмите «Вижу объект · добавить»."
    ),
    HelpSection(
        HelpTopic.CAMERA_COMPATIBILITY,
        "Камера и совместимость",
        "Приложение выбирает заднюю камеру с ручным управлением и использует " +
            "диапазоны выдержки и ISO, которые сообщает Camera2. Приложение " +
            "проверяет публичные и доступные vendor-диапазоны всех задних камер " +
            "и выбирает лучший совместимый сенсор. Фактические параметры " +
            "проверяются по результату каждого обычного снимка."
    ),
    HelpSection(
        HelpTopic.ISO,
        "ISO",
        "Чем выше ISO, тем светлее кадр, но больше шума. Доступный диапазон " +
            "зависит от выбранной камеры; приложение ограничивает регулятор " +
            "фактически доступными значениями. После снимка под регулятором " +
            "показаны запрошенное и реально применённое камерой ISO."
    ),
    HelpSection(
        HelpTopic.EXPOSURE,
        "Выдержка",
        "Регулятор покрывает диапазон, заявленный выбранной камерой. Длинная " +
            "выдержка применяется к сохраняемому кадру; быстрый preview может " +
            "оставаться автоматическим. Если камера ограничивает значение, " +
            "приложение запоминает фактический предел после обычного снимка. " +
            "Значок Σ означает суммарное накопление: недоступные 30 секунд " +
            "автоматически разбиваются на несколько нативных выдержек для stacking."
    ),
    HelpSection(
        HelpTopic.INFINITY_FOCUS,
        "Фокус ∞",
        "Для звёзд обычно нужен фокус на бесконечность. Если кадр выглядит " +
            "мыльным, проверьте устойчивость штатива и переключитесь между " +
            "фокусом ∞, ручным фокусом и автофокусом. Пробный кадр показывает " +
            "FWHM звёзд: сравнивайте последовательные кадры, меньшее значение " +
            "означает более точный фокус."
    ),
    HelpSection(
        HelpTopic.LIGHTS,
        "Light Frames",
        "Light Frames — обычные кадры неба или объекта. Их складывают, чтобы " +
            "усилить полезный сигнал и сделать слабые детали заметнее."
    ),
    HelpSection(
        HelpTopic.DARKS,
        "Dark Frames",
        "Dark Frames снимаются с закрытым объективом при тех же ISO и выдержке, " +
            "что и Light Frames. Значение 0 отключает их съёмку. Доступны также " +
            "3, 5, 10 и 20 кадров."
    ),
    HelpSection(
        HelpTopic.SERIES,
        "Серии кадров",
        "Доступны серии от 1 до 500 кадров, включая 100, 150, 200, 300 и 500. " +
            "Можно задать паузу между снимками и таймер старта. Серия продолжает " +
            "работать при свёрнутом приложении, а ход и остановка доступны в " +
            "уведомлении. При критической нехватке места, заряде 5% без питания " +
            "или сильном перегреве съёмка безопасно остановится."
    ),
    HelpSection(
        HelpTopic.STACKING,
        "Stacking",
        "В сессии нажмите «Улучшить фото» → «Создать снимок». Для автоматической обработки " +
            "нужно минимум четыре подходящих кадра. Чтобы выбрать метод сложения и выравнивание, " +
            "нажмите «Ручная обработка». Обработка может продолжаться в фоне. Исходные кадры сохраняются."
    ),
    HelpSection(
        HelpTopic.STACKING_METHODS,
        "Average / Median / Sigma",
        "Average — простой и быстрый метод. Median лучше убирает случайные " +
            "артефакты. Sigma clipping отбрасывает выбросы и рассчитан на " +
            "серии из нескольких кадров."
    ),
    HelpSection(
        HelpTopic.ALIGNMENT,
        "Alignment",
        "Alignment выравнивает кадры перед stacking. Он помогает, если телефон " +
            "или изображение немного сдвинулись между снимками."
    ),
    HelpSection(
        HelpTopic.PROCESSING,
        "Отбор и обработка",
        "Перед stacking можно отметить бракованные кадры. Автоматический отбор " +
            "и выравнивание исключают неподходящие снимки; если хороших кадров " +
            "недостаточно, приложение сообщит об этом. В серии длиннее 30 снимков " +
            "для полноразмерной обработки выбираются 30 лучших кадров с сохранением " +
            "покрытия всей серии. Результаты находятся в разделе Processed выбранной сессии."
    ),
    HelpSection(
        HelpTopic.TIMELAPSE,
        "MP4-таймлапс",
        "Таймлапс создаётся из подходящих Light JPEG в порядке съёмки. Доступны " +
            "2, 5, 10, 20 и 30 кадр/с. Отмеченные как брак кадры не попадают " +
            "в видео; MP4 сохраняется в Movies/AstroPhoto."
    ),
    HelpSection(
        HelpTopic.SESSIONS,
        "Сессии",
        "Откройте миниатюру и листайте кадры свайпом. Чтобы отметить брак, открыть тёмные кадры " +
            "или запустить автоотбор, нажмите «Все» → «Отбор и обрезка». Управление сессией, " +
            "проверка и экспорт ZIP находятся в меню ⋮ на обложке."
    ),
    HelpSection(
        HelpTopic.EXPORT,
        "Экспорт на ПК",
        "Экспорт ZIP собирает исходные JPEG, Dark Frames, результаты, " +
            "метаданные и README сессии. Архив можно передать через системное " +
            "меню «Поделиться»."
    ),
    HelpSection(
        HelpTopic.PROBLEMS,
        "Частые проблемы",
        "Кадр тёмный — увеличьте ISO или выдержку; пересвечен — уменьшите их. " +
            "Смаз — проверьте штатив и фокус. Недоступны ручные значения — " +
            "откройте диагностику камеры. При нехватке места остановите серию, " +
            "экспортируйте нужные сессии и только затем удаляйте лишние данные.\n\n" +
            "Чтобы отключить анимацию экранов, панелей и фона, откройте «Настройки» → " +
            "«Интерфейс» и выключите «Плавные переходы»."
    )
)

@Composable
fun HelpScreen(
    initialTopic: HelpTopic? = null,
    onBack: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var expandedTopic by remember(initialTopic) { mutableStateOf(initialTopic) }
    val filteredSections = remember(query) {
        val normalized = query.trim()
        if (normalized.isBlank()) {
            ASTROPHOTO_HELP_SECTIONS
        } else {
            ASTROPHOTO_HELP_SECTIONS.filter {
                it.title.contains(normalized, ignoreCase = true) ||
                    it.text.contains(normalized, ignoreCase = true)
            }
        }
    }

    AstroScaffold(title = "Помощь", onBack = onBack) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            AstroSpacing.Lg,
            AstroSpacing.Md,
            AstroSpacing.Lg,
            AstroSpacing.Xxxl
        ),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Text(
                text = "Актуальная справка по съёмке и обработке в AstroPhoto",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Поиск по справке") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
            )
        }
        items(filteredSections, key = { it.topic.name }) { section ->
            val expanded = expandedTopic == section.topic
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .animateSectionSize()
                    .clickable(role = androidx.compose.ui.semantics.Role.Button) {
                        expandedTopic = if (expanded) null else section.topic
                    },
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = section.title,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        AstroChevron(Modifier.padding(start = 8.dp), angle = if (expanded) -90f else 90f)
                    }
                    if (expanded) {
                        Text(
                            text = section.text,
                            modifier = Modifier.padding(top = 10.dp),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        if (filteredSections.isEmpty()) {
            item {
                Text(
                    text = "По вашему запросу ничего не найдено.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
    }
}

@Composable
fun HelpTopicDialog(
    topic: HelpTopic,
    onOpenHelp: (HelpTopic) -> Unit,
    onDismiss: () -> Unit,
    additionalContent: (@Composable () -> Unit)? = null
) {
    val section = ASTROPHOTO_HELP_SECTIONS.first { it.topic == topic }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(section.title) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                additionalContent?.invoke()
                Text(section.text)
            }
        },
        confirmButton = {
            AstroPrimaryButton(
                onClick = {
                    onDismiss()
                    onOpenHelp(topic)
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("Открыть справку")
            }
        },
        dismissButton = {
            AstroTextButton(onClick = onDismiss) {
                Text("Закрыть")
            }
        }
    )
}

internal val ASTROPHOTO_ONBOARDING_PAGES = listOf(
    "Карта неба и готовые фото" to
        "В «План съёмки → Карта неба» выберите цель и нажмите «К съёмке».\n\n" +
        "Чтобы найти объекты на готовом фото, откройте JPEG в «Съёмки» и нажмите «Звёзды». " +
        "Распознанный кадр можно найти через «По объекту».",
    "Подготовьте камеру" to
        "Закрепите телефон на штативе. Astro Mode задаст стартовые параметры, " +
        "а ISO, выдержку и фокус можно скорректировать вручную.",
    "Настройте серию" to
        "JPEG подходит для обработки и таймлапса в приложении. " +
        "В серии доступно до 500 кадров.",
    "Настройте запуск" to
        "Выберите количество кадров, задержку между ними и таймер старта, затем " +
        "не двигайте телефон до окончания серии.",
    "Dark Frames необязательны" to
        "Для Dark Frames закройте объектив и сохраните те же ISO и выдержку. " +
        "Выберите 0, если тёмные кадры не нужны.",
    "Обработайте сессию" to
        "Отметьте брак, выполните stacking, создайте MP4 с частотой до 30 кадр/с " +
        "или экспортируйте ZIP для обработки на компьютере."
)

@Composable
fun OnboardingDialog(
    onFinished: () -> Unit
) {
    var page by remember { mutableIntStateOf(0) }
    val current = ASTROPHOTO_ONBOARDING_PAGES[page]
    AlertDialog(
        onDismissRequest = {},
        title = { Text(current.first) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).screenEntrance(page),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(current.second)
                Text(
                    text = "${page + 1} из ${ASTROPHOTO_ONBOARDING_PAGES.size}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            AstroPrimaryButton(
                onClick = {
                    if (page == ASTROPHOTO_ONBOARDING_PAGES.lastIndex) {
                        onFinished()
                    } else {
                        page++
                    }
                }
            ) {
                Text(
                    if (page == ASTROPHOTO_ONBOARDING_PAGES.lastIndex) {
                        "Готово"
                    } else {
                        "Дальше"
                    }
                )
            }
        },
        dismissButton = {
            AstroTextButton(onClick = onFinished) {
                Text("Пропустить")
            }
        }
    )
}
