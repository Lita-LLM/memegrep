package dev.memegrep

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

internal const val feedbackAddress="lita.lightweightaitools@atomicmail.io"

// No log messages, paths, search history, server preferences or media are read.
internal fun feedbackText(topic:String,body:String,version:String,runtime:String,device:String?):String =
    buildString {
        appendLine("MemeGrep $version · $runtime · $topic")
        if(device!=null) appendLine(device)
        appendLine()
        append(body.trim())
    }

@Composable
internal fun FeedbackButton() {
    var open by rememberSaveable { mutableStateOf(false) }
    OutlinedButton({open=true},Modifier.fillMaxWidth()) {Text(tr(R.string.feedback))}
    if(!open) return
    val ctx=LocalContext.current
    val topics=listOf(R.string.feedback_issue,R.string.feedback_idea,R.string.feedback_speed,R.string.feedback_search)
    var choice by rememberSaveable { mutableIntStateOf(0) }
    var message by rememberSaveable { mutableStateOf("") }
    var includeDevice by rememberSaveable { mutableStateOf(false) }
    var preview by rememberSaveable { mutableStateOf("") }
    fun toast(id:Int)=Toast.makeText(ctx,tr(id),Toast.LENGTH_SHORT).show()
    fun openDraft(intent:Intent) {
        try { ctx.startActivity(intent) }
        catch(_:ActivityNotFoundException) { toast(R.string.no_share) }
        catch(_:SecurityException) { toast(R.string.no_share) }
    }
    fun copy() {
        val data=ClipData.newPlainText("MemeGrep",preview)
        data.description.extras=PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE",true)
        }
        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(data)
        toast(R.string.copied)
    }
    fun back() { if(preview.isNotEmpty()) preview="" else open=false }
    AlertDialog(onDismissRequest=::back,
        title={Text(tr(if(preview.isEmpty()) R.string.feedback else R.string.preview))},
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                if(preview.isEmpty()) {
                    Text(tr(R.string.feedback_category))
                    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        topics.forEachIndexed { i,id -> FilterChip(choice==i,{choice=i},{Text(tr(id))}) }
                    }
                    OutlinedTextField(message,{message=it.take(2500)},Modifier.fillMaxWidth(),
                        placeholder={Text(tr(R.string.feedback_message))},minLines=4,maxLines=8,
                        supportingText={Text(message.length.toString()+" / 2500")})
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        Checkbox(includeDevice,{includeDevice=it})
                        Text(tr(R.string.feedback_system))
                    }
                } else {
                    SelectionContainer { Text(preview) }
                    val subject="MemeGrep · "+tr(topics[choice])
                    Button({
                        val draft=Uri.parse("mailto:$feedbackAddress?subject="+Uri.encode(subject)+"&body="+Uri.encode(preview))
                        openDraft(Intent(Intent.ACTION_SENDTO,draft))
                    },Modifier.fillMaxWidth()) { Text(tr(R.string.email_draft)) }
                    SelectionContainer { Text(feedbackAddress,style=MaterialTheme.typography.bodySmall) }
                    HorizontalDivider()
                    Text(tr(R.string.public_issue),style=MaterialTheme.typography.bodySmall)
                    OutlinedButton({
                        // User text must never end up in URLs, access logs or browser history.
                        copy()
                        val page=Uri.parse("https://github.com/${BuildConfig.ISSUES_REPO}/issues/new")
                        openDraft(Intent(Intent.ACTION_VIEW,page))
                    },Modifier.fillMaxWidth()) { Text(tr(R.string.github_issue)) }
                    Text("github.com/"+BuildConfig.ISSUES_REPO,style=MaterialTheme.typography.bodySmall)
                }
                Text(tr(R.string.feedback_privacy),style=MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton={
            if(preview.isEmpty()) Button({
                preview=feedbackText(tr(topics[choice]),message,BuildConfig.VERSION_NAME,BuildConfig.RUNTIME,
                    if(includeDevice) "Android API ${Build.VERSION.SDK_INT} · ${deviceName()}" else null)
            },enabled=message.isNotBlank()) { Text(tr(R.string.preview)) }
            else Button({
                val send=Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,preview)
                openDraft(Intent.createChooser(send,tr(R.string.feedback)))
            }) { Text(tr(R.string.share)) }
        },
        dismissButton={
            Row {
                TextButton(::back) { Text(tr(if(preview.isEmpty()) R.string.cancel else R.string.edit)) }
                if(preview.isNotEmpty()) TextButton(::copy) { Text(tr(R.string.copy)) }
            }
        })
}
