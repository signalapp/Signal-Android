package org.thoughtcrime.securesms.linkpreview;

import android.annotation.SuppressLint;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.text.HtmlCompat;

import java.util.stream.Collectors;

import org.signal.core.util.Linkifier;
import org.signal.core.util.logging.Log;
import org.thoughtcrime.securesms.util.DateUtils;
import org.thoughtcrime.securesms.util.LinkUtil;
import org.signal.core.util.Util;
import org.whispersystems.signalservice.api.messages.SignalServiceMessageLimits;
import org.whispersystems.signalservice.api.util.OptionalUtil;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import okhttp3.HttpUrl;
import okio.Utf8;

public final class LinkPreviewUtil {

  private static final String TAG = Log.tag(LinkPreviewUtil.class);

  private static final Pattern OPEN_GRAPH_TAG_PATTERN     = Pattern.compile("<\\s*meta[^>]*property\\s*=\\s*\"\\s*og:([^\"]+)\"[^>]*/?\\s*>");
  private static final Pattern ARTICLE_TAG_PATTERN        = Pattern.compile("<\\s*meta[^>]*property\\s*=\\s*\"\\s*article:([^\"]+)\"[^>]*/?\\s*>");
  private static final Pattern OPEN_GRAPH_CONTENT_PATTERN = Pattern.compile("content\\s*=\\s*\"([^\"]*)\"");
  private static final Pattern TITLE_PATTERN              = Pattern.compile("<\\s*title[^>]*>(.*)<\\s*/title[^>]*>");
  private static final Pattern FAVICON_PATTERN            = Pattern.compile("<\\s*link[^>]*rel\\s*=\\s*\".*icon.*\"[^>]*>");
  private static final Pattern FAVICON_HREF_PATTERN       = Pattern.compile("href\\s*=\\s*\"([^\"]*)\"");
  private static final Pattern HTML_TAG_PATTERN           = Pattern.compile("<[/!?a-zA-Z][^<>]*>");

  public static @Nullable String getDisplayDomain(@Nullable String urlString) {
    if (!Util.isEmpty(urlString)) {
      HttpUrl url = HttpUrl.parse(urlString);
      if (url != null) {
        String host = url.host();
        return host.startsWith("www.") ? host.substring(4) : host;
      }
    }

    return null;
  }

  /**
   * @return The URL to preview for a message being composed, or empty when the text is longer than the inline body limit.
   */
  public static @NonNull Optional<Link> findComposerPreviewUrl(@NonNull String text) {
    if (Utf8.size(text) > SignalServiceMessageLimits.MAX_INLINE_BODY_SIZE_BYTES) {
      return Optional.empty();
    }

    return findValidPreviewUrls(text).findFirst();
  }

  /**
   * @return All URLs allowed as previews in the source text.
   */
  public static @NonNull Links findValidPreviewUrls(@NonNull String text) {
    List<Linkifier.DetectedLink> detected = Linkifier.findLinks(text);
    if (detected.isEmpty()) {
      return Links.EMPTY;
    }

    return new Links(detected.stream()
                             .map(d -> new Link(d.getUrl(), d.getStart()))
                             .filter(link -> LinkUtil.isValidPreviewUrl(link.url))
                             .collect(Collectors.toList()));
  }

  public static @NonNull OpenGraph parseOpenGraphFields(@Nullable String html) {
    if (html == null) {
      return new OpenGraph(Collections.emptyMap(), null, null);
    }

    Map<String, String> openGraphTags    = new HashMap<>();
    Matcher             openGraphMatcher = OPEN_GRAPH_TAG_PATTERN.matcher(html);

    while (openGraphMatcher.find()) {
      String tag      = openGraphMatcher.group();
      String property = openGraphMatcher.groupCount() > 0 ? openGraphMatcher.group(1) : null;

      if (property != null) {
        Matcher contentMatcher = OPEN_GRAPH_CONTENT_PATTERN.matcher(tag);
        if (contentMatcher.find() && contentMatcher.groupCount() > 0) {
          String content = fromDoubleEncoded(contentMatcher.group(1));
          openGraphTags.put(property.toLowerCase(Locale.ROOT), content);
        }
      }
    }

    Matcher articleMatcher = ARTICLE_TAG_PATTERN.matcher(html);

    while (articleMatcher.find()) {
      String tag      = articleMatcher.group();
      String property = articleMatcher.groupCount() > 0 ? articleMatcher.group(1) : null;

      if (property != null) {
        Matcher contentMatcher = OPEN_GRAPH_CONTENT_PATTERN.matcher(tag);
        if (contentMatcher.find() && contentMatcher.groupCount() > 0) {
          String content = fromDoubleEncoded(contentMatcher.group(1));
          openGraphTags.put(property.toLowerCase(Locale.ROOT), content);
        }
      }
    }

    String htmlTitle  = "";
    String faviconUrl = "";

    Matcher titleMatcher = TITLE_PATTERN.matcher(html);
    if (titleMatcher.find() && titleMatcher.groupCount() > 0) {
      htmlTitle = fromDoubleEncoded(titleMatcher.group(1));
    }

    Matcher faviconMatcher = FAVICON_PATTERN.matcher(html);
    if (faviconMatcher.find()) {
      Matcher faviconHrefMatcher = FAVICON_HREF_PATTERN.matcher(faviconMatcher.group());
      if (faviconHrefMatcher.find() && faviconHrefMatcher.groupCount() > 0) {
        faviconUrl = faviconHrefMatcher.group(1);
      }
    }

    return new OpenGraph(openGraphTags, htmlTitle, faviconUrl);
  }

  private static @NonNull String fromDoubleEncoded(@NonNull String html) {
    return stripHtml(stripHtml(html));
  }

  /**
   * Removes HTML tags and decodes entities. Tags are removed and any remaining '<' is escaped first, so the HTML parser
   * never sees markup.
   */
  static @NonNull String stripHtml(@NonNull String html) {
    String withoutTags = HTML_TAG_PATTERN.matcher(html).replaceAll("");
    try {
      return HtmlCompat.fromHtml(withoutTags.replace("<", "&lt;"), 0).toString();
    } catch (RuntimeException e) {
      Log.w(TAG, "Failed to decode HTML entities. " + e.getClass().getSimpleName());
      return withoutTags;
    }
  }

  public static final class OpenGraph {

    private final Map<String, String> values;

    private final @Nullable String htmlTitle;
    private final @Nullable String faviconUrl;

    private static final String KEY_TITLE            = "title";
    private static final String KEY_DESCRIPTION_URL  = "description";
    private static final String KEY_IMAGE_URL        = "image";
    private static final String KEY_PUBLISHED_TIME_1 = "published_time";
    private static final String KEY_PUBLISHED_TIME_2 = "article:published_time";
    private static final String KEY_MODIFIED_TIME_1  = "modified_time";
    private static final String KEY_MODIFIED_TIME_2  = "article:modified_time";

    public OpenGraph(@NonNull Map<String, String> values, @Nullable String htmlTitle, @Nullable String faviconUrl) {
      this.values     = values;
      this.htmlTitle  = htmlTitle;
      this.faviconUrl = faviconUrl;
    }

    public @NonNull Optional<String> getTitle() {
      return OptionalUtil.absentIfEmpty(Util.getFirstNonEmpty(values.get(KEY_TITLE), htmlTitle));
    }

    public @NonNull Optional<String> getImageUrl() {
      return OptionalUtil.absentIfEmpty(Util.getFirstNonEmpty(values.get(KEY_IMAGE_URL), faviconUrl));
    }

    @SuppressLint("ObsoleteSdkInt")
    public long getDate() {
      return Stream.of(values.get(KEY_PUBLISHED_TIME_1),
                       values.get(KEY_PUBLISHED_TIME_2),
                       values.get(KEY_MODIFIED_TIME_1),
                       values.get(KEY_MODIFIED_TIME_2))
                   .map(DateUtils::parseIso8601)
                   .filter(time -> time > 0)
                   .findFirst()
                   .orElse(0L);
    }

    public @NonNull Optional<String> getDescription() {
      return OptionalUtil.absentIfEmpty(values.get(KEY_DESCRIPTION_URL));
    }
  }

  public static class Links {
    static final Links EMPTY = new Links(Collections.emptyList());

    private final List<Link>  links;
    private final Set<String> urlSet;

    private Links(@NonNull List<Link> links) {
      this.links  = links;
      this.urlSet = links.stream()
                         .map(link -> trimTrailingSlash(link.url))
                         .collect(Collectors.toSet());
    }

    public Optional<Link> findFirst() {
      return links.isEmpty() ? Optional.empty()
                             : Optional.of(links.get(0));
    }

    /**
     * Slightly forgiving comparison where it will ignore trailing '/' on the supplied url.
     */
    public boolean containsUrl(@NonNull String url) {
      return urlSet.contains(trimTrailingSlash(url));
    }

    private @NonNull String trimTrailingSlash(@NonNull String url) {
      return url.endsWith("/") ? url.substring(0, url.length() - 1)
                               : url;
    }

    public int size() {
      return links.size();
    }
  }
}
