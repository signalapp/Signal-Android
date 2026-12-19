package org.thoughtcrime.securesms.components;


import android.content.Context;
import android.graphics.Bitmap;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.constraintlayout.widget.ConstraintLayout;

import com.bumptech.glide.RequestBuilder;
import com.bumptech.glide.RequestManager;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.google.android.material.imageview.ShapeableImageView;
import com.google.android.material.shape.CornerFamily;
import com.google.android.material.shape.ShapeAppearanceModel;

import org.signal.core.ui.fonts.SignalSymbols;
import org.signal.core.ui.view.Stub;
import org.signal.core.util.DimensionUnit;
import org.signal.core.util.Util;
import org.signal.core.util.logging.Log;
import org.signal.glide.apng.ApngOptions;
import org.signal.glide.decryptableuri.DecryptableUri;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.attachments.Attachment;
import org.thoughtcrime.securesms.components.emoji.EmojiImageView;
import org.thoughtcrime.securesms.components.emoji.EmojiTextView;
import org.thoughtcrime.securesms.components.mention.MentionAnnotation;
import org.thoughtcrime.securesms.components.quotes.QuoteViewColorTheme;
import org.thoughtcrime.securesms.conversation.MessageStyler;
import org.thoughtcrime.securesms.conversation.v2.items.SenderNameWithLabelView;
import org.thoughtcrime.securesms.database.model.Mention;
import org.thoughtcrime.securesms.database.model.databaseprotos.BodyRangeList;
import org.thoughtcrime.securesms.giph.mp4.GiphyMp4PlaybackPolicy;
import org.thoughtcrime.securesms.groups.memberlabel.MemberLabel;
import org.thoughtcrime.securesms.mms.QuoteMissingState;
import org.thoughtcrime.securesms.mms.QuoteModel;
import org.thoughtcrime.securesms.mms.Slide;
import org.thoughtcrime.securesms.mms.SlideDeck;
import org.thoughtcrime.securesms.recipients.LiveRecipient;
import org.thoughtcrime.securesms.recipients.Recipient;
import org.thoughtcrime.securesms.recipients.RecipientForeverObserver;
import org.thoughtcrime.securesms.stories.StoryTextPostModel;
import org.thoughtcrime.securesms.stickers.StickerAnimationPolicy;
import org.thoughtcrime.securesms.util.MediaUtil;
import org.thoughtcrime.securesms.util.Projection;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

public class QuoteView extends ConstraintLayout implements RecipientForeverObserver {

  private static final String TAG = Log.tag(QuoteView.class);

  public enum MessageType {
    // These codes must match the values for the QuoteView_message_type XML attribute.
    PREVIEW(0),
    OUTGOING(1),
    INCOMING(2),
    STORY_REPLY_OUTGOING(3),
    STORY_REPLY_INCOMING(4),
    STORY_REPLY_PREVIEW(5);

    private final int code;

    MessageType(int code) {
      this.code = code;
    }

    private static @NonNull MessageType fromCode(int code) {
      for (MessageType value : values()) {
        if (value.code == code) {
          return value;
        }
      }

      throw new IllegalArgumentException("Unsupported code " + code);
    }
  }

  private SenderNameWithLabelView authorView;
  private EmojiTextView           bodyView;
  private View                    quoteBarView;
  private ShapeableImageView      thumbnailView;
  private Stub<View>              attachmentVideoOVerlayStub;
  private Stub<TextView>          attachmentNameViewStub;
  private Stub<ImageView>         dismissStub;
  private EmojiImageView          missingStoryReaction;
  private EmojiImageView          storyReactionEmoji;

  private           long              id;
  private           LiveRecipient     author;
  private           CharSequence      body;
  private           TextView          mediaDescriptionText;
  private           Stub<TextView>    missingLinkTextStub;
  private           SlideDeck         attachments;
  private           MessageType       messageType;
  private           int               largeCornerRadius;
  private           int               smallCornerRadius;
  private           CornerMask        cornerMask;
  private           QuoteModel.Type   quoteType;
  private           boolean           isWallpaperEnabled;
  private           boolean           isLightChatColorEnabled;
  @Nullable private MemberLabel       memberLabel;
  @Nullable private Recipient         group;
  private           QuoteMissingState missingState = QuoteMissingState.None;

  private int thumbHeight;
  private int thumbWidth;

  public QuoteView(Context context) {
    super(context);
    initialize(null);
  }

  public QuoteView(Context context, AttributeSet attrs) {
    super(context, attrs);
    initialize(attrs);
  }

  public QuoteView(Context context, AttributeSet attrs, int defStyleAttr) {
    super(context, attrs, defStyleAttr);
    initialize(attrs);
  }

  public QuoteView(Context context, AttributeSet attrs, int defStyleAttr, int defStyleRes) {
    super(context, attrs, defStyleAttr, defStyleRes);
    initialize(attrs);
  }

  private void initialize(@Nullable AttributeSet attrs) {
    inflate(getContext(), R.layout.v2_quote_view, this);

    this.authorView                 = findViewById(R.id.quote_author);
    this.bodyView                   = findViewById(R.id.quote_text);
    this.quoteBarView               = findViewById(R.id.quote_bar);
    this.thumbnailView              = findViewById(R.id.quote_thumbnail);
    this.attachmentVideoOVerlayStub = new Stub<>(findViewById(R.id.quote_video_overlay_stub));
    this.attachmentNameViewStub     = new Stub<>(findViewById(R.id.quote_attachment_name_stub));
    this.dismissStub                = new Stub<>(findViewById(R.id.quote_dismiss_stub));
    this.mediaDescriptionText       = findViewById(R.id.media_type);
    this.missingLinkTextStub        = new Stub<>(findViewById(R.id.quote_missing_text_stub));
    this.missingStoryReaction       = findViewById(R.id.quote_missing_story_reaction_emoji);
    this.storyReactionEmoji         = findViewById(R.id.quote_story_reaction_emoji);
    this.largeCornerRadius          = getResources().getDimensionPixelSize(R.dimen.quote_corner_radius_large);
    this.smallCornerRadius          = getResources().getDimensionPixelSize(R.dimen.quote_corner_radius_bottom);

    cornerMask = new CornerMask(this);

    authorView.applyQuoteAuthorStyle();

    if (attrs != null) {
      TypedArray typedArray = getContext().getTheme().obtainStyledAttributes(attrs, R.styleable.QuoteView, 0, 0);

      messageType = MessageType.fromCode(typedArray.getInt(R.styleable.QuoteView_message_type, 0));
      typedArray.recycle();

      dismissStub.setVisibility(messageType == MessageType.PREVIEW ? VISIBLE : GONE);
    }

    setMessageType(messageType);
  }

  @Override
  protected void dispatchDraw(Canvas canvas) {
    super.dispatchDraw(canvas);
    cornerMask.mask(canvas);
  }

  @Override
  protected void onDetachedFromWindow() {
    super.onDetachedFromWindow();
    if (author != null) author.removeForeverObserver(this);
  }

  public void setMessageType(@NonNull MessageType messageType) {
    this.messageType = messageType;

    cornerMask.setRadii(largeCornerRadius, largeCornerRadius, smallCornerRadius, smallCornerRadius);
    thumbWidth = thumbHeight = getResources().getDimensionPixelSize(R.dimen.quote_thumb_size);

    if (messageType == MessageType.PREVIEW) {
      int radius = getResources().getDimensionPixelOffset(R.dimen.quote_corner_radius_preview);
      cornerMask.setTopLeftRadius(radius);
      cornerMask.setTopRightRadius(radius);
    } else if (isStoryReply()) {
      thumbWidth  = getResources().getDimensionPixelOffset(R.dimen.quote_story_thumb_width);
      thumbHeight = getResources().getDimensionPixelOffset(R.dimen.quote_story_thumb_height);
    }

    ViewGroup.LayoutParams params = thumbnailView.getLayoutParams();
    params.height = thumbHeight;
    params.width  = thumbWidth;

    thumbnailView.setLayoutParams(params);
    dismissStub.setVisibility(messageType == MessageType.PREVIEW ? View.VISIBLE : View.GONE);
    if (dismissStub.resolved()) {
      dismissStub.get().setOnClickListener(view -> setVisibility(GONE));
    }
  }

  public void setQuote(RequestManager requestManager,
                       long id,
                       @NonNull Recipient author,
                       @Nullable CharSequence body,
                       @NonNull QuoteMissingState missingState,
                       @NonNull SlideDeck attachments,
                       @Nullable String storyReaction,
                       @NonNull QuoteModel.Type quoteType,
                       boolean composeMode,
                       @Nullable MemberLabel memberLabel,
                       @Nullable Recipient group)
  {
    if (this.author != null) this.author.removeForeverObserver(this);

    this.id          = id;
    this.author      = author.live();
    this.body        = body;
    this.attachments = attachments;
    this.quoteType   = quoteType;
    this.memberLabel  = memberLabel;
    this.group        = group;
    this.missingState = missingState;

    this.author.observeForever(this);

    Slide slide = attachments.getFirstSlide();

    String quoteTargetContentType;
    if (composeMode) {
      quoteTargetContentType = Optional.ofNullable(slide).map(Slide::getContentType).orElse(null);
    } else {
      quoteTargetContentType = Optional.ofNullable(slide).map(Slide::getQuoteTargetContentType).orElse(null);
    }

    boolean originalMissing = missingState != QuoteMissingState.None;

    setQuoteAuthor(author);
    setQuoteText(resolveBody(body, quoteType), slide, originalMissing, storyReaction, quoteTargetContentType);
    setQuoteAttachment(requestManager, body, slide, originalMissing, quoteTargetContentType);
    setQuoteMissingFooter(missingState);
    applyColorTheme();
  }

  private @Nullable CharSequence resolveBody(@Nullable CharSequence body, @NonNull QuoteModel.Type quoteType) {
    switch (quoteType) {
      case GIFT_BADGE:
        return getContext().getString(R.string.QuoteView__donation_for_a_friend);
      case POLL:
        return getContext().getString(R.string.Poll__poll_question, body);
      default:
        return body;
    }
  }

  public void setTopCornerSizes(boolean topLeftLarge, boolean topRightLarge) {
    cornerMask.setTopLeftRadius(topLeftLarge ? largeCornerRadius : smallCornerRadius);
    cornerMask.setTopRightRadius(topRightLarge ? largeCornerRadius : smallCornerRadius);
  }

  public void dismiss() {
    if (this.author != null) this.author.removeForeverObserver(this);

    this.id           = 0;
    this.author       = null;
    this.body         = null;
    this.group        = null;
    this.missingState = QuoteMissingState.None;

    setVisibility(GONE);
  }

  public void setWallpaperEnabled(boolean isWallpaperEnabled) {
    this.isWallpaperEnabled = isWallpaperEnabled;
    applyColorTheme();
  }

  public void setLightChatColorEnabled(boolean isLightChatColorEnabled) {
    this.isLightChatColorEnabled = isLightChatColorEnabled;
    applyColorTheme();
  }

  @Override
  public void onRecipientChanged(@NonNull Recipient recipient) {
    setQuoteAuthor(recipient);
  }

  public @NonNull Projection.Corners getCorners() {
    return new Projection.Corners(cornerMask.getRadii());
  }

  private @NonNull String getAuthorLabel(@NonNull Recipient author) {
    Context context = getContext();

    if (isStoryReply()) {
      return author.isSelf() ? context.getString(R.string.QuoteView_your_story)
                             : context.getString(R.string.QuoteView_s_story, author.getDisplayName(context));
    }

    String name = author.isSelf() ? context.getString(R.string.QuoteView_you)
                                  : author.getDisplayName(context);

    if (group != null) {
      return context.getString(R.string.QuoteView_author_with_suffix, name, group.getDisplayName(context));
    }

    if (missingState == QuoteMissingState.OriginalAndGroup) {
      return context.getString(R.string.QuoteView_author_with_suffix, name, context.getString(R.string.QuoteView_unknown_group));
    }

    return name;
  }

  private void setQuoteAuthor(@NonNull Recipient author) {
    String name = getAuthorLabel(author);

    QuoteViewColorTheme colorTheme      = getColorTheme();
    int                 foregroundColor = colorTheme.getForegroundColor(getContext());
    authorView.bind(name, foregroundColor, memberLabel, foregroundColor, colorTheme.getLabelBackgroundColor(getContext()));
  }

  private boolean isStoryReply() {
    return messageType == MessageType.STORY_REPLY_OUTGOING ||
           messageType == MessageType.STORY_REPLY_INCOMING ||
           messageType == MessageType.STORY_REPLY_PREVIEW;
  }

  private void setQuoteText(@Nullable CharSequence body,
                            @Nullable Slide slide,
                            boolean originalMissing,
                            @Nullable String storyReaction,
                            @Nullable String quoteTargetContentType)
  {
    if (originalMissing && isStoryReply()) {
      bodyView.setVisibility(GONE);
      storyReactionEmoji.setVisibility(View.GONE);
      mediaDescriptionText.setVisibility(VISIBLE);

      mediaDescriptionText.setText(R.string.QuoteView_no_longer_available);
      if (storyReaction != null) {
        missingStoryReaction.setVisibility(View.VISIBLE);
        missingStoryReaction.setImageEmoji(storyReaction);
      } else {
        missingStoryReaction.setVisibility(View.GONE);
      }
      return;
    }

    if (storyReaction != null) {
      storyReactionEmoji.setImageEmoji(storyReaction);
      storyReactionEmoji.setVisibility(View.VISIBLE);
      missingStoryReaction.setVisibility(View.GONE);
    } else {
      storyReactionEmoji.setVisibility(View.GONE);
      missingStoryReaction.setVisibility(View.GONE);
    }

    StoryTextPostModel textPostModel = isStoryReply() ? getStoryTextPost(body) : null;
    if (!TextUtils.isEmpty(body) || !attachments.containsMediaSlide()) {
      if (textPostModel != null) {
        try {
          bodyView.setText(textPostModel.getText());
        } catch (Exception e) {
          Log.w(TAG, "Could not parse body of text post.", e);
          bodyView.setText("");
        }
      } else if (quoteType == QuoteModel.Type.POLL) {
        CharSequence glyph = SignalSymbols.getSpannedString(getContext(), SignalSymbols.Weight.REGULAR, SignalSymbols.Glyph.POLL, -1);
        // TODO(michelle): Update with RTL poll icon
        SpannableStringBuilder builder = new SpannableStringBuilder()
            .append(glyph)
            .append(" ")
            .append(body);
        bodyView.setText(body == null ? "" : builder);
      } else {
        bodyView.setText(body == null ? "" : body);
      }

      bodyView.setVisibility(VISIBLE);
      mediaDescriptionText.setVisibility(GONE);
      return;
    }

    bodyView.setVisibility(GONE);
    mediaDescriptionText.setVisibility(VISIBLE);

    if (MediaUtil.isViewOnceType(quoteTargetContentType)) {
      mediaDescriptionText.setPadding(0, mediaDescriptionText.getPaddingTop(), 0, (int) DimensionUnit.DP.toPixels(8));
      mediaDescriptionText.setText(R.string.QuoteView_view_once_media);
    } else if (MediaUtil.isAudioType(quoteTargetContentType)) {
      mediaDescriptionText.setPadding(0, mediaDescriptionText.getPaddingTop(), 0, (int) DimensionUnit.DP.toPixels(8));
      mediaDescriptionText.setText(R.string.QuoteView_audio);
    } else if (MediaUtil.isVideoType(quoteTargetContentType)) {
      if (slide != null && slide.isVideoGif()) {
        mediaDescriptionText.setText(R.string.QuoteView_gif);
      } else {
        mediaDescriptionText.setText(R.string.QuoteView_video);
      }
    } else if (slide != null && slide.hasSticker()) {
      mediaDescriptionText.setText(R.string.QuoteView_sticker);
    } else if (MediaUtil.isImageType(quoteTargetContentType)) {
      if (MediaUtil.isGif(quoteTargetContentType)) {
        mediaDescriptionText.setText(R.string.QuoteView_gif);
      } else {
        mediaDescriptionText.setText(R.string.QuoteView_photo);
      }
    } else {
      mediaDescriptionText.setVisibility(GONE);
    }
  }

  private void setQuoteAttachment(@NonNull RequestManager requestManager,
                                  @NonNull CharSequence body,
                                  @NonNull Slide slide,
                                  boolean originalMissing,
                                  @Nullable String quoteTargetContentType)
  {
    boolean outgoing = messageType != MessageType.INCOMING && messageType != MessageType.STORY_REPLY_INCOMING;
    boolean preview  = messageType == MessageType.PREVIEW || messageType == MessageType.STORY_REPLY_PREVIEW;

    if (isStoryReply() && originalMissing) {
      thumbnailView.setVisibility(GONE);
      attachmentVideoOVerlayStub.setVisibility(GONE);
      attachmentNameViewStub.setVisibility(GONE);
      return;
    }

    // TODO [alex] -- do we need this? mainView.setMinimumHeight(isStoryReply() && originalMissing ? 0 : thumbHeight);
    thumbnailView.setPadding(0, 0, 0, 0);

    StoryTextPostModel model = isStoryReply() ? getStoryTextPost(body) : null;
    if (model != null) {
      attachmentVideoOVerlayStub.setVisibility(GONE);
      attachmentNameViewStub.setVisibility(GONE);
      thumbnailView.setVisibility(VISIBLE);
      requestManager.load(model)
                    .centerCrop()
                    .override(thumbWidth, thumbHeight)
                    .diskCacheStrategy(DiskCacheStrategy.RESOURCE)
                    .into(thumbnailView);
      return;
    }

    if (quoteType == QuoteModel.Type.GIFT_BADGE) {
      if (outgoing && !preview) {
        int oneDp = (int) DimensionUnit.DP.toPixels(1);
        thumbnailView.setPadding(oneDp, oneDp, oneDp, oneDp);
        thumbnailView.setShapeAppearanceModel(buildShapeAppearanceForLayoutDirection());
      }

      attachmentVideoOVerlayStub.setVisibility(GONE);
      attachmentNameViewStub.setVisibility(GONE);
      thumbnailView.setVisibility(VISIBLE);
      requestManager.load(R.drawable.ic_gift_thumbnail)
                    .centerCrop()
                    .override(thumbWidth, thumbHeight)
                    .diskCacheStrategy(DiskCacheStrategy.RESOURCE)
                    .into(thumbnailView);
      return;
    }

    if (TextUtils.isEmpty(quoteTargetContentType)) {
      thumbnailView.setVisibility(GONE);
      attachmentVideoOVerlayStub.setVisibility(GONE);
      attachmentNameViewStub.setVisibility(GONE);

      if (dismissStub.resolved()) {
        dismissStub.get().setBackground(null);
      }
      return;
    }

    attachmentVideoOVerlayStub.setVisibility(GONE);

    if (MediaUtil.isViewOnceType(quoteTargetContentType)) {
      thumbnailView.setVisibility(GONE);
      attachmentNameViewStub.setVisibility(GONE);
    } else if (MediaUtil.isImageOrVideoType(quoteTargetContentType)) {
      thumbnailView.setVisibility(VISIBLE);
      attachmentNameViewStub.setVisibility(GONE);

      if (dismissStub.resolved()) {
        dismissStub.get().setBackgroundResource(R.drawable.dismiss_background);
      }

      if (MediaUtil.isVideoType(quoteTargetContentType) && !slide.isVideoGif()) {
        attachmentVideoOVerlayStub.setVisibility(VISIBLE);
      }

      RequestBuilder<Drawable> request = requestManager.load(slide.getUri() != null ? new DecryptableUri(slide.getUri(), 0, slide.getContentType()) : null)
                                                       .centerCrop()
                                                       .override(thumbWidth, thumbHeight)
                                                       .diskCacheStrategy(DiskCacheStrategy.RESOURCE)
                                                       .set(ApngOptions.ANIMATE, !slide.hasSticker() || StickerAnimationPolicy.allowAnimation());

      if (MediaUtil.isGif(slide.getContentType()) && !GiphyMp4PlaybackPolicy.autoplay()) {
        request = request.decode(Bitmap.class);
      }

      request.into(thumbnailView);
    } else if (MediaUtil.isAudioType(quoteTargetContentType) || MediaUtil.isLongTextType(quoteTargetContentType)) {
      thumbnailView.setVisibility(GONE);
      attachmentNameViewStub.setVisibility(GONE);

      if (dismissStub.resolved()) {
        dismissStub.get().setBackground(null);
      }
    } else {
      thumbnailView.setVisibility(GONE);
      attachmentNameViewStub.setVisibility(VISIBLE);
      attachmentNameViewStub.get().setText(slide.getFileName().orElse(""));
    }
  }

  private void setQuoteMissingFooter(@NonNull QuoteMissingState missingState) {
    if (missingState == QuoteMissingState.None || isStoryReply()) {
      missingLinkTextStub.setVisibility(GONE);
      return;
    }

    missingLinkTextStub.setVisibility(VISIBLE);
    missingLinkTextStub.get().setText(missingState == QuoteMissingState.OriginalAndGroup ? R.string.QuoteView_original_and_group_missing : R.string.QuoteView_original_missing);
  }

  private @Nullable StoryTextPostModel getStoryTextPost(@Nullable CharSequence body) {
    if (Util.isEmpty(body)) {
      return null;
    }

    try {
      return StoryTextPostModel.parseFrom(body.toString(), id, author.getId(), MessageStyler.getStyling(body));
    } catch (IOException ioException) {
      return null;
    }
  }

  public void setTextSize(int unit, float size) {
    bodyView.setTextSize(unit, size);
  }

  public long getQuoteId() {
    return id;
  }

  public Recipient getAuthor() {
    return author.get();
  }

  public CharSequence getBody() {
    return body;
  }

  public @Nullable Recipient getGroup() {
    return group;
  }

  public @Nullable Attachment getAttachment() {
    List<Attachment> converted = attachments.asAttachments();
    if (converted.size() > 0) {
      return converted.get(0);
    } else {
      return null;
    }
  }

  public @NonNull QuoteModel.Type getQuoteType() {
    return quoteType;
  }

  public @NonNull List<Mention> getMentions() {
    return MentionAnnotation.getMentionsFromAnnotations(body);
  }

  public @Nullable BodyRangeList getBodyRanges() {
    return MessageStyler.getStyling(body);
  }

  private @NonNull ShapeAppearanceModel buildShapeAppearanceForLayoutDirection() {
    int fourDp = (int) DimensionUnit.DP.toPixels(4);
    if (getLayoutDirection() == LAYOUT_DIRECTION_LTR) {
      return ShapeAppearanceModel.builder()
                                 .setTopRightCorner(CornerFamily.ROUNDED, fourDp)
                                 .setBottomRightCorner(CornerFamily.ROUNDED, fourDp)
                                 .build();
    } else {
      return ShapeAppearanceModel.builder()
                                 .setTopLeftCorner(CornerFamily.ROUNDED, fourDp)
                                 .setBottomLeftCorner(CornerFamily.ROUNDED, fourDp)
                                 .build();
    }
  }

  private void applyColorTheme() {
    QuoteViewColorTheme quoteViewColorTheme = getColorTheme();

    quoteBarView.setBackgroundColor(quoteViewColorTheme.getBarColor(getContext()));
    setBackgroundColor(quoteViewColorTheme.getBackgroundColor(getContext()));
    authorView.updateColors(
        quoteViewColorTheme.getForegroundColor(getContext()),
        quoteViewColorTheme.getLabelBackgroundColor(getContext())
    );
    bodyView.setTextColor(quoteViewColorTheme.getForegroundColor(getContext()));

    if (attachmentNameViewStub.resolved()) {
      attachmentNameViewStub.get().setTextColor(quoteViewColorTheme.getForegroundColor(getContext()));
    }
    mediaDescriptionText.setTextColor(quoteViewColorTheme.getForegroundColor(getContext()));

    if (missingLinkTextStub.resolved()) {
      missingLinkTextStub.get().setTextColor(quoteViewColorTheme.getForegroundColor(getContext()));
      missingLinkTextStub.get().setBackgroundColor(quoteViewColorTheme.getBackgroundColor(getContext()));
    }
  }

  private @NonNull QuoteViewColorTheme getColorTheme() {
    boolean isOutgoing = messageType != MessageType.INCOMING && messageType != MessageType.STORY_REPLY_INCOMING;
    boolean isPreview  = messageType == MessageType.PREVIEW || messageType == MessageType.STORY_REPLY_PREVIEW;
    return QuoteViewColorTheme.resolveTheme(isOutgoing, isPreview, isWallpaperEnabled, isLightChatColorEnabled);
  }
}
