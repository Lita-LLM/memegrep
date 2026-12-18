package dev.memegrep

import ai.onnxruntime.*
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.channels.FileChannel

internal val ort:OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }

// Supply a single read-only graph, without a filesystem base for external weights.
// Use the same session path for validation, search, calibration and indexing.
internal fun customSession(file:File,options:OrtSession.SessionOptions):OrtSession =
    file.inputStream().channel.use { channel ->
        ort.createSession(channel.map(FileChannel.MapMode.READ_ONLY,0,channel.size()),options)
    }

internal fun Family.tokens(dir:File)=Tokens(if(this==Family.CLIP) "clip-bpe" else "siglip",dir)

internal fun OrtSession.customVector(input:OnnxTensor,family:Family,image:Boolean):FloatArray = input.use {
    val name=if(image) "pixel_values" else "input_ids"
    val output=when {
        family==Family.SIGLIP2 -> "pooler_output"
        image -> "image_embeds"
        else -> "text_embeds"
    }
    require(inputNames==setOf(name) && output in outputNames)
    run(mapOf(name to input),setOf(output)).use { result ->
        val vector=result[0] as OnnxTensor
        val shape=vector.info.shape
        require(vector.info.type==OnnxJavaType.FLOAT && shape.size==2 && shape[0]==1L && shape[1] in 64L..2048L)
        FloatArray(shape[1].toInt()).also { vector.floatBuffer.get(it) }
    }
}

internal fun OrtSession.customText(ids:LongArray,family:Family):FloatArray {
    val tensor=OnnxTensor.createTensor(ort,LongBuffer.wrap(ids),longArrayOf(1,ids.size.toLong()))
    return customVector(tensor,family,false).unit()
}

internal fun probePackage(dir:File,layout:Layout,shared:String,checkpoint:()->Unit):Int {
    fun run(name:String,body:(OrtSession)->FloatArray):Int {
        checkpoint()
        return OrtSession.SessionOptions().use { opt ->
            opt.setIntraOpNumThreads(1)
            opt.setInterOpNumThreads(1)
            opt.setCPUArenaAllocator(false)
            customSession(File(dir,"$name.onnx"),opt).use { body(it).size }
        }
    }
    val side=layout.side
    val vision=if(shared.isNotEmpty()) dims.getValue(shared) else run("vision") { model ->
        val data=FloatArray(3*side*side) { ((it*17+it/side*13)%255)/127.5f-1f }
        val input=OnnxTensor.createTensor(ort,FloatBuffer.wrap(data),longArrayOf(1,3,side.toLong(),side.toLong()))
        model.customVector(input,layout.family,true).unit()
    }
    val tokens=layout.family.tokens(dir)
    val text=run("text") { model ->
        val first=model.customText(tokens.encode("a red car"),layout.family)
        val second=model.customText(tokens.encode("a sleeping kitten"),layout.family)
        require(first.size==second.size && first.cosine(second)<.99999f)
        first
    }
    require(vision==text)
    return vision
}
