package dev.memegrep

import java.text.Normalizer
import kotlin.math.*

/** Treat OCR spelling errors separately from visual relevance. */
object Words {
    private val token = Regex("[\\p{L}\\p{M}\\p{N}]+")
    private val mixed = "acekopxymt0".zip("асекорхумто").toMap()
    private val endings = listOf("иями","ями","ами","ого","ему","ыми","ими","ать","ять","ить","ешь","ете","ется","ют","ут","ет","ая","ые","ый","ой","ий","ое","ую","их","ых","ов","ам","ом","ах","ях","ев","ей","у","о","а","ы","е","и","я","ю")
    fun tokens(raw:String):List<String> = token.findAll(Normalizer.normalize(raw, Normalizer.Form.NFKC)
        .lowercase().replace('ё','е')).map { m ->
        if (m.value.any { it in 'а'..'я' }) m.value.map { mixed[it] ?: it }.joinToString("") else m.value
    }.filter { it.length <= 80 }.toList()
    fun stem(word:String):String {
        if(compact(word)) return word
        val suffix = if (word.first() in 'а'..'я') endings else listOf("ing","ed","es","s")
        val cut = suffix.firstOrNull { word.length >= it.length+3 && word.endsWith(it) }
        return if (cut == null) word else word.dropLast(cut.length)
    }
    // Include stems and overlapping trigrams as separate FTS terms, retaining the raw text for display.
    fun grams(w:String) = if (w.length>=4) w.windowed(3).distinct().map { "g$it" } else emptyList()
    // Unicode61 treats a whole line in these scripts as a single word. Use
    // indexed pairs to find candidates, then verify the original substring.
    fun compact(w:String)=w.any { it in '\u3040'..'\u30ff' || it in '\u3400'..'\u9fff' ||
        it in '\uac00'..'\ud7a3' || it in '\u0e00'..'\u0e7f' }
    private fun unit(s:String)="u"+s.map { it.code.toString(16) }.joinToString("x")
    fun lookup(w:String)=unit(w.take(2))
    private fun units(w:String)=if(compact(w)) w.indices.flatMap { i ->
        listOf(unit(w.substring(i,i+1)),unit(w.substring(i,min(i+2,w.length))))
    } else emptyList()
    fun fields(words:List<String>) = listOf(words.joinToString(" "),words.map(::stem).joinToString(" "),
        words.flatMap { grams(it)+units(it) }.distinct().joinToString(" "))

    private fun near(a:String,b:String):Boolean {
        val limit = if (a.length>=8) 2 else 1
        if (a.length < 4 || abs(a.length-b.length)>limit) return false
        var older=IntArray(b.length+1)
        var row=IntArray(b.length+1){it}
        var next=IntArray(b.length+1)
        for (i in a.indices) {
            next[0]=i+1
            for (j in b.indices) {
                next[j+1]=minOf(next[j]+1,row[j+1]+1,row[j]+if(a[i]==b[j]) 0 else 1)
                if (i>0 && j>0 && a[i]==b[j-1] && a[i-1]==b[j])
                    next[j+1]=min(next[j+1],older[j-1]+1)
            }
            if (next.minOrNull()!!>limit) return false
            val tmp=older
            older=row
            row=next
            next=tmp
        }
        return row.last()<=limit
    }
    fun score(query:List<String>,words:List<String>,fuzzy:Boolean=true):Double {
        if(words.isEmpty() || query.isEmpty()) return 0.0
        val set=words.toHashSet()
        val stems=if(fuzzy) words.map(::stem).toSet() else emptySet()
        val terms=query.distinct()
        // OCR often inserts a space in a single large word.
        val joined=if(fuzzy) words.zipWithNext { a,b->a+b }.toHashSet() else emptySet()
        val hits=terms.map { w ->
            when {
                w in set -> 1.0
                compact(w) && words.any { w in it } -> .98
                !fuzzy -> 0.0
                w.length>=4 && w in joined -> .93
                stem(w) in stems -> .86
                w.length>=4 && words.any { it.startsWith(w) } -> .78
                words.any { near(w,it) } -> .67
                else -> 0.0
            }
        }
        val coverage=hits.count { it>0 }.toDouble()/terms.size
        if(coverage==0.0 || (!fuzzy && coverage<1)) return 0.0
        val phrase=words.windowed(query.size).any { it==query }
        return hits.average()*coverage + (if(phrase) .35 else 0.0)
    }
}

data class Ranking(val model:String,val weight:Double,val ids:List<Long>)
data class Hit(val id:Long,val score:Double,val evidence:List<String>)

/** Each list is local to one encoder. Give each media item at most one vote per list. */
fun fuse(lists:List<Ranking>,limit:Int=250):List<Hit> {
    val scores=mutableMapOf<Long,Double>()
    val sources=mutableMapOf<Long,MutableList<String>>()
    for (list in lists.filter { it.weight>0 }) {
        list.ids.distinct().forEachIndexed { i,id ->
            scores[id]=(scores[id]?:0.0)+list.weight/(30+i)
            sources.getOrPut(id) { mutableListOf() }.add(list.model)
        }
    }
    return scores.entries.sortedByDescending { it.value }.take(limit)
        .map { Hit(it.key,it.value,sources.getValue(it.key)) }
}

fun FloatArray.unit():FloatArray {
    val norm=sqrt(fold(0f){v,x -> v+x*x})
    require(norm.isFinite() && norm>0)
    for(i in indices) this[i]/=norm
    return this
}
fun FloatArray.cosine(other:FloatArray):Float {
    require(size==other.size)
    var total=0f
    for(i in indices) total+=this[i]*other[i]
    return total
}

// Small offline object vocabulary for English-first encoders. Never replace the OCR query.
object Prompts {
    private val tags = """
        cat кот кошка котик котенок коты кота котэ
        dog пес собака песик собаки щенок
        wolf волк волки
        fox лиса лис
        bear медведь мишка
        rabbit заяц кролик
        rat крыса
        mouse мышь мышка
        squirrel белка
        hedgehog еж ежик
        lion лев льва львица
        tiger тигр
        leopard леопард
        monkey обезьяна мартышка
        gorilla горилла
        horse лошадь конь пони
        donkey осел
        cow корова бык
        goat козел коза
        sheep овца баран
        pig свинья свин хряк поросенок
        elephant слон
        giraffe жираф
        raccoon енот
        capybara капибара
        penguin пингвин
        owl сова
        bird птица птичка
        duck утка
        goose гусь
        chicken курица петух цыпленок
        pigeon голубь
        parrot попугай
        crow ворона ворон
        shark акула
        fish рыба рыбка
        crab краб
        frog лягушка жаба пепе
        turtle черепаха
        crocodile крокодил
        snake змея
        snail улитка
        spider паук
        bee пчела пчелка пчелы
        wasp оса
        bumblebee шмель
        ant муравей
        butterfly бабочка
        fly муха
        dragon дракон
        dinosaur динозавр
        man человек мужчина мужик парень
        woman женщина девушка
        boy мальчик пацан
        girl девочка
        baby малыш ребенок младенец
        grandmother бабка бабушка
        grandfather дед дедушка
        people люди толпа
        clown клоун
        robot робот
        alien инопланетянин
        skeleton скелет
        skull череп
        soldier солдат
        doctor врач доктор
        police полиция полицейский
        face лицо рожа морда
        head голова
        eyes глаза глаз
        mouth рот пасть
        hand рука руки
        legs ноги
        wings крылья
        beard борода
        glasses очки очках
        hat шляпа шапка
        mask маска
        suit костюм
        angry злой злая злится
        smiling улыбка улыбается
        laughing смех смеется ржет
        crying плачет слезы
        screaming кричит орет вопит крик
        sad грустный грусть грустит
        shocked удивленный шок
        tired устал усталый
        sleeping спит сон
        dancing танцует танец
        running бежит
        flying летит летающий
        eating ест
        sitting сидит
        standing стоит
        lying лежит
        car машина автомобиль тачка
        train поезд
        plane самолет
        tank танк
        bicycle велосипед
        bus автобус
        boat лодка корабль
        computer компьютер комп пк
        laptop ноутбук
        phone телефон смартфон
        screen экран монитор
        keyboard клавиатура
        headphones наушники
        money деньги
        fire огонь пламя горит пожар
        explosion взрыв
        snow снег зима
        rain дождь
        water вода
        sea море океан
        sky небо
        sun солнце
        moon луна
        stars звезды
        space космос
        forest лес
        grass трава
        tree дерево
        flower цветок цветы
        mountains горы
        city город
        house дом
        room комната
        office офис
        kitchen кухня
        bed кровать
        sofa диван
        chair стул кресло
        table стол
        door дверь
        window окно
        street улица дорога
        cup чашка кружка
        coffee кофе
        tea чай
        beer пиво
        food еда
        bread хлеб
        banana банан
        pizza пицца
        book книга
        flag флаг
        heart сердце
        red красный красная
        blue синий синяя голубой
        green зеленый зеленая
        orange оранжевый
        white белый белая
        black черный черная
        yellow желтый желтая
        pink розовый
        purple фиолетовый
        dark темный
        anime аниме
        cartoon мультфильм мультик
        screenshot скрин скриншот
        chat чат переписка
        drawing рисунок
        blurry размытый шакал шакальный
    """.trimIndent().lines().flatMap { line ->
        val parts=line.split(" ")
        parts.drop(1).map { it to parts.first() }
    }.toMap()
    private val stems=tags.entries.associate { Words.stem(it.key) to it.value }
    private val english=Regex("[a-z]+")
    fun hints(query:String):List<String> {
        val words=Words.tokens(query)
        if(words.none { w->w.any { it in 'а'..'я' } }) return emptyList()
        val terms=words.mapNotNull { w->
            tags[w] ?: stems[Words.stem(w)] ?: w.takeIf { english.matches(it) }
        }.distinct().take(6)
        if(terms.isEmpty() || terms.size*3<words.size) return emptyList()
        return listOf(terms,terms.take(2)).distinct().map { it.joinToString(" ") }
    }
    fun variants(key:String,query:String,expand:Boolean):List<Pair<String,Float>> {
        val hints=if(expand) hints(query) else emptyList()
        if(hints.isEmpty()) return listOf(query to 1f)
        val original=if(key=="mobile") .1f else .6f
        return listOf(query to original)+hints.map { it to (1f-original)/hints.size }
    }
}
