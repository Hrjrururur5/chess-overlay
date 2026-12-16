package com.chessvision.overlay

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * Reusable View that draws any Chess.com MoveGrade vector badge via MoveGradeIconRenderer.
 * Used inside the Coach Explanation bar and the Game Review classification table.
 */
class GradeIconView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var grade: MoveGrade = MoveGrade.BEST
        set(value) { field = value; invalidate() }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = min(width, height).toFloat()
        if (s <= 4f) return
        MoveGradeIconRenderer.drawBadge(canvas, width / 2f, height / 2f, s * 0.42f, grade)
    }
}
