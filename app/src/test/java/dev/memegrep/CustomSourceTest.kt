package dev.memegrep

import java.io.*
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CustomSourceTest {
    private val repo="Example/dual-encoder"
    private val revision="2".repeat(40)
    private val digest="3".repeat(64)
    private val metadata=listOf("config.json","preprocessor_config.json","tokenizer.json")
    private val clip=JSONObject("""{"model_type":"clip","vision_config":{},"text_config":{}}""")
    private val pre=JSONObject("""{"crop_size":{"width":224,"height":224},
        "image_mean":[0.48145466,0.4578275,0.40821073],"image_std":[0.26862954,0.26130258,0.27577711]}""")

    @Test fun onlyExplicitHubIdsAndLinks() {
        for(name in listOf(repo,"https://huggingface.co/$repo/","https://hf.co/$repo/tree/main"))
            assertEquals(repo,repositoryId(name))
        for(bad in listOf("a","a/../b","a/..","https://user@huggingface.co/a/b","https://huggingface.co.example/a/b",
            "http://localhost/a/b","https://huggingface.co/a/b?token=123","a/b%2Fc","user/repo/tree/dev"))
            assertThrows(IllegalArgumentException::class.java) { repositoryId(bad) }
    }

    private fun plan(graphs:List<String>,size:Long=99L):HubPlan {
        val rows=JSONArray()
        for(name in metadata+graphs) rows.put(JSONObject().put("rfilename",name)
            .put("size",if(name.endsWith(".onnx")) size else 111L)
            .put("lfs",JSONObject().put("sha256",digest)))
        return HubPlan.plan(repo,JSONObject().put("id",repo).put("sha",revision).put("siblings",rows),
            mapOf("clip" to digest)) { url,asset->
            assertEquals("https://huggingface.co/$repo/resolve/$revision/"+asset.path,url)
            if(asset.path=="config.json") clip else pre
        }
    }

    @Test fun preferMatchedQuantizedPairAndOnlyReuseExactVision() {
        val plain=listOf("onnx/vision_model.onnx","onnx/text_model.onnx")
        val q=plain.map { it.replace(".onnx","_quantized.onnx") }
        val result=plan(plain+q+"model.py")
        assertEquals("clip",result.shared)
        assertEquals(432L,result.downloadSize)
        assertEquals(q[0],result.files.getValue("vision.onnx").path)
        assertEquals(plain[0],plan(plain+q[1]).files.getValue("vision.onnx").path)
        assertEquals("",result.layout.sharedKey(mapOf("clip" to "4".repeat(64)),digest))
        assertEquals("",result.layout.copy(side=384).sharedKey(mapOf("clip" to digest),digest))
        assertEquals("",result.layout.copy(family=Family.SIGLIP2).sharedKey(mapOf("clip" to digest),digest))
        for(graphs in listOf(listOf("model.safetensors"),listOf(q[1],plain[0]),listOf("onnx/model.onnx")))
            assertThrows(IllegalArgumentException::class.java) { plan(graphs) }
        assertThrows(IllegalArgumentException::class.java) { plan(plain,800L*1024*1024) }
        assertThrows(IllegalArgumentException::class.java) { plan(plain,700L*1024*1024) }
    }

    @Test fun siglipProfileRejectsBadSizesVocabularyAndNormalization() {
        val cfg=JSONObject("""{"model_type":"siglip","text_config":{"vocab_size":256000},"vision_config":{"image_size":384}}""")
        val processor=JSONObject("""{"size":{"width":384,"height":384},"image_mean":[0.5,0.5,0.5],"image_std":[0.5,0.5,0.5]}""")
        assertEquals(Layout(Family.SIGLIP2,384),Layout.parse(cfg,processor))
        cfg.getJSONObject("text_config").put("vocab_size",32000)
        assertThrows(IllegalArgumentException::class.java) { Layout.parse(cfg,processor) }
        cfg.getJSONObject("text_config").put("vocab_size",256000)
        processor.getJSONObject("size").put("width",224)
        assertThrows(IllegalArgumentException::class.java) { Layout.parse(cfg,processor) }
        pre.put("do_normalize",false)
        assertThrows(IllegalArgumentException::class.java) { Layout.parse(clip,pre) }
    }

    private fun zip(vararg files:String):ByteArrayInputStream {
        val out=ByteArrayOutputStream()
        ZipOutputStream(out).use { stream->
            for(name in files) {
                stream.putNextEntry(ZipEntry(name))
                val text=when(name) {
                    "config.json" -> clip.toString()
                    "preprocessor_config.json" -> pre.toString()
                    else -> "data"
                }
                stream.write(text.toByteArray())
                stream.closeEntry()
            }
        }
        return out.toByteArray().inputStream()
    }

    @Test fun zipIsBoundedAndCannotSupplyPathsOrDuplicateGraphs() {
        val dir=Files.createTempDirectory("packs").toFile()
        try {
            val valid=metadata+listOf("onnx/vision_model_quantized.onnx","onnx/text_model_quantized.onnx")
            val stage=PackageStage(dir) {}
            stage.unzip(zip(*valid.toTypedArray()))
            assertEquals(Layout(Family.CLIP,224),stage.layout())
            assertTrue(File(dir,"vision.onnx").isFile)
            for(bad in listOf("../vision.onnx","/text.onnx","onnx/../config.json","model.py","vision.onnx","text.onnx.data"))
                assertThrows(IllegalArgumentException::class.java) { PackageStage(dir) {}.unzip(zip(*(valid+bad).toTypedArray())) }
            assertThrows(IllegalArgumentException::class.java) {
                PackageStage(dir) {}.write("config.json",ByteArray(262145).inputStream())
            }
            assertThrows(IOException::class.java) {
                PackageStage(dir) {}.write("vision.onnx","no".byteInputStream(),Artifact("vision.onnx",2,digest))
            }
            assertThrows(IllegalArgumentException::class.java) {
                PackageStage(dir) {}.apply { unzip(zip(*metadata.toTypedArray())) }.layout()
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun contentIdentityIsStableAndRegistryRestoresOnlyCompleteImports() {
        val a=mapOf("vision.onnx" to digest,"text.onnx" to "5".repeat(64))
        val id=fingerprint(a)
        assertEquals(id,fingerprint(a.toList().reversed().toMap()))
        assertNotEquals(id,fingerprint(a+("text.onnx" to "6".repeat(64))))
        val root=Files.createTempDirectory("catalog").toFile()
        val dir=File(root,id).also { it.mkdir() }
        try {
            val model=CustomModel(id,repo,revision,Family.CLIP,224,512,"clip")
            File(dir,"profile.json").writeText(model.json())
            CustomCatalog.reload(root)
            assertFalse(id in visual)
            File(dir,"text.onnx").writeText("x")
            File(dir,"tokenizer.json").writeText("x")
            CustomCatalog.reload(root)
            assertEquals(model,CustomCatalog.entries[id])
            assertEquals("clip",featureKey(id))
            assertEquals(512,dims.getValue(id))
            assertTrue(id in visual)
        } finally {
            root.deleteRecursively()
            CustomCatalog.reload(root)
        }
    }
}
