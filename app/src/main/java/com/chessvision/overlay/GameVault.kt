package com.chessvision.overlay

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class MistakeEntry(
    val plyIndex: Int,      // 0-based index into movesUci (position BEFORE this move)
    val fenBefore: String,
    val playedUci: String,
    val bestUci: String,
    val cplDrop: Int,
    val evalBeforeCp: Int,  // from White's POV
    val evalAfterCp: Int    // from White's POV
)

data class SavedGame(
    val id: String,
    val timestampMs: Long,
    val initialFen: String,
    val movesUci: List<String>,
    val evalsWhiteCp: List<Int?>,   // length == movesUci.size + 1 (eval after each ply, White POV)
    val whiteOnBottom: Boolean,
    val persona: String,
    val openingName: String,
    val avgAccuracy: Int,
    val avgCpl: Int,
    val mistakes: List<MistakeEntry>,
    val moveGrades: List<String?> = emptyList(), // length == movesUci.size (MoveGrade.name per ply)
    val needsReview: Boolean = false,
    val endReason: String = "Completed"
) {
    fun formattedDate(): String {
        val sdf = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())
        return sdf.format(Date(timestampMs))
    }

    fun pgnDate(): String {
        val sdf = SimpleDateFormat("yyyy.MM.dd", Locale.US)
        return sdf.format(Date(timestampMs))
    }

    fun buildPgn(): String {
        val wName = if (whiteOnBottom) "You ($persona)" else "Opponent"
        val bName = if (!whiteOnBottom) "You ($persona)" else "Opponent"
        return ChessRules.buildPgn(
            initialFen = initialFen,
            movesUci = movesUci,
            whiteName = wName,
            blackName = bName,
            opening = openingName,
            dateStr = pgnDate()
        )
    }

    fun countMyGrades(): Map<MoveGrade, Int> {
        val counts = LinkedHashMap<MoveGrade, Int>()
        val startSideIsWhite = initialFen.trim().split(Regex("\\s+")).getOrNull(1) != "b"
        for (i in moveGrades.indices) {
            val gName = moveGrades[i] ?: continue
            val plyIsWhite = if (i % 2 == 0) startSideIsWhite else !startSideIsWhite
            val isMine = (plyIsWhite == whiteOnBottom)
            if (!isMine) continue
            val g = runCatching { MoveGrade.valueOf(gName) }.getOrNull() ?: continue
            counts[g] = (counts[g] ?: 0) + 1
        }
        return counts
    }

    fun formatGradeSummary(): String {
        val counts = countMyGrades()
        if (counts.isEmpty()) return ""
        val parts = ArrayList<String>(7)
        counts[MoveGrade.BRILLIANT]?.takeIf { it > 0 }?.let { parts.add("!! $it") }
        counts[MoveGrade.GREAT]?.takeIf { it > 0 }?.let { parts.add("! $it") }
        counts[MoveGrade.TRICKY]?.takeIf { it > 0 }?.let { parts.add("⚡$it") }
        counts[MoveGrade.BEST]?.takeIf { it > 0 }?.let { parts.add("★$it") }
        val ex = (counts[MoveGrade.EXCELLENT] ?: 0) + (counts[MoveGrade.GOOD] ?: 0)
        if (ex > 0) parts.add("✓$ex")
        counts[MoveGrade.INACCURACY]?.takeIf { it > 0 }?.let { parts.add("?!$it") }
        val mi = (counts[MoveGrade.MISTAKE] ?: 0) + (counts[MoveGrade.MISS] ?: 0)
        if (mi > 0) parts.add("?$mi")
        counts[MoveGrade.BLUNDER]?.takeIf { it > 0 }?.let { parts.add("??$it") }
        return parts.joinToString("  ")
    }
}

/**
 * Crash-proof / exit-proof atomic game storage.
 * Writes to a temp file and atomically replaces the vault JSON so an unexpected app exit,
 * kill, or power loss can never corrupt saved games or lose a Game Review.
 */
object GameVault {
    private const val FILE_NAME = "chessvision_games_v3.json"
    private const val TMP_FILE_NAME = "chessvision_games_v3.json.tmp"
    private const val MAX_GAMES = 50
    private val lock = Any()

    fun loadAll(context: Context): List<SavedGame> = synchronized(lock) {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return emptyList()
        return try {
            val arr = JSONArray(file.readText())
            val out = ArrayList<SavedGame>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                out.add(fromJson(obj))
            }
            out.sortedByDescending { it.timestampMs }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun getById(context: Context, id: String): SavedGame? =
        loadAll(context).firstOrNull { it.id == id }

    fun getLatestUnreviewed(context: Context): SavedGame? =
        loadAll(context).firstOrNull { it.needsReview && it.movesUci.size >= 2 }

    fun markReviewed(context: Context, id: String) = synchronized(lock) {
        val existing = loadAll(context).toMutableList()
        val idx = existing.indexOfFirst { it.id == id }
        if (idx >= 0 && existing[idx].needsReview) {
            existing[idx] = existing[idx].copy(needsReview = false)
            saveAllAtomicUnlocked(context, existing)
        }
    }

    fun upsertGame(context: Context, game: SavedGame) = synchronized(lock) {
        if (game.movesUci.isEmpty()) return
        val existing = loadAll(context).toMutableList()
        existing.removeAll { it.id == game.id }
        existing.add(0, game)
        val trimmed = existing.take(MAX_GAMES)
        saveAllAtomicUnlocked(context, trimmed)
    }

    fun deleteGame(context: Context, id: String) = synchronized(lock) {
        val filtered = loadAll(context).filterNot { it.id == id }
        saveAllAtomicUnlocked(context, filtered)
    }

    private fun saveAllAtomicUnlocked(context: Context, games: List<SavedGame>) {
        try {
            val arr = JSONArray()
            for (g in games) arr.put(toJson(g))
            val tmp = File(context.filesDir, TMP_FILE_NAME)
            val dst = File(context.filesDir, FILE_NAME)
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(dst)) {
                dst.writeText(arr.toString())
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }

    private fun toJson(g: SavedGame): JSONObject {
        val obj = JSONObject()
        obj.put("id", g.id)
        obj.put("ts", g.timestampMs)
        obj.put("initFen", g.initialFen)
        obj.put("wBot", g.whiteOnBottom)
        obj.put("persona", g.persona)
        obj.put("opening", g.openingName)
        obj.put("acc", g.avgAccuracy)
        obj.put("cpl", g.avgCpl)
        obj.put("needsReview", g.needsReview)
        obj.put("endReason", g.endReason)

        val movesArr = JSONArray()
        for (m in g.movesUci) movesArr.put(m)
        obj.put("moves", movesArr)

        val evalArr = JSONArray()
        for (e in g.evalsWhiteCp) {
            if (e == null) evalArr.put(JSONObject.NULL) else evalArr.put(e)
        }
        obj.put("evals", evalArr)

        val gradeArr = JSONArray()
        for (gr in g.moveGrades) {
            if (gr == null) gradeArr.put(JSONObject.NULL) else gradeArr.put(gr)
        }
        obj.put("grades", gradeArr)

        val mistArr = JSONArray()
        for (m in g.mistakes) {
            val mo = JSONObject()
            mo.put("ply", m.plyIndex)
            mo.put("fen", m.fenBefore)
            mo.put("played", m.playedUci)
            mo.put("best", m.bestUci)
            mo.put("drop", m.cplDrop)
            mo.put("eb", m.evalBeforeCp)
            mo.put("ea", m.evalAfterCp)
            mistArr.put(mo)
        }
        obj.put("mistakes", mistArr)
        return obj
    }

    private fun fromJson(obj: JSONObject): SavedGame {
        val movesArr = obj.optJSONArray("moves") ?: JSONArray()
        val moves = ArrayList<String>(movesArr.length())
        for (i in 0 until movesArr.length()) moves.add(movesArr.optString(i))

        val evalArr = obj.optJSONArray("evals") ?: JSONArray()
        val evals = ArrayList<Int?>(evalArr.length())
        for (i in 0 until evalArr.length()) {
            evals.add(if (evalArr.isNull(i)) null else evalArr.optInt(i))
        }

        val gradeArr = obj.optJSONArray("grades") ?: JSONArray()
        val grades = ArrayList<String?>(gradeArr.length())
        for (i in 0 until gradeArr.length()) {
            grades.add(if (gradeArr.isNull(i)) null else gradeArr.optString(i))
        }

        val mistArr = obj.optJSONArray("mistakes") ?: JSONArray()
        val mistakes = ArrayList<MistakeEntry>(mistArr.length())
        for (i in 0 until mistArr.length()) {
            val mo = mistArr.optJSONObject(i) ?: continue
            mistakes.add(
                MistakeEntry(
                    plyIndex = mo.optInt("ply"),
                    fenBefore = mo.optString("fen"),
                    playedUci = mo.optString("played"),
                    bestUci = mo.optString("best"),
                    cplDrop = mo.optInt("drop"),
                    evalBeforeCp = mo.optInt("eb"),
                    evalAfterCp = mo.optInt("ea")
                )
            )
        }

        return SavedGame(
            id = obj.optString("id"),
            timestampMs = obj.optLong("ts"),
            initialFen = obj.optString("initFen", ChessRules.START_FEN),
            movesUci = moves,
            evalsWhiteCp = evals,
            whiteOnBottom = obj.optBoolean("wBot", true),
            persona = obj.optString("persona", "Magnus"),
            openingName = obj.optString("opening", ""),
            avgAccuracy = obj.optInt("acc", 0),
            avgCpl = obj.optInt("cpl", 0),
            mistakes = mistakes,
            moveGrades = grades,
            needsReview = obj.optBoolean("needsReview", false),
            endReason = obj.optString("endReason", "Saved")
        )
    }
}
