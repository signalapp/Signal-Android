package org.thoughtcrime.securesms.components.menu

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.animation.Animation
import android.view.animation.AnimationUtils
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import org.signal.core.ui.util.ViewUtil
import org.thoughtcrime.securesms.R

/**
 * A bar that displays a set of action buttons. Intended as a replacement for ActionModes, this gives you a simple interface to add a bunch of actions, and
 * the bar itself will handle putting things in the overflow and whatnot.
 *
 * Overflow items are rendered in a [SignalContextMenu].
 */
class SignalBottomActionBar(context: Context, attributeSet: AttributeSet?) : LinearLayout(context, attributeSet) {

  val items: MutableList<ActionItem> = mutableListOf()
  private var defaultBottomMargin: Int = 0

  val enterAnimation: Animation by lazy {
    AnimationUtils.loadAnimation(context, R.anim.slide_fade_from_bottom).apply {
      duration = 250
      interpolator = FastOutSlowInInterpolator()
    }
  }

  val exitAnimation: Animation by lazy {
    AnimationUtils.loadAnimation(context, R.anim.slide_fade_to_bottom).apply {
      duration = 250
      interpolator = FastOutSlowInInterpolator()
    }
  }

  init {
    orientation = HORIZONTAL
    setBackgroundResource(R.drawable.signal_bottom_action_bar_background)
    elevation = 20f
  }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()

    defaultBottomMargin = (layoutParams as? MarginLayoutParams)?.bottomMargin ?: 0
  }

  fun setItems(items: List<ActionItem>) {
    this.items.clear()
    this.items.addAll(items)
    present(this.items)
  }

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    super.onSizeChanged(w, h, oldw, oldh)

    if (w != oldw) {
      present(items)
    }
  }

  override fun onApplyWindowInsets(insets: WindowInsets?): WindowInsets? {
    if (insets != null) {
      val navigationBarInset = insets.systemWindowInsetBottom
      val layoutParams = layoutParams as? MarginLayoutParams
      layoutParams?.bottomMargin = defaultBottomMargin + navigationBarInset
    }
    return super.onApplyWindowInsets(insets)
  }

  private fun present(items: List<ActionItem>) {
    if (width == 0) {
      return
    }

    val wasLayoutRequested = isLayoutRequested

    val widthDp: Float = ViewUtil.pxToDp(width.toFloat())
    val minButtonWidthDp = 80
    val maxButtons: Int = (widthDp / minButtonWidthDp).toInt()
    val usableButtonCount = when {
      items.size <= maxButtons -> items.size
      else -> maxButtons - 1
    }

    val renderableItems: List<ActionItem> = items.subList(0, usableButtonCount)
    val overflowItems: List<ActionItem> = if (renderableItems.size < items.size) items.subList(usableButtonCount, items.size) else emptyList()

    removeAllViews()

    renderableItems.forEach { item ->
      val view: View = LayoutInflater.from(context).inflate(R.layout.signal_bottom_action_bar_item, this, false)
      addView(view)
      bindItem(view, item)
    }

    if (overflowItems.isNotEmpty()) {
      val view: View = LayoutInflater.from(context).inflate(R.layout.signal_bottom_action_bar_item, this, false)
      addView(view)
      bindItem(
        view,
        ActionItem(
          iconRes = R.drawable.ic_more_horiz_24,
          title = context.getString(R.string.SignalBottomActionBar_more),
          action = {
            SignalContextMenu.Builder(view, parent as ViewGroup)
              .preferredHorizontalPosition(SignalContextMenu.HorizontalPosition.END)
              .offsetY(ViewUtil.dpToPx(8))
              .show(overflowItems)
          }
        )
      )
    }

    if (wasLayoutRequested) {
      post {
        requestLayout()
      }
    }
  }

  private fun bindItem(view: View, item: ActionItem) {
    val icon: ImageView = view.findViewById(R.id.signal_bottom_action_bar_item_icon)
    val title: TextView = view.findViewById(R.id.signal_bottom_action_bar_item_title)

    icon.setImageResource(item.iconRes)
    title.text = item.title
    view.setOnClickListener { item.action.run() }
  }
}

@Composable
fun SignalBottomActionBar(
  visible: Boolean = true,
  items: List<ActionItem>,
  modifier: Modifier = Modifier
) {
  val visibleState = remember { MutableTransitionState(visible) }
  visibleState.targetState = visible

  SignalBottomActionBar(visibleState = visibleState, items = items, modifier = modifier)
}

/**
 * For a caller that only composes the bar while it is showing or on its way in or out, which needs to own the
 * [visibleState] for the bar to animate in from its first composition.
 */
@Composable
fun SignalBottomActionBar(
  visibleState: MutableTransitionState<Boolean>,
  items: List<ActionItem>,
  modifier: Modifier = Modifier
) {
  val slideAnimationOffset = with(LocalDensity.current) { 40.dp.roundToPx() }

  val enterAnimation = slideInVertically(
    animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
    initialOffsetY = { slideAnimationOffset }
  ) + fadeIn(
    animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing)
  )

  val exitAnimation = slideOutVertically(
    animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
    targetOffsetY = { slideAnimationOffset }
  ) + fadeOut(
    animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing)
  )

  AnimatedVisibility(
    visibleState = visibleState,
    enter = enterAnimation,
    exit = exitAnimation,
    modifier = modifier
      .fillMaxWidth()
      .padding(horizontal = 20.dp, vertical = 16.dp)
      .wrapContentHeight()
  ) {
    AndroidView(
      factory = { context ->
        SignalBottomActionBar(context, null)
          .apply {
            elevation = 0f
            setItems(items)
          }
      },
      update = { view ->
        view.setItems(items)
      },
      modifier = Modifier
        .padding(4.dp) // prevent shadow clipping during visibility animations
        .shadow(
          elevation = 4.dp,
          shape = RoundedCornerShape(18.dp)
        )
    )
  }
}
