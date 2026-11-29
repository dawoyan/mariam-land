package com.dawoyan.roomik.game

import android.content.SharedPreferences
import com.dawoyan.roomik.core.Mind

/** The resident's mind kept in the companion preferences, shared by the 3D view (which lives it) and the panel. */
object MindStore {
    fun load(prefs: SharedPreferences, now: Long = System.currentTimeMillis()): Mind {
        val mind = Mind.parse(prefs.getString("mind", null)) ?: return Mind.born((prefs.getString("name", "") ?: "").hashCode().toLong() xor now, now).also { save(prefs, it) }
        // older versions let her needs run out while the game was closed: give her a fresh start once
        if (prefs.getInt("mind_v", 1) < 2) {
            val fresh = mind.copy(needs = mind.needs.mapValues { (_, v) -> maxOf(v, 70.0) }, updatedAt = now)
            prefs.edit().putInt("mind_v", 2).apply(); save(prefs, fresh); return fresh
        }
        return mind
    }

    fun save(prefs: SharedPreferences, mind: Mind) {
        prefs.edit().putString("mind", mind.json()).putInt("happiness", Math.round(mind.mood).toInt()).apply()
    }
}
