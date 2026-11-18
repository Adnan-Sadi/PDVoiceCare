package com.example.final_project

import com.example.final_project.motion.TremorSettings
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TremorAssetTest {
    private val assets = File("src/main/assets")

    @Test
    fun exportedSettingsMatchThePhonePipeline() {
        val settings = TremorSettings.parse(
            JSONObject(File(assets, "tremor_preprocessing.json").readText()),
            JSONObject(File(assets, "phone_preprocessing_settings.json").readText())
        )
        assertEquals(513, settings.highPass.size)
        assertEquals(5, settings.featureMean.size)
        assertEquals(5, settings.featureStd.size)
    }

    @Test
    fun bundledModelHasOneFloatInputAndOneFloatScore() {
        // Read only TFLite's public FlatBuffer tensor metadata, without executing any model operators.
        val bytes = File(assets, "tremor_gru.tflite").readBytes()
        assertEquals("TFL3", String(bytes, 4, 4, Charsets.US_ASCII))
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun field(table: Int, slot: Int): Int {
            val vtable = table - buffer.getInt(table)
            val entry = vtable + 4 + slot * 2
            if (entry >= vtable + (buffer.getShort(vtable).toInt() and 65535)) return 0
            val offset = buffer.getShort(entry).toInt() and 65535
            return if (offset == 0) 0 else table + offset
        }
        fun indirect(offset: Int) = offset + buffer.getInt(offset)
        fun vector(table: Int, slot: Int) = indirect(field(table, slot))
        fun tensorName(table: Int): String {
            val string = indirect(field(table, 3))
            return String(bytes, string + 4, buffer.getInt(string), Charsets.UTF_8)
        }
        val model = buffer.getInt(0)
        val graphs = vector(model, 2)
        val graph = indirect(graphs + 4)
        val tensors = vector(graph, 0)
        fun tensor(slot: Int): Int {
            val indices = vector(graph, slot)
            assertEquals(1, buffer.getInt(indices))
            return indirect(tensors + 4 + 4 * buffer.getInt(indices + 4))
        }
        val input = tensor(1)
        val output = tensor(2)
        fun shape(tensor: Int): List<Int> {
            val values = vector(tensor, 0)
            return List(buffer.getInt(values)) { buffer.getInt(values + 4 + 4 * it) }
        }
        fun type(tensor: Int): Int {
            val value = field(tensor, 1)
            return if (value == 0) 0 else buffer.get(value).toInt()
        }
        assertEquals(listOf(1, 9, 5), shape(input))
        assertEquals(1, shape(output).fold(1) { a, b -> a * b })
        assertEquals(0, type(input)) // TensorType.FLOAT32 in the TFLite schema.
        assertEquals(0, type(output))
        println("Tremor model input: ${tensorName(input)}, output: ${tensorName(output)}")
    }
}
