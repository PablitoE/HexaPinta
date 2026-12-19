package com.hexapinta.app

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.lang.reflect.Type

data class ColorSet(val name: String, val colors: List<Int>) {
    override fun toString(): String = name
}

private typealias SetList = List<ColorSet>

object ColorLibrary {
    private val gson = Gson()
    private val listType: Type = object : TypeToken<SetList>() {}.type
    private var cache: List<ColorSet> = emptyList()

    private fun file(context: Context) = File(context.filesDir, "color_sets.json")

    fun load(context: Context): List<ColorSet> {
        val f = file(context)
        if (!f.exists()) return emptyList()
        cache = gson.fromJson(f.readText(), listType) ?: emptyList()
        return cache
    }

    fun save(context: Context, sets: List<ColorSet>) {
        cache = sets
        file(context).writeText(gson.toJson(sets))
    }

    fun add(context: Context, set: ColorSet) {
        val sets = load(context).toMutableList()
        sets.add(set)
        save(context, sets)
    }

    fun remove(context: Context, index: Int) {
        val sets = load(context).toMutableList()
        if (index in sets.indices) {
            sets.removeAt(index)
            save(context, sets)
        }
    }

    fun current(context: Context): ColorSet? {
        val sets = load(context)
        return if (sets.isEmpty()) null else sets.last()
    }
}
