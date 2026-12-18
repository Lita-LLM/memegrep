package dev.memegrep

/** Only the pinned PP-OCRv5 YAML subset, with CTC blank first and space last. */
internal fun alphabetFrom(yaml:String):List<String> {
    val rows=yaml.substringAfter("character_dict:\n","").lineSequence().takeWhile { it.startsWith("  - ") }
    val letters=rows.map { it.drop(4).removeSurrounding("'").replace("''","'") }.toList()
    require(letters.isNotEmpty() && letters.none { it.isEmpty() })
    return listOf("")+letters+" "
}

// The Arabic recognizer emits the visual order. Keep Latin words and numbers intact.
private val runs=Regex("""[a-zA-Z0-9٠-٩۰-۹]+(?:[.,:/-][a-zA-Z0-9٠-٩۰-۹]+)*|.""")
internal fun logicalText(key:String,text:String):String {
    if(key!="arabic" || text.none { it in '\u0600'..'\u06ff' && it.isLetter() }) return text
    return runs.findAll(text).map { it.value }.toList().asReversed().joinToString("")
}

internal fun decodeLine(k:String,data:FloatArray,chars:List<String>,threshold:Float=.46f):String {
    require(chars.size>2 && data.isNotEmpty() && data.size%chars.size==0)
    var last=0
    val text=StringBuilder()
    var total=0f
    var count=0
    for(i in data.indices step chars.size) {
        var best=0
        for(j in 1 until chars.size) if(data[i+j]>data[i+best]) best=j
        if(best!=0 && best!=last) {
            total+=data[i+best]
            count++
            text.append(chars[best])
        }
        last=best
    }
    return if(total>threshold*count) logicalText(k,text.toString().trim()) else ""
}
