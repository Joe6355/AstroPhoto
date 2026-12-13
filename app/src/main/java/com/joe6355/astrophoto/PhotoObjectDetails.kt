package com.joe6355.astrophoto

import java.io.DataInputStream
import java.io.InputStream
import java.text.NumberFormat
import java.util.Locale

internal val PhotoMarker.title get() = if (this is PhotoSkyObject) target.label else name

internal fun PhotoStarLabel.observingHint(): String? = when (name) {
    "Мицар" -> "Средняя звезда ручки Большого Ковша. Совсем рядом можно различить более слабый Алькор."
    "Алькаид" -> "Отмечает конец ручки Большого Ковша. Следующая звезда на изгибе ручки — Мицар."
    "Алиот" -> "Первая звезда ручки Большого Ковша, если идти от чаши к Мицару."
    "Мегрец" -> "В этой точке ручка Большого Ковша соединяется с чашей."
    "Фекда" -> "Вместе с Мераком образует дно чаши Большого Ковша."
    "Мерак", "Дубхе" -> "Продолжите линию от Мерака через Дубхе за край чаши Большого Ковша, чтобы найти Полярную звезду."
    else -> null
}

internal data class PhotoObjectDetails(
    val kind: String,
    val constellation: String,
    val lightYears: Double?,
    val magnitude: String,
    val description: String
) {
    val distanceText: String get() = when {
        lightYears == null -> "Нет оценки"
        lightYears >= 1_000_000 -> "≈ ${number(lightYears / 1_000_000, 1)} млн св. лет"
        else -> "≈ ${number(lightYears, if (lightYears < 10) 1 else 0)} св. лет"
    }
}

private fun number(value: Double, digits: Int) = NumberFormat.getNumberInstance(Locale.forLanguageTag("ru")).apply {
    maximumFractionDigits = digits
}.format(value)

private val constellations = mapOf(
    "And" to "Андромеда", "Ant" to "Насос", "Aps" to "Райская Птица", "Aql" to "Орёл",
    "Aqr" to "Водолей", "Ara" to "Жертвенник", "Ari" to "Овен", "Aur" to "Возничий",
    "Boo" to "Волопас", "CMa" to "Большой Пёс", "CMi" to "Малый Пёс", "CVn" to "Гончие Псы",
    "Cae" to "Резец", "Cam" to "Жираф", "Cap" to "Козерог", "Car" to "Киль",
    "Cas" to "Кассиопея", "Cen" to "Центавр", "Cep" to "Цефей", "Cet" to "Кит",
    "Cha" to "Хамелеон", "Cir" to "Циркуль", "Cnc" to "Рак", "Col" to "Голубь",
    "Com" to "Волосы Вероники", "CrA" to "Южная Корона", "CrB" to "Северная Корона", "Crt" to "Чаша",
    "Cru" to "Южный Крест", "Crv" to "Ворон", "Cyg" to "Лебедь", "Del" to "Дельфин",
    "Dor" to "Золотая Рыба", "Dra" to "Дракон", "Equ" to "Малый Конь", "Eri" to "Эридан",
    "For" to "Печь", "Gem" to "Близнецы", "Gru" to "Журавль", "Her" to "Геркулес",
    "Hor" to "Часы", "Hya" to "Гидра", "Hyi" to "Южная Гидра", "Ind" to "Индеец",
    "LMi" to "Малый Лев", "Lac" to "Ящерица", "Leo" to "Лев", "Lep" to "Заяц",
    "Lib" to "Весы", "Lup" to "Волк", "Lyn" to "Рысь", "Lyr" to "Лира",
    "Men" to "Столовая Гора", "Mic" to "Микроскоп", "Mon" to "Единорог", "Mus" to "Муха",
    "Nor" to "Наугольник", "Oct" to "Октант", "Oph" to "Змееносец", "Ori" to "Орион",
    "Pav" to "Павлин", "Peg" to "Пегас", "Per" to "Персей", "Phe" to "Феникс",
    "Pic" to "Живописец", "PsA" to "Южная Рыба", "Psc" to "Рыбы", "Pup" to "Корма",
    "Pyx" to "Компас", "Ret" to "Сетка", "Scl" to "Скульптор", "Sco" to "Скорпион",
    "Sct" to "Щит", "Ser" to "Змея", "Sex" to "Секстант", "Sge" to "Стрела",
    "Sgr" to "Стрелец", "Tau" to "Телец", "Tel" to "Телескоп", "TrA" to "Южный Треугольник",
    "Tri" to "Треугольник", "Tuc" to "Тукан", "UMa" to "Большая Медведица", "UMi" to "Малая Медведица",
    "Vel" to "Паруса", "Vir" to "Дева", "Vol" to "Летучая Рыба", "Vul" to "Лисичка"
)

internal const val STAR_DETAILS_ASSET = "photo-star-details.bin"

// The coordinate file, names and this small side table share one immutable HYG 4.1 ordering.
internal fun readStarDetails(input: InputStream, index: Int): PhotoObjectDetails =
    DataInputStream(input).use { data ->
        require(data.readInt() == 0x48594734 && index in 0 until data.readInt())
        require(data.skipBytes(index * 10) == index * 10)
        val pc = data.readFloat().toDouble()
        val magnitude = data.readShort() / 100.0
        val code = String(ByteArray(3).also { data.readFully(it) }, Charsets.US_ASCII)
        val spectrum = data.readUnsignedByte().toChar()
        val color = when (spectrum) {
            'O' -> "голубой"
            'B' -> "бело-голубой"
            'A' -> "белый"
            'F' -> "жёлто-белый"
            'G' -> "жёлтый"
            'K' -> "оранжевый"
            'M' -> "красный"
            else -> null
        }
        val description = if (color != null) "Спектральный класс $spectrum · $color цвет"
            else "Положение звезды на снимке совпало с её координатами в каталоге HYG."
        PhotoObjectDetails("Звезда", constellations.getValue(code), pc.takeIf { it > 0 }?.times(3.262),
            number(magnitude, 2), description)
    }

// Approximate integrated visual magnitudes and distances. Sources in sky-catalogue-credits.txt.
internal val deepSkyDetails by lazy {
    buildMap {
        fun add(target: PlannerTarget, con: String, ly: Int, mag: String, description: String) {
            val kind = when (checkNotNull(target.deepSkyKind)) {
                DeepSkyKind.CLUSTER -> "Скопление"
                DeepSkyKind.GALAXY -> "Галактика"
                DeepSkyKind.NEBULA -> "Туманность"
            }
            put(target, PhotoObjectDetails(kind, constellations.getValue(con), ly.toDouble(), mag, description))
        }
        add(PlannerTarget.ANDROMEDA, "And", 2500000, "3,4", "Спиральная галактика M31. Её диск на небе простирается примерно на 3°.")
        add(PlannerTarget.M33, "Tri", 2700000, "5,8", "Спиральная галактика с диском шириной больше градуса.")
        add(PlannerTarget.M81, "UMa", 12000000, "6,9", "Спиральная галактика. В широком поле рядом с ней можно найти M82.")
        add(PlannerTarget.M82, "UMa", 12000000, "8,4", "В центре этой вытянутой галактики активно рождаются звёзды. Рядом на небе находится M81.")
        add(PlannerTarget.ORION, "Ori", 1300, "4", "Светящееся облако газа M42 в Мече Ориона, под тремя звёздами Пояса.")
        add(PlannerTarget.M8, "Sgr", 4340, "5,8", "Протяжённое облако газа со звёздным скоплением. Рядом на небе находится M20.")
        add(PlannerTarget.M17, "Sgr", 5460, "7", "Диффузная туманность в Стрельце. Её также называют Лебедем.")
        add(PlannerTarget.M20, "Sgr", 4080, "6,3", "Тёмные полосы пыли делят светлую часть туманности на три участка.")
        add(PlannerTarget.M27, "Vul", 1270, "7,4", "Планетарная туманность. Яркая часть газовой оболочки напоминает гантель.")
        add(PlannerTarget.M57, "Lyr", 2550, "8,8", "Компактная планетарная туманность. Видимый размер кольца — около 1,5 угловой минуты.")
        add(PlannerTarget.PLEIADES, "Tau", 440, "1,2", "Рассеянное скопление M45. Самые яркие звёзды образуют маленький ковш.")
        add(PlannerTarget.HYADES, "Tau", 153, "0,5", "Близкое рассеянное скопление. Его яркие звёзды образуют букву V.")
        add(PlannerTarget.BEEHIVE, "Cnc", 598, "3,1", "Рассеянное скопление M44. На небе занимает около 1,6°.")
        add(PlannerTarget.DOUBLE_CLUSTER, "Per", 7500, "5,3 / 6,1", "Два рассеянных скопления рядом на небе. Яркость указана отдельно для NGC 869 и NGC 884.")
        add(PlannerTarget.ALPHA_PERSEI_CLUSTER, "Per", 570, "1,2", "Рассеянное скопление вокруг Мирфака. Занимает на небе около 6°.")
        add(PlannerTarget.COMA_CLUSTER, "Com", 280, "1,8", "Близкое рассеянное скопление Мелотт 111. Занимает на небе около 7,5°.")
        add(PlannerTarget.PTOLEMY_CLUSTER, "Sco", 900, "3,3", "Рассеянное скопление M7. Его видимая ширина — около 1,3°.")
        add(PlannerTarget.M35, "Gem", 2730, "5,1", "Рассеянное скопление шириной около 28 угловых минут.")
        add(PlannerTarget.M36, "Aur", 3670, "6", "Самое компактное из трёх рассеянных скоплений M36, M37 и M38 в Возничем.")
        add(PlannerTarget.M37, "Aur", 4570, "5,6", "Самое яркое из трёх рассеянных скоплений M36, M37 и M38 в Возничем.")
        add(PlannerTarget.M38, "Aur", 3540, "6,4", "Рассеянное скопление в 10° к югу от Капеллы. Рядом на небе находятся M36 и M37.")
        add(PlannerTarget.M41, "CMa", 2330, "4,5", "Рассеянное скопление. Его видимая ширина — около 38 угловых минут.")
        add(PlannerTarget.M2, "Aqr", 38100, "6,2", "Шаровое скопление. Его видимая ширина — около 16 угловых минут.")
        add(PlannerTarget.M3, "CVn", 33200, "6,4", "Шаровое скопление. Его видимая ширина — около 18 угловых минут.")
        add(PlannerTarget.M5, "Ser", 24400, "6", "Шаровое скопление. Его видимая ширина — около 23 угловых минут.")
        add(PlannerTarget.M13, "Her", 24200, "5,8", "Шаровое скопление в Геркулесе. На небе занимает около 20 угловых минут.")
        add(PlannerTarget.M15, "Peg", 34900, "6,3", "Шаровое скопление. Его видимая ширина — около 18 угловых минут.")
        add(PlannerTarget.M92, "Her", 27700, "6,5", "Шаровое скопление в Геркулесе. Рядом на небе можно найти M13.")
    }
}
