package dev.memegrep

import android.content.Context
import android.net.*
import android.util.Base64
import java.net.URL
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.*
import org.json.*

class Remote(val ctx:Context) {
    private val ip=ctx.str("ip")
    private val pin=ctx.str("pin").lowercase().replace(":","")
    private val key=ctx.str("key")
    init {
        val n=ip.split('.').map { it.toIntOrNull()?:-1 }
        require(n.size==4 && n.all { it in 0..255 } && n.joinToString(".")==ip &&
            (n[0]==10 || n[0]==192 && n[1]==168 || n[0]==172 && n[1] in 16..31)) { tr(R.string.invalid_ip) }
        require(pin.matches(Regex("[0-9a-f]{64}")) && key.length>=20) { tr(R.string.invalid_pin) }
    }
    private val tls=SSLContext.getInstance("TLS").apply {
        init(null,arrayOf<TrustManager>(object:X509TrustManager {
            override fun getAcceptedIssuers()=emptyArray<X509Certificate>()
            override fun checkClientTrusted(c:Array<X509Certificate>,s:String)=throw java.security.cert.CertificateException()
            override fun checkServerTrusted(c:Array<X509Certificate>,s:String) {
                val sha=MessageDigest.getInstance("SHA-256").digest(c.first().encoded)
                if(sha.joinToString(""){"%02x".format(it)}!=pin) throw java.security.cert.CertificateException("SHA-256")
                c.first().checkValidity()
            }
        }),null)
    }
    private fun call(path:String,body:JSONObject):JSONObject {
        val cm=ctx.getSystemService(ConnectivityManager::class.java)
        val wifi=cm.activeNetwork?.takeIf { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)==true }
            ?:error(tr(R.string.no_wifi))
        val c=wifi.openConnection(URL("https://$ip:9443/$path"),java.net.Proxy.NO_PROXY) as HttpsURLConnection
        try {
            c.sslSocketFactory=tls.socketFactory
            c.hostnameVerifier=HostnameVerifier { host,_-> host==ip }
            c.requestMethod="POST"
            c.instanceFollowRedirects=false
            c.connectTimeout=3000
            c.readTimeout=120000
            c.doOutput=true
            c.setRequestProperty("Authorization","Bearer $key")
            c.setRequestProperty("Content-Type","application/json")
            val data=body.toString().toByteArray()
            require(data.size<=32*1024*1024)
            c.setFixedLengthStreamingMode(data.size)
            c.outputStream.use { it.write(data) }
            check(c.responseCode==200) { tr(R.string.http_status)+c.responseCode }
            return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } finally { c.disconnect() }
    }
    fun status():JSONObject = call("status",JSONObject())
    fun analyze(keys:List<String>,frames:List<ByteArray>):List<Map<String,Feature>> {
        val body=JSONObject().put("models",JSONArray(keys)).put("frames",
            JSONArray(frames.map { Base64.encodeToString(it,Base64.NO_WRAP) }))
        val r=call("v2",body)
        require(r.getInt("version")==2)
        val results=r.getJSONArray("results")
        require(results.length()==frames.size)
        return frames.indices.map { i ->
            val item=results.getJSONObject(i)
            keys.associateWith { k ->
                if(k in visual) {
                    val vec=item.getJSONArray(k)
                    require(vec.length()==dims[k])
                    Feature(vec=FloatArray(vec.length()) {vec.getDouble(it).toFloat()}.unit())
                } else Feature(item.getString(k).take(5000))
            }
        }
    }
}

// Enabled separately, only for a model runtime the user starts on this phone.
fun Context.localCaption(bmp:android.graphics.Bitmap):String {
    val port=str("localPort").toIntOrNull()?:8080
    val name=str("vlmName")
    require(port in 1024..65535 && name.isNotBlank()) { tr(R.string.invalid_vlm) }
    val jpeg=java.io.ByteArrayOutputStream()
    check(bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG,88,jpeg))
    val url="data:image/jpeg;base64,"+Base64.encodeToString(jpeg.toByteArray(),Base64.NO_WRAP)
    val parts=JSONArray()
        .put(JSONObject().put("type","text").put("text",tr(R.string.caption_prompt)))
        .put(JSONObject().put("type","image_url").put("image_url",JSONObject().put("url",url)))
    val msg=JSONObject().put("role","user").put("content",parts)
    val data=JSONObject().put("model",name).put("max_tokens",180).put("messages",JSONArray().put(msg)).toString().toByteArray()
    val http=URL("http://127.0.0.1:$port/v1/chat/completions").openConnection(java.net.Proxy.NO_PROXY) as java.net.HttpURLConnection
    try {
        http.instanceFollowRedirects=false
        http.doOutput=true
        http.requestMethod="POST"
        http.connectTimeout=3000
        http.readTimeout=120000
        http.setRequestProperty("Content-Type","application/json")
        http.setFixedLengthStreamingMode(data.size)
        http.outputStream.use { it.write(data) }
        check(http.responseCode==200) { "VLM HTTP "+http.responseCode }
        val result=http.inputStream.bufferedReader().use { it.readText() }
        return JSONObject(result).getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").getString("content").take(2000)
    } finally { http.disconnect() }
}
