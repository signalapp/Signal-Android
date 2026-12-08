/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.Checkable
import android.widget.EditText
import android.widget.TextView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import org.signal.spinner.PluginResult
import kotlin.math.roundToInt

/**
 * Reads and drives the on-screen UI from inside the app process, covering Compose semantics and classic Views
 * across every window (activities, dialogs, bottom sheets, popups).
 */
object ScreenApis {

  private const val POLL_INTERVAL_MS = 200L

  val apis: Map<String, ApiSpec> = mapOf(
    "screen" to ApiSpec(::screen, listOf(Param("all", "false", placeholder = "true = include nodes with no text, desc, tag or action"))),
    "screenClick" to ApiSpec(
      ::screenClick,
      listOf(
        Param("text", "", placeholder = "case-insensitive, exact match preferred over contains"),
        Param("desc", ""),
        Param("tag", "", placeholder = "compose testTag or view resource id name"),
        Param("index", "0", placeholder = "nth match, topmost window first"),
        Param("longClick", "false"),
        Param("scroll", "false", placeholder = "true = scroll down until found"),
        Param("timeoutMs", "0", placeholder = "keep looking this long before giving up")
      )
    ),
    "screenSetText" to ApiSpec(
      ::screenSetText,
      listOf(
        Param("value", ""),
        Param("text", "", placeholder = "matches current text or label; blank = focused or first editable"),
        Param("tag", ""),
        Param("index", "0")
      )
    ),
    "screenScroll" to ApiSpec(
      ::screenScroll,
      listOf(
        Param("direction", "down", placeholder = "down|up|left|right"),
        Param("amount", "0.7", placeholder = "fraction of the scrollable's size"),
        Param("tag", "", placeholder = "blank = largest scrollable in the top window")
      )
    ),
    "screenWaitFor" to ApiSpec(
      ::screenWaitFor,
      listOf(
        Param("text", ""),
        Param("desc", ""),
        Param("tag", ""),
        Param("activity", "", placeholder = "simple class name of the resumed activity"),
        Param("gone", "false", placeholder = "true = wait until it disappears"),
        Param("timeoutMs", "10000")
      )
    )
  )

  private class Found(
    val window: Int,
    val source: String,
    val text: String?,
    val desc: String?,
    val tag: String?,
    val role: String?,
    val bounds: Rect,
    val clickable: Boolean,
    val checked: Boolean?,
    val enabled: Boolean,
    val focused: Boolean,
    val scrollable: Boolean,
    val editable: Boolean,
    val composeNode: SemanticsNode? = null,
    val view: View? = null
  ) {
    val hasContent: Boolean
      get() = !text.isNullOrBlank() || !desc.isNullOrBlank() || !tag.isNullOrBlank() || clickable || editable || scrollable || checked != null

    fun toMap(): Map<String, Any?> = linkedMapOf(
      "window" to window,
      "source" to source,
      "text" to text,
      "desc" to desc,
      "tag" to tag,
      "role" to role,
      "bounds" to "[${bounds.left},${bounds.top}][${bounds.right},${bounds.bottom}]",
      "center" to "${bounds.centerX()} ${bounds.centerY()}",
      "clickable" to clickable.takeIf { it },
      "checked" to checked,
      "enabled" to enabled.takeIf { !it },
      "focused" to focused.takeIf { it },
      "scrollable" to scrollable.takeIf { it },
      "editable" to editable.takeIf { it }
    ).filterValues { it != null }
  }

  private sealed interface ClickOutcome {
    data object NotFound : ClickOutcome
    data class Clicked(val node: Map<String, Any?>) : ClickOutcome
    data class NoAction(val node: Map<String, Any?>) : ClickOutcome
  }

  private data class Query(val text: String?, val desc: String?, val tag: String?) {
    val isEmpty: Boolean get() = text == null && desc == null && tag == null

    fun matchRank(node: Found): Int? {
      if (tag != null && node.tag != tag) return null
      if (desc != null && node.desc?.contains(desc, ignoreCase = true) != true) return null
      if (text == null) return 0

      val candidates = listOfNotNull(node.text, node.desc)
      return when {
        candidates.any { it.equals(text, ignoreCase = true) } -> 0
        candidates.any { it.contains(text, ignoreCase = true) } -> 1
        else -> null
      }
    }
  }

  private fun ApiParams.query(): Query = Query(string("text"), string("desc"), string("tag"))

  private fun screen(params: ApiParams): PluginResult = guarded("screen") {
    val includeAll = params.bool("all", false)
    val snapshot = SpinnerActivityTracker.onMain {
      val nodes = collect().filter { includeAll || it.hasContent }.map { it.toMap() }
      linkedMapOf(
        "activity" to SpinnerActivityTracker.currentActivity?.javaClass?.simpleName,
        "fragments" to visibleFragments(),
        "windows" to rootViews().size,
        "nodes" to nodes
      )
    }
    jsonResult(snapshot)
  }

  private fun screenClick(params: ApiParams): PluginResult = guarded("screenClick") {
    val query = params.query()
    if (query.isEmpty) return errorResult("Need one of text, desc or tag")

    val index = params.int("index") ?: 0
    val longClick = params.bool("longClick", false)
    val scroll = params.bool("scroll", false)
    val deadline = System.currentTimeMillis() + (params.long("timeoutMs") ?: 0)
    var scrolls = 0

    while (true) {
      val outcome = SpinnerActivityTracker.onMain {
        val match = find(query, index) ?: return@onMain ClickOutcome.NotFound
        if (click(match, longClick)) ClickOutcome.Clicked(match.toMap()) else ClickOutcome.NoAction(match.toMap())
      }

      when (outcome) {
        is ClickOutcome.Clicked -> return jsonResult(outcome.node)
        is ClickOutcome.NoAction -> return errorResult("Matched node has no ${if (longClick) "long-click" else "click"} action: ${outcome.node}")
        ClickOutcome.NotFound -> Unit
      }

      if (scroll && scrolls < 15) {
        scrolls++
        val moved = SpinnerActivityTracker.onMain { scrollLargest(Query(null, null, null), 0, 1, 0.7f) }
        if (!moved && System.currentTimeMillis() >= deadline) break
        Thread.sleep(POLL_INTERVAL_MS)
      } else if (System.currentTimeMillis() < deadline) {
        Thread.sleep(POLL_INTERVAL_MS)
      } else {
        break
      }
    }

    errorResult("No node matched $query (scrolled $scrolls times)")
  }

  private fun screenSetText(params: ApiParams): PluginResult = guarded("screenSetText") {
    val value = params["value"]?.firstOrNull() ?: return errorResult("Missing 'value'")
    val query = params.query()
    val index = params.int("index") ?: 0

    val result = SpinnerActivityTracker.onMain {
      val editable = collect().filter { it.editable }
      val target = if (query.isEmpty) {
        editable.firstOrNull { it.focused } ?: editable.firstOrNull()
      } else {
        editable.mapNotNull { node -> query.matchRank(node)?.let { node to it } }.sortedWith(compareBy({ it.second }, { -it.first.window })).getOrNull(index)?.first
      } ?: return@onMain null

      setText(target, value)
      target.toMap()
    } ?: return errorResult("No editable node matched $query")

    jsonResult(result)
  }

  private fun screenScroll(params: ApiParams): PluginResult = guarded("screenScroll") {
    val (dx, dy) = when (params.string("direction") ?: "down") {
      "down" -> 0 to 1
      "up" -> 0 to -1
      "right" -> 1 to 0
      "left" -> -1 to 0
      else -> return errorResult("direction must be down, up, left or right")
    }
    val amount = params.string("amount")?.toFloatOrNull() ?: 0.7f
    val moved = SpinnerActivityTracker.onMain { scrollLargest(Query(null, null, params.string("tag")), dx, dy, amount) }
    jsonResult(mapOf("scrolled" to moved))
  }

  private fun screenWaitFor(params: ApiParams): PluginResult = guarded("screenWaitFor") {
    val query = params.query()
    val activity = params.string("activity")
    if (query.isEmpty && activity == null) return errorResult("Need one of text, desc, tag or activity")

    val gone = params.bool("gone", false)
    val start = System.currentTimeMillis()
    val deadline = start + (params.long("timeoutMs") ?: 10_000)

    do {
      val present = SpinnerActivityTracker.onMain {
        val activityMatches = activity == null || SpinnerActivityTracker.currentActivity?.javaClass?.simpleName == activity
        activityMatches && (query.isEmpty || find(query, 0) != null)
      }

      if (present != gone) {
        return jsonResult(mapOf("matched" to true, "waitedMs" to System.currentTimeMillis() - start))
      }

      Thread.sleep(POLL_INTERVAL_MS)
    } while (System.currentTimeMillis() < deadline)

    errorResult("Timed out after ${System.currentTimeMillis() - start}ms waiting for ${if (gone) "absence of " else ""}$query activity=$activity")
  }

  private fun find(query: Query, index: Int): Found? {
    return collect()
      .mapNotNull { node -> query.matchRank(node)?.let { node to it } }
      .sortedWith(compareBy({ -it.first.window }, { it.second }))
      .getOrNull(index)
      ?.first
  }

  private fun rootViews(): List<View> {
    val windows = runCatching {
      val globalClass = Class.forName("android.view.WindowManagerGlobal")
      val global = globalClass.getMethod("getInstance").invoke(null)
      val field = globalClass.getDeclaredField("mViews").apply { isAccessible = true }
      (field.get(global) as List<*>).filterIsInstance<View>()
    }.getOrNull()

    val resumedDecor = SpinnerActivityTracker.currentActivity?.window?.decorView
    val shown = windows?.filter { it.isShown } ?: return listOfNotNull(resumedDecor)
    val resumedIndex = shown.indexOf(resumedDecor)
    return if (resumedIndex > 0) shown.drop(resumedIndex) else shown
  }

  private fun collect(): List<Found> {
    val out = mutableListOf<Found>()
    rootViews().forEachIndexed { window, root -> collectView(window, root, out) }
    return out
  }

  private fun collectView(window: Int, view: View, out: MutableList<Found>) {
    if (!view.isShown) return

    if (view is ViewRootForTest) {
      val origin = IntArray(2).also { view.rootView.getLocationOnScreen(it) }
      collectSemantics(window, view.semanticsOwner.rootSemanticsNode, origin, out)
    } else {
      val bounds = Rect()
      if (view.getGlobalVisibleRect(bounds)) {
        out += Found(
          window = window,
          source = "view",
          text = (view as? TextView)?.text?.toString()?.takeIf { it.isNotEmpty() },
          desc = view.contentDescription?.toString()?.takeIf { it.isNotEmpty() },
          tag = resourceName(view),
          role = view.javaClass.simpleName,
          bounds = bounds,
          clickable = view.isClickable,
          checked = (view as? Checkable)?.isChecked,
          enabled = view.isEnabled,
          focused = view.isFocused,
          scrollable = view.canScrollVertically(1) || view.canScrollVertically(-1) || view.canScrollHorizontally(1) || view.canScrollHorizontally(-1),
          editable = view is EditText,
          view = view
        )
      }
    }

    if (view is ViewGroup) {
      for (i in 0 until view.childCount) {
        collectView(window, view.getChildAt(i), out)
      }
    }
  }

  private fun collectSemantics(window: Int, node: SemanticsNode, origin: IntArray, out: MutableList<Found>) {
    if (!node.layoutInfo.isPlaced) return

    val config = node.config
    val windowBounds = node.boundsInWindow
    if (windowBounds.width > 0 && windowBounds.height > 0) {
      val toggle = config.getOrNull(SemanticsProperties.ToggleableState)
      val selected = config.getOrNull(SemanticsProperties.Selected)
      out += Found(
        window = window,
        source = "compose",
        text = listOfNotNull(
          config.getOrNull(SemanticsProperties.EditableText)?.text,
          config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
        ).joinToString(" ").takeIf { it.isNotBlank() },
        desc = config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")?.takeIf { it.isNotBlank() },
        tag = config.getOrNull(SemanticsProperties.TestTag),
        role = config.getOrNull(SemanticsProperties.Role)?.toString(),
        bounds = Rect(
          origin[0] + windowBounds.left.roundToInt(),
          origin[1] + windowBounds.top.roundToInt(),
          origin[0] + windowBounds.right.roundToInt(),
          origin[1] + windowBounds.bottom.roundToInt()
        ),
        clickable = config.contains(SemanticsActions.OnClick),
        checked = toggle?.let { it == ToggleableState.On } ?: selected,
        enabled = !config.contains(SemanticsProperties.Disabled),
        focused = config.getOrNull(SemanticsProperties.Focused) == true,
        scrollable = config.contains(SemanticsActions.ScrollBy),
        editable = config.contains(SemanticsActions.SetText),
        composeNode = node
      )
    }

    node.children.forEach { collectSemantics(window, it, origin, out) }
  }

  private fun click(found: Found, longClick: Boolean): Boolean {
    found.composeNode?.let { start ->
      var node: SemanticsNode? = start
      while (node != null) {
        val action = if (longClick) node.config.getOrNull(SemanticsActions.OnLongClick) else node.config.getOrNull(SemanticsActions.OnClick)
        action?.action?.let { return it() }
        node = node.parent
      }
      return false
    }

    var view: View? = found.view
    while (view != null) {
      if (if (longClick) view.isLongClickable else view.isClickable) {
        return if (longClick) view.performLongClick() else view.performClick()
      }
      view = view.parent as? View
    }
    return false
  }

  private fun setText(found: Found, value: String) {
    found.composeNode?.let { node ->
      node.config.getOrNull(SemanticsActions.RequestFocus)?.action?.invoke()
      node.config.getOrNull(SemanticsActions.SetText)?.action?.invoke(AnnotatedString(value))
      return
    }

    (found.view as? EditText)?.apply {
      requestFocus()
      setText(value)
      setSelection(value.length)
    }
  }

  private fun scrollLargest(query: Query, dx: Int, dy: Int, amount: Float): Boolean {
    val nodes = collect()
    val topWindow = nodes.maxOfOrNull { it.window } ?: return false
    val target = nodes
      .filter { it.scrollable && (query.tag == null || it.tag == query.tag) && (query.tag != null || it.window == topWindow) }
      .maxByOrNull { it.bounds.width() * it.bounds.height() }
      ?: return false

    val distanceX = dx * target.bounds.width() * amount
    val distanceY = dy * target.bounds.height() * amount

    target.composeNode?.let { node ->
      return node.config.getOrNull(SemanticsActions.ScrollBy)?.action?.invoke(distanceX, distanceY) == true
    }

    target.view?.scrollBy(distanceX.roundToInt(), distanceY.roundToInt()) ?: return false
    return true
  }

  private fun resourceName(view: View): String? {
    if (view.id == View.NO_ID) return null
    return runCatching { view.resources.getResourceEntryName(view.id) }.getOrNull()
  }

  private fun visibleFragments(): List<String> {
    val activity = SpinnerActivityTracker.currentActivity as? FragmentActivity ?: return emptyList()
    val names = mutableListOf<String>()

    fun visit(fragments: List<Fragment>, depth: Int) {
      fragments.filter { it.isVisible }.forEach { fragment ->
        names += "  ".repeat(depth) + fragment.javaClass.simpleName
        visit(fragment.childFragmentManager.fragments, depth + 1)
      }
    }

    visit(activity.supportFragmentManager.fragments, 0)
    return names
  }
}
