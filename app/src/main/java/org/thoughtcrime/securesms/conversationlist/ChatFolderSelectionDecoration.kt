package org.thoughtcrime.securesms.conversationlist

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import androidx.annotation.ColorInt
import androidx.core.content.ContextCompat
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.recyclerview.widget.RecyclerView
import org.thoughtcrime.securesms.util.adapter.mapping.MappingAdapter
import org.thoughtcrime.securesms.util.adapter.mapping.MappingModel
import kotlin.math.roundToInt
import org.signal.core.ui.R as CoreUiR

/**
 * Draws the pill behind the selected chat folder, and slides it over to the new folder when the selection changes.
 */
class ChatFolderSelectionDecoration(context: Context) : RecyclerView.ItemDecoration() {

  companion object {
    private const val ANIMATION_DURATION = 350L
    private const val EDGE_STAGGER = 0.25f
  }

  private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(context, CoreUiR.color.signal_colorSurface2) }
  private val interpolator = FastOutSlowInInterpolator()
  private val startRect = RectF()
  private val targetRect = RectF()
  private val drawRect = RectF()
  private var selectedFolderId: Long? = null
  private var startFolderId: Long? = null
  private var progress = 1f
  private var animator: ValueAnimator? = null
  private var recyclerView: RecyclerView? = null

  private val scrollListener = object : RecyclerView.OnScrollListener() {
    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
      startRect.offset(-dx.toFloat(), -dy.toFloat())
      drawRect.offset(-dx.toFloat(), -dy.toFloat())
    }
  }

  fun attachTo(recyclerView: RecyclerView) {
    this.recyclerView = recyclerView
    recyclerView.addItemDecoration(this)
    recyclerView.addOnScrollListener(scrollListener)
  }

  fun detach() {
    animator?.cancel()
    animator = null
    recyclerView?.removeItemDecoration(this)
    recyclerView?.removeOnScrollListener(scrollListener)
    recyclerView = null
  }

  fun setColor(@ColorInt color: Int) {
    paint.color = color
    recyclerView?.invalidate()
  }

  override fun onDraw(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
    val models = (parent.adapter as? MappingAdapter)?.currentList ?: return
    val selectedIndex = models.indexOfFirst { it is ChatFolderMappingModel && it.isSelected }
    if (selectedIndex == -1) {
      cancelAnimation()
      selectedFolderId = null
      return
    }

    val target = parent.findViewHolderForAdapterPosition(selectedIndex)?.itemView ?: return
    targetRect.setFromView(target)

    val folderId = (models[selectedIndex] as ChatFolderMappingModel).chatFolder.id
    if (folderId != selectedFolderId) {
      val animating = animator?.isRunning == true
      val previousView = selectedFolderId?.let { parent.findFolderView(models, it) }
      when {
        animating -> {
          startFolderId = null
          startAnimation(parent, drawRect)
        }
        previousView != null -> {
          startFolderId = selectedFolderId
          startAnimation(parent, RectF().apply { setFromView(previousView) })
        }
        else -> {
          cancelAnimation()
        }
      }
      selectedFolderId = folderId
    }

    if (progress < 1f) {
      startFolderId?.let { parent.findFolderView(models, it) }?.let { startRect.setFromView(it) }
    }

    updateDrawRect()

    val baseAlpha = paint.alpha
    val alpha = if (progress < 1f) 1f else target.alpha.coerceIn(0f, 1f)
    paint.alpha = (baseAlpha * alpha).roundToInt()
    val radius = drawRect.height() / 2f
    canvas.drawRoundRect(drawRect, radius, radius, paint)
    paint.alpha = baseAlpha
  }

  private fun startAnimation(parent: RecyclerView, from: RectF) {
    animator?.cancel()
    startRect.set(from)
    progress = 0f

    animator = ValueAnimator.ofFloat(0f, 1f).apply {
      duration = ANIMATION_DURATION
      addUpdateListener {
        progress = it.animatedValue as Float
        parent.invalidate()
      }
      start()
    }
  }

  private fun cancelAnimation() {
    animator?.cancel()
    animator = null
    startFolderId = null
    progress = 1f
  }

  /**
   * The leading edge sets off first and the trailing edge catches up, so the pill stretches toward its destination as it moves.
   */
  private fun updateDrawRect() {
    if (progress >= 1f) {
      drawRect.set(targetRect)
      return
    }

    val leading = interpolator.getInterpolation((progress / (1f - EDGE_STAGGER)).coerceIn(0f, 1f))
    val trailing = interpolator.getInterpolation(((progress - EDGE_STAGGER) / (1f - EDGE_STAGGER)).coerceIn(0f, 1f))
    val vertical = interpolator.getInterpolation(progress)
    val movingRight = targetRect.centerX() >= startRect.centerX()

    drawRect.set(
      lerp(startRect.left, targetRect.left, if (movingRight) trailing else leading),
      lerp(startRect.top, targetRect.top, vertical),
      lerp(startRect.right, targetRect.right, if (movingRight) leading else trailing),
      lerp(startRect.bottom, targetRect.bottom, vertical)
    )
  }

  private fun lerp(start: Float, end: Float, fraction: Float): Float {
    return start + (end - start) * fraction
  }

  private fun RecyclerView.findFolderView(models: List<MappingModel<*>>, folderId: Long): View? {
    val index = models.indexOfFirst { it is ChatFolderMappingModel && it.chatFolder.id == folderId }
    return if (index == -1) null else findViewHolderForAdapterPosition(index)?.itemView
  }

  private fun RectF.setFromView(view: View) {
    set(
      view.left + view.translationX,
      view.top + view.translationY,
      view.right + view.translationX,
      view.bottom + view.translationY
    )
  }
}
