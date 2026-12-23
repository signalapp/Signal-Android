/*
 * Copyright 2026 Signal Messenger, LLC
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.avatar

import android.annotation.SuppressLint
import android.content.Context
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.MeasuredSizeAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.MultiTransformation
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.resource.bitmap.CircleCrop
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy
import io.reactivex.rxjava3.disposables.Disposable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.signal.core.models.recipients.RecipientId
import org.signal.core.util.concurrent.SignalDispatchers
import org.signal.glide.compose.GlideDrawSlot
import org.thoughtcrime.securesms.avatar.fallback.FallbackAvatar
import org.thoughtcrime.securesms.avatar.fallback.FallbackAvatarRenderer
import org.thoughtcrime.securesms.contacts.avatars.ProfileContactPhoto
import org.thoughtcrime.securesms.conversation.colors.AvatarColor
import org.thoughtcrime.securesms.conversation.colors.AvatarGradientColors
import org.thoughtcrime.securesms.recipients.Recipient
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

private const val UNBLUR_FADE_MILLIS = 200

internal class AvatarImageElement(
  private val recipientId: RecipientId,
  private val recipient: Recipient?,
  private val useProfile: Boolean,
  private val inspection: Boolean
) : ModifierNodeElement<AvatarImageNode>() {

  override fun create(): AvatarImageNode = AvatarImageNode(recipientId, recipient, useProfile, inspection)

  override fun update(node: AvatarImageNode) = node.update(recipientId, recipient, useProfile, inspection)

  override fun InspectorInfo.inspectableProperties() {
    name = "avatarImage"
    properties["recipientId"] = recipientId
    properties["useProfile"] = useProfile
  }

  /**
   * Outside of previews the live recipient is the source of truth, so a newer copy of the same recipient isn't a change.
   */
  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is AvatarImageElement) return false

    return recipientId == other.recipientId &&
      useProfile == other.useProfile &&
      inspection == other.inspection &&
      (!inspection || recipient === other.recipient)
  }

  override fun hashCode(): Int {
    var result = recipientId.hashCode()
    result = 31 * result + useProfile.hashCode()
    result = 31 * result + inspection.hashCode()
    return result
  }
}

/**
 * Loads and draws a recipient's avatar. Nothing is read during composition, and updates only invalidate draw.
 */
internal class AvatarImageNode(
  private var recipientId: RecipientId,
  private var seed: Recipient?,
  private var useProfile: Boolean,
  private var inspection: Boolean
) : Modifier.Node(), DrawModifierNode, MeasuredSizeAwareModifierNode, CompositionLocalConsumerModifierNode {

  override val shouldAutoInvalidate: Boolean = false

  private val slot = GlideDrawSlot(onChanged = ::onSlotChanged)
  private val fallbackRenderer = FallbackAvatarRenderer(invalidate = { if (isAttached) invalidateDraw() })

  private var sizePx: IntSize = IntSize.Zero
  private var binding: Binding? = null

  private var recipient: Recipient? = null
  private var state: AvatarImageState? = null
  private var fileExists: Boolean = false
  private var content: AvatarContent = AvatarContent.FALLBACK

  private var gradientBrush: Brush? = null
  private var requestedSize: IntSize = IntSize.Zero

  private var fadeFromGradient: Boolean = false
  private var fadeJob: Job? = null
  private var photoAlpha: Float = 1f
  private var notifiedLoadFailure: Boolean = false
  private var notifiedMissingFor: AvatarImageState? = null

  @SuppressLint("ThreadConstraint")
  fun update(recipientId: RecipientId, seed: Recipient?, useProfile: Boolean, inspection: Boolean) {
    this.recipientId = recipientId
    this.seed = seed
    this.useProfile = useProfile
    this.inspection = inspection

    unbind()
    if (sizePx.width > 0 && sizePx.height > 0) {
      bind()
    }
    invalidateDraw()
  }

  override fun onRemeasured(size: IntSize) {
    if (size == sizePx && binding != null) {
      return
    }

    sizePx = size
    if (size.width <= 0 || size.height <= 0) {
      return
    }

    if (binding == null) {
      bind()
    } else if (content == AvatarContent.PHOTO && (size.width > requestedSize.width || size.height > requestedSize.height)) {
      startLoad(keepCurrent = true)
    }
  }

  /**
   * A reused node keeps its size and isn't remeasured, so [update] or the next draw has to start the load.
   */
  override fun onReset() = unbind()

  override fun onDetach() = unbind()

  @SuppressLint("ThreadConstraint")
  override fun ContentDrawScope.draw() {
    if (binding == null) {
      sizePx = IntSize(size.width.roundToInt(), size.height.roundToInt())
      if (sizePx.width > 0 && sizePx.height > 0) {
        bind()
      }
    }

    val state = state
    if (state != null) {
      when (content) {
        AvatarContent.PHOTO -> drawPhoto(state)
        AvatarContent.GRADIENT -> drawGradient()
        AvatarContent.FALLBACK -> drawFallback(state.fallback)
      }
    }

    drawContent()
  }

  private fun DrawScope.drawPhoto(state: AvatarImageState) {
    if (slot.failed) {
      drawFallback(state.fallback)
      return
    }

    val fading = fadeFromGradient && (slot.drawable == null || photoAlpha < 1f)
    if (fading) {
      drawGradient()
    }

    with(slot) { drawCenterCrop(alpha = if (fadeFromGradient) photoAlpha else 1f) }
  }

  private fun DrawScope.drawGradient() {
    val recipient = recipient ?: return
    val brush = gradientBrush ?: gradientBrushFor(recipient).also { gradientBrush = it }

    drawOval(brush = brush)
  }

  private fun gradientBrushFor(recipient: Recipient): Brush {
    val gradient = AvatarGradientColors.forRecipient(recipient)
    return Brush.verticalGradient(listOf(Color(gradient.startGradient), Color(gradient.endGradient)))
  }

  private fun DrawScope.drawFallback(fallback: FallbackAvatar) {
    val context = currentValueOf(LocalContext)
    with(fallbackRenderer) { drawFallbackAvatar(context = context, fallbackAvatar = fallback, emojify = !inspection) }
  }

  private fun bind() {
    val context = currentValueOf(LocalContext)

    if (inspection) {
      binding = Binding(scope = coroutineScope, useProfile = useProfile)
      val preview = seed
      apply(
        recipient = preview,
        newState = preview?.toAvatarImageState(context, useProfile) ?: previewState(recipientId),
        newFileExists = false,
        fileChecked = false
      )
      return
    }

    val live = AvatarImageRepository.getLive(recipientId)
    val current = live.get()
    val initial = if (current.isResolving) seed?.takeUnless { it.isResolving } ?: current else current
    val binding = Binding(scope = coroutineScope, useProfile = useProfile)
    this.binding = binding

    val initialState = initial.toAvatarImageState(context, useProfile)
    apply(recipient = initial, newState = initialState, newFileExists = initialState.likelyHasFile, fileChecked = false)
    binding.lastSeen = initial
    resolve(binding, context, initial, initialState)

    binding.disposable = live.observable().subscribe { updated ->
      val lastSeen = binding.lastSeen
      val wouldUnload = updated.isResolving && lastSeen?.isResolving == false
      if (updated !== lastSeen && !wouldUnload) {
        binding.lastSeen = updated
        resolve(binding, context, updated, null)
      }
    }
  }

  /**
   * Called from whichever thread the recipient was updated on, so must stay cheap. The disk check is handed off.
   */
  private fun resolve(binding: Binding, context: Context, recipient: Recipient, known: AvatarImageState?) {
    if (known != null && !known.needsFileCheck) {
      return
    }

    val sequence = binding.sequence.incrementAndGet()
    val useProfile = binding.useProfile

    binding.scope.launch(SignalDispatchers.Default) {
      val resolved = known ?: recipient.toAvatarImageState(context, useProfile)
      val fileChecked = resolved.needsFileCheck
      val hasFile = if (fileChecked) AvatarImageRepository.hasAvatarFile(context, resolved.recipientId) else resolved.likelyHasFile

      withContext(SignalDispatchers.Main) {
        if (binding === this@AvatarImageNode.binding && sequence > binding.applied) {
          binding.applied = sequence
          apply(recipient = recipient, newState = resolved, newFileExists = hasFile, fileChecked = fileChecked)
        }
      }
    }
  }

  private fun apply(recipient: Recipient?, newState: AvatarImageState, newFileExists: Boolean, fileChecked: Boolean) {
    val previousState = state
    val previousContent = content
    val newContent = newState.content(newFileExists)

    if (this.recipient !== recipient) {
      gradientBrush = null
    }
    this.recipient = recipient

    if (fileChecked && recipient != null && newState.shouldRedownload(newFileExists) && notifiedMissingFor != newState) {
      notifiedMissingFor = newState
      AvatarImageRepository.refetchAvatar(recipient)
    }

    if (previousState == newState && previousContent == newContent && fileExists == newFileExists) {
      return
    }

    state = newState
    fileExists = newFileExists
    content = newContent
    gradientBrush = null

    if (newContent == AvatarContent.PHOTO) {
      val unblurred = previousContent == AvatarContent.GRADIENT && previousState?.recipientId == newState.recipientId
      if (previousContent != AvatarContent.PHOTO || previousState?.photo != newState.photo || slot.failed) {
        fadeFromGradient = unblurred
        startLoad()
      }
    } else {
      cancelFade()
      slot.clear()
    }

    invalidateDraw()
  }

  private fun startLoad(keepCurrent: Boolean = false) {
    val photo = state?.photo ?: return

    cancelFade()
    photoAlpha = if (fadeFromGradient) 0f else 1f
    notifiedLoadFailure = false
    requestedSize = sizePx

    slot.load(currentValueOf(LocalContext), sizePx, keepCurrent) {
      it.load(photo)
        .diskCacheStrategy(DiskCacheStrategy.ALL)
        .downsample(DownsampleStrategy.CENTER_INSIDE)
        .transform(MultiTransformation(CircleCrop()))
        .dontAnimate()
    }
  }

  private fun onSlotChanged() {
    if (!isAttached) {
      return
    }

    if (slot.failed && !notifiedLoadFailure) {
      notifiedLoadFailure = true
      val recipient = recipient
      if (recipient != null && state?.photo is ProfileContactPhoto) {
        AvatarImageRepository.refetchAvatar(recipient)
      }
    }

    if (slot.drawable != null && fadeFromGradient && fadeJob == null) {
      if (slot.dataSource == DataSource.MEMORY_CACHE) {
        fadeFromGradient = false
        photoAlpha = 1f
      } else {
        fadeJob = coroutineScope.launch {
          animate(initialValue = 0f, targetValue = 1f, animationSpec = tween(UNBLUR_FADE_MILLIS)) { value, _ ->
            photoAlpha = value
            invalidateDraw()
          }
          fadeFromGradient = false
          fadeJob = null
        }
      }
    }

    invalidateDraw()
  }

  private fun cancelFade() {
    fadeJob?.cancel()
    fadeJob = null
    photoAlpha = 1f
  }

  private fun unbind() {
    binding?.disposable?.dispose()
    binding = null

    cancelFade()
    slot.clear()
    fallbackRenderer.reset()

    recipient = null
    state = null
    gradientBrush = null
    requestedSize = IntSize.Zero
    fileExists = false
    content = AvatarContent.FALLBACK
    fadeFromGradient = false
    notifiedLoadFailure = false
    notifiedMissingFor = null
  }

  private class Binding(val scope: CoroutineScope, val useProfile: Boolean) {
    val sequence = AtomicInteger(0)

    @Volatile
    var lastSeen: Recipient? = null
    var applied: Int = 0
    var disposable: Disposable? = null
  }

  companion object {
    private fun previewState(recipientId: RecipientId): AvatarImageState {
      return AvatarImageState.resolving(Recipient.UNKNOWN).copy(
        recipientId = recipientId,
        fallback = FallbackAvatar.Resource.Person(AvatarColor.A100)
      )
    }
  }
}
