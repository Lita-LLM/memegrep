package dev.memegrep

import android.app.Application
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.activity.ComponentActivity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material3.*
import androidx.compose.runtime.*
import java.util.Locale

// WorkManager and Compose share a single app locale. Hold only application resources.
class MemeGrepApp : Application() {
    @Volatile internal lateinit var strings:Resources
    override fun attachBaseContext(base:Context) {
        super.attachBaseContext(base)
        instance=this
        CustomCatalog.reload(modelDir("clip").parentFile!!)
        refreshStrings()
    }
    override fun onConfigurationChanged(newConfig:Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshStrings()
    }
    internal fun refreshStrings() {
        strings=localized().resources
        val lang=strings.configuration.locales[0].language
        if(str("displayLanguage")!=lang) {
            // Free-form status lines from a previous run were saved in the old language.
            val edit=prefs.edit().putString("displayLanguage",lang)
            if(prefs.getString("displayLanguage","ru")!=lang)
                edit.remove("meter").remove("status").remove("route")
            edit.apply()
        }
    }
    companion object {
        internal lateinit var instance:MemeGrepApp
            private set
    }
}

internal fun Context.localized():Context {
    if(Build.VERSION.SDK_INT>=33) return this
    val tag=str("language")
    if(tag.isBlank()) return this
    return createConfigurationContext(Configuration(resources.configuration).apply {
        setLocale(Locale.forLanguageTag(tag))
    })
}

internal fun tr(@StringRes id:Int,vararg args:Any?):String {
    val resources=MemeGrepApp.instance.strings
    return if(args.isEmpty()) resources.getString(id) else resources.getString(id,*args)
}

internal val tabNames get()=listOf(tr(R.string.search),tr(R.string.index),tr(R.string.pulse),tr(R.string.models),tr(R.string.control))

// Keep the original values as database keys for all versions of query history.
internal val searchModes=listOf("Всё","Текст","Смысл","Точно")
internal fun modeLabel(key:String)=when(key) {
    "Всё" -> tr(R.string.filter_all)
    "Текст" -> tr(R.string.filter_text)
    "Смысл" -> tr(R.string.filter_semantic)
    "Точно" -> tr(R.string.filter_exact)
    "name" -> tr(R.string.filename)
    "mobile" -> "MobileCLIP2 S0"
    else -> titles[key] ?: if(key.startsWith("hf_")) tr(R.string.custom_model) else key
}

@Composable
internal fun ComponentActivity.LanguageButton() {
    var open by remember { mutableStateOf(false) }
    val manager=if(Build.VERSION.SDK_INT>=33) getSystemService(LocaleManager::class.java) else null
    val selected=if(Build.VERSION.SDK_INT>=33) manager!!.applicationLocales.toLanguageTags() else str("language")
    IconButton({ open=true }) { Icon(Icons.Rounded.Language,tr(R.string.language)) }
    if(open) AlertDialog(onDismissRequest={open=false},title={ Text(tr(R.string.language)) },
        text={
            androidx.compose.foundation.layout.Column(Modifier.verticalScroll(rememberScrollState())) {
                for((tag,label) in mapOf("" to tr(R.string.system_language),"ru" to "Русский","en" to "English",
                    "es" to "Español","pt-BR" to "Português (Brasil)","de" to "Deutsch","fr" to "Français",
                    "zh-Hans" to "简体中文","ja" to "日本語","ko" to "한국어")) {
                    TextButton({
                        open=false
                        if(tag!=selected) {
                            if(Build.VERSION.SDK_INT>=33) manager!!.applicationLocales=LocaleList.forLanguageTags(tag)
                            else {
                                prefs.edit().putString("language",tag).apply()
                                MemeGrepApp.instance.refreshStrings()
                                recreate()
                            }
                        }
                    }) { Text((if(tag==selected) "✓  " else "")+label) }
                }
            }
        },confirmButton={ TextButton({open=false}) {Text(tr(R.string.close))} })
}
