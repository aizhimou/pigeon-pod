package top.asimov.pigeon.service;

import com.rometools.modules.itunes.EntryInformation;
import com.rometools.modules.itunes.EntryInformationImpl;
import com.rometools.modules.itunes.FeedInformation;
import com.rometools.modules.itunes.FeedInformationImpl;
import com.rometools.modules.itunes.ITunes;
import com.rometools.modules.itunes.types.Category;
import com.rometools.modules.itunes.types.Duration;
import com.rometools.rome.feed.synd.SyndContent;
import com.rometools.rome.feed.synd.SyndContentImpl;
import com.rometools.rome.feed.synd.SyndEnclosure;
import com.rometools.rome.feed.synd.SyndEnclosureImpl;
import com.rometools.rome.feed.synd.SyndEntry;
import com.rometools.rome.feed.synd.SyndEntryImpl;
import com.rometools.rome.feed.synd.SyndFeed;
import com.rometools.rome.feed.synd.SyndFeedImpl;
import com.rometools.rome.io.SyndFeedOutput;
import java.io.StringWriter;
import java.net.URI;
import java.net.MalformedURLException;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import lombok.extern.slf4j.Slf4j;
import org.jdom2.CDATA;
import org.jdom2.Document;
import org.jdom2.Element;
import org.jdom2.Namespace;
import org.jdom2.output.Format;
import org.jdom2.output.XMLOutputter;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.util.ObjectUtils;
import org.springframework.util.StringUtils;
import org.springframework.web.util.HtmlUtils;
import top.asimov.pigeon.config.AppBaseUrlResolver;
import top.asimov.pigeon.exception.BusinessException;
import top.asimov.pigeon.model.dto.SubtitleInfo;
import top.asimov.pigeon.model.entity.Channel;
import top.asimov.pigeon.model.entity.Episode;
import top.asimov.pigeon.model.entity.Feed;
import top.asimov.pigeon.model.entity.FeedDefaults;
import top.asimov.pigeon.model.entity.Playlist;
import top.asimov.pigeon.model.entity.SystemConfig;
import top.asimov.pigeon.util.FeedSourceUrlBuilder;
import top.asimov.pigeon.util.IndividualVideoPlaylistSupport;
import top.asimov.pigeon.util.MediaKeyUtil;

@Slf4j
@Service
public class RssService {

  private final ChannelService channelService;
  private final EpisodeService episodeService;
  private final PlaylistService playlistService;
  private final MediaService mediaService;
  private final MessageSource messageSource;
  private final AppBaseUrlResolver appBaseUrlResolver;
  private final FeedDefaultsService feedDefaultsService;
  private final SystemConfigService systemConfigService;

  public static final String DEFAULT_RSS_LANGUAGE = "en";

  private static final Namespace PODCAST_NS = Namespace.getNamespace("podcast",
      "https://podcastindex.org/namespace/1.0");
  private static final Namespace ITUNES_NS = Namespace.getNamespace("itunes", ITunes.URI);
  private static final String ITUNES_CATEGORY_TEXT = "Technology";
  private static final String ITUNES_EXPLICIT_TEXT = "false";

  public RssService(ChannelService channelService, EpisodeService episodeService,
      PlaylistService playlistService, MediaService mediaService, MessageSource messageSource,
      AppBaseUrlResolver appBaseUrlResolver, FeedDefaultsService feedDefaultsService,
      SystemConfigService systemConfigService) {
    this.channelService = channelService;
    this.episodeService = episodeService;
    this.playlistService = playlistService;
    this.mediaService = mediaService;
    this.messageSource = messageSource;
    this.appBaseUrlResolver = appBaseUrlResolver;
    this.feedDefaultsService = feedDefaultsService;
    this.systemConfigService = systemConfigService;
  }

  public String generateRssFeed(String channelIdentification) throws MalformedURLException {
    // 1. 获取频道信息
    Channel channel = channelService.findChannelByIdentification(channelIdentification);
    if (ObjectUtils.isEmpty(channel)) {
      throw new BusinessException(
          messageSource.getMessage("channel.not.found.handler", new Object[]{channelIdentification},
              LocaleContextHolder.getLocale()));
    }

    List<Episode> episodes = episodeService.getVisibleCompletedEpisodesForChannel(channel);
    String appBaseUrl = appBaseUrlResolver.requireBaseUrl();
    String coverUrl = getCoverUrl(channel, appBaseUrl);
    String language = resolveEffectiveLanguage(channel);
    SyndFeed feed = createFeed(StringUtils.hasText(channel.getCustomTitle()) ?
            channel.getCustomTitle() : channel.getTitle(),
        FeedSourceUrlBuilder.buildChannelUrl(channel.getSource(), channel.getId()),
        channel.getDescription(),
        language);
    feed.setEntries(buildEntries(episodes, appBaseUrl, channel.getSource(), false));
    return writeFeed(feed, coverUrl);
  }

  public static final int DEFAULT_UNIFIED_RSS_LIMIT = 300;

  public String generateAllRssFeed() throws MalformedURLException {
    List<Episode> episodes = episodeService.getAllCompletedEpisodesForRss(DEFAULT_UNIFIED_RSS_LIMIT);
    String appBaseUrl = appBaseUrlResolver.requireBaseUrl();
    SystemConfig config = systemConfigService != null ? systemConfigService.getCurrentConfig() : null;

    String feedTitle = "PigeonPod";
    if (config != null && StringUtils.hasText(config.getUnifiedFeedCustomTitle())) {
      feedTitle = config.getUnifiedFeedCustomTitle().trim();
    }

    String coverUrl = null;
    if (config != null && StringUtils.hasText(config.getUnifiedFeedCustomCoverExt())) {
      coverUrl = normalizeUrlProtocol(appBaseUrl) + "/media/feed/all/cover";
      if (config.getUnifiedFeedUpdatedAt() != null) {
        coverUrl += "?v=" + config.getUnifiedFeedUpdatedAt().atZone(ZoneId.systemDefault()).toEpochSecond();
      }
    } else if (!episodes.isEmpty()) {
      coverUrl = mediaService.resolveEpisodeCoverUrlForRss(appBaseUrl, episodes.get(0));
      if (!StringUtils.hasText(coverUrl)) {
        coverUrl = mediaService.getFallbackCoverUrl(episodes.get(0));
      }
    }
    if (!StringUtils.hasText(coverUrl)) {
      coverUrl = normalizeUrlProtocol(appBaseUrl) + "/pigeonpod.svg";
    }

    String language = null;
    if (config != null && StringUtils.hasText(config.getUnifiedFeedLanguage())) {
      language = config.getUnifiedFeedLanguage().trim();
    } else {
      language = resolveEffectiveLanguage(null);
    }

    SyndFeed feed = createFeed(feedTitle, appBaseUrl, "PigeonPod Unified Feed - All Episodes", language);
    feed.setEntries(buildEntries(episodes, appBaseUrl, null, false));
    return writeFeed(feed, coverUrl);
  }

  public String generatePlaylistRssFeed(String playlistId) throws MalformedURLException {
    Playlist playlist = playlistService.playlistDetail(playlistId);
    if (ObjectUtils.isEmpty(playlist)) {
      throw new BusinessException(
          messageSource.getMessage("playlist.not.found", new Object[]{playlistId},
              LocaleContextHolder.getLocale()));
    }

    List<Episode> episodes = episodeService.getVisibleCompletedEpisodesForPlaylist(playlist);
    String appBaseUrl = appBaseUrlResolver.requireBaseUrl();
    String playlistLink = IndividualVideoPlaylistSupport.isSingleVideoPlaylist(playlist)
        ? IndividualVideoPlaylistSupport.buildConsoleUrl(appBaseUrl, playlist.getId())
        : FeedSourceUrlBuilder.buildPlaylistUrl(
            playlist.getSource(), playlist.getId(), playlist.getOwnerId());
    String coverUrl = getCoverUrl(playlist, appBaseUrl);
    String language = resolveEffectiveLanguage(playlist);
    SyndFeed feed = createFeed(StringUtils.hasText(playlist.getCustomTitle()) ?
            playlist.getCustomTitle() : playlist.getTitle(),
        playlistLink,
        playlist.getDescription(),
        language);
    boolean withPlaylistSourcePrefix = "YOUTUBE".equalsIgnoreCase(playlist.getSource());
    feed.setEntries(buildEntries(episodes, appBaseUrl, playlist.getSource(), withPlaylistSourcePrefix));
    return writeFeed(feed, coverUrl);
  }

  private String resolveEpisodeSource(Episode episode) {
    if (episode != null && StringUtils.hasText(episode.getId()) && episode.getId().startsWith("BV")) {
      return "BILIBILI";
    }
    return "YOUTUBE";
  }

  private String resolveEffectiveLanguage(Feed feed) {
    if (feed != null && StringUtils.hasText(feed.getLanguage())) {
      return feed.getLanguage().trim();
    }
    if (feedDefaultsService != null) {
      try {
        FeedDefaults defaults = feedDefaultsService.getEffectiveFeedDefaults();
        if (defaults != null && StringUtils.hasText(defaults.getLanguage())) {
          return defaults.getLanguage().trim();
        }
      } catch (Exception e) {
        log.warn("[rss] failed to retrieve feed defaults for language: {}", e.getMessage());
      }
    }
    return DEFAULT_RSS_LANGUAGE;
  }

  private SyndFeed createFeed(String title, String link, String description, String language) {
    SyndFeed feed = new SyndFeedImpl();
    feed.setFeedType("rss_2.0");
    feed.setTitle(title);
    feed.setLink(link);
    feed.setDescription(description);
    if (StringUtils.hasText(language)) {
      feed.setLanguage(language.trim());
    }
    feed.setPublishedDate(new Date());

    FeedInformation feedInfo = new FeedInformationImpl();
    feedInfo.setAuthor(title);
    feedInfo.setBlock(true);
    feedInfo.setSummary(description);
    feedInfo.setCategories(Collections.singletonList(new Category(ITUNES_CATEGORY_TEXT)));
    feed.getModules().add(feedInfo);
    return feed;
  }

  private List<SyndEntry> buildEntries(List<Episode> episodes, String appBaseUrl, String source,
      boolean withPlaylistSourcePrefix) {
    List<SyndEntry> entries = new ArrayList<>();
    for (Episode episode : episodes) {
      if (episode == null || episode.getPublishedAt() == null) {
        continue;
      }

      String episodeSource = StringUtils.hasText(source) ? source : resolveEpisodeSource(episode);
      SyndEntry entry = new SyndEntryImpl();
      entry.setTitle(episode.getTitle());
      entry.setLink(FeedSourceUrlBuilder.buildEpisodeUrl(episodeSource, episode.getId()));
      entry.setPublishedDate(
          Date.from(episode.getPublishedAt().atZone(ZoneId.systemDefault()).toInstant()));

      SyndContent description = new SyndContentImpl();
      description.setType("text/html");
      String summary = buildEpisodeSummary(episode, episodeSource, withPlaylistSourcePrefix);
      description.setValue(summary.replace("\n", "<br/>"));
      entry.setDescription(description);

      try {
        String mediaFilePath = episode.getMediaFilePath();
        if (!StringUtils.hasText(mediaFilePath)) {
          continue;
        }

        SyndEnclosure enclosure = new SyndEnclosureImpl();
        String audioUrl = mediaService.resolveMediaUrlForRss(appBaseUrl, episode);
        if (!StringUtils.hasText(audioUrl)) {
          continue;
        }
        enclosure.setUrl(audioUrl);
        enclosure.setType(resolveEnclosureType(episode));
        long fileSize = mediaService.resolveMediaLengthForRss(episode);
        enclosure.setLength(fileSize);
        entry.setEnclosures(Collections.singletonList(enclosure));
      } catch (Exception e) {
        log.error("[rss] enclosure build failed: episodeId={} reason={}", episode.getId(),
            e.getMessage(), e);
        continue;
      }

      EntryInformation entryInfo = new EntryInformationImpl();
      entryInfo.setSummary(summary);
      entryInfo.setDuration(convertToRomeDuration(episode.getDuration()));
      String episodeCoverUrl = mediaService.resolveEpisodeCoverUrlForRss(appBaseUrl, episode);
      if (StringUtils.hasText(episodeCoverUrl)) {
        try {
          String normalizedUrl = normalizeUrlProtocol(episodeCoverUrl);
          entryInfo.setImage(new URL(normalizedUrl));
        } catch (MalformedURLException e) {
          log.warn("[rss] episode cover url invalid: episodeId={} url={} reason={}", episode.getId(),
              episodeCoverUrl, e.getMessage());
          String fallbackUrl = mediaService.getFallbackCoverUrl(episode);
          if (StringUtils.hasText(fallbackUrl) && !fallbackUrl.equals(episodeCoverUrl)) {
            try {
              entryInfo.setImage(new URL(normalizeUrlProtocol(fallbackUrl)));
            } catch (MalformedURLException ex) {
              log.warn("[rss] fallback episode cover url invalid: episodeId={} url={}", episode.getId(),
                  fallbackUrl);
            }
          }
        }
      }
      entry.getModules().add(entryInfo);

      // 添加 Podcasting 2.0 字幕标签
      addSubtitleElements(entry, episode, appBaseUrl);
      addChaptersElement(entry, episode, appBaseUrl);

      entries.add(entry);
    }
    return entries;
  }

  private String buildEpisodeSummary(Episode episode, String source, boolean withPlaylistSourcePrefix) {
    StringBuilder summaryBuilder = new StringBuilder();
    if (withPlaylistSourcePrefix) {
      summaryBuilder.append(buildPlaylistSourcePrefix(episode));
    }
    String description = episode == null ? null : episode.getDescription();
    if (description != null) {
      summaryBuilder.append(description);
    }
    String sourceVideoSuffix = buildSourceVideoSuffix(episode, source);
    if (!StringUtils.hasText(sourceVideoSuffix)) {
      return summaryBuilder.toString();
    }
    if (summaryBuilder.length() > 0) {
      summaryBuilder.append(StringUtils.hasText(description) ? "\n\n" : "\n");
    }
    summaryBuilder.append(sourceVideoSuffix);
    return summaryBuilder.toString();
  }

  private String buildPlaylistSourcePrefix(Episode episode) {
    if (episode == null || !StringUtils.hasText(episode.getSourceChannelName())) {
      return "";
    }
    String escapedName = HtmlUtils.htmlEscape(episode.getSourceChannelName().trim());
    if (!StringUtils.hasText(escapedName)) {
      return "";
    }
    if (!StringUtils.hasText(episode.getSourceChannelUrl())) {
      return "Source channel: " + escapedName + "\n";
    }
    String sourceChannelUrl = HtmlUtils.htmlEscape(episode.getSourceChannelUrl().trim());
    return "Source channel: <a href=\"" + sourceChannelUrl + "\">" + escapedName + "</a>\n";
  }

  private String buildSourceVideoSuffix(Episode episode, String source) {
    if (episode == null || !StringUtils.hasText(episode.getId())) {
      return "";
    }
    String sourceVideoUrl = FeedSourceUrlBuilder.buildEpisodeUrl(source, episode.getId());
    if (!StringUtils.hasText(sourceVideoUrl)) {
      return "";
    }
    String normalizedSourceVideoUrl = normalizeSourceVideoUrl(sourceVideoUrl);
    String sourceVideoDisplayText = buildSourceVideoDisplayText(normalizedSourceVideoUrl);
    String escapedUrl = HtmlUtils.htmlEscape(normalizedSourceVideoUrl);
    String escapedDisplayText = HtmlUtils.htmlEscape(sourceVideoDisplayText);
    return "Source video: <a href=\"" + escapedUrl + "\">" + escapedDisplayText + "</a>";
  }

  private String normalizeSourceVideoUrl(String sourceVideoUrl) {
    if (!StringUtils.hasText(sourceVideoUrl)) {
      return "";
    }
    String trimmedUrl = sourceVideoUrl.trim();
    try {
      URI uri = new URI(trimmedUrl);
      String host = uri.getHost();
      if (!StringUtils.hasText(host)) {
        return trimmedUrl;
      }
      String normalizedHost = host.toLowerCase(Locale.ROOT);
      if (normalizedHost.startsWith("www.")) {
        normalizedHost = normalizedHost.substring(4);
      }
      if (!"youtube.com".equals(normalizedHost) && !"m.youtube.com".equals(normalizedHost)) {
        return trimmedUrl;
      }
      if (!"/watch".equals(uri.getPath())) {
        return trimmedUrl;
      }

      String videoId = extractQueryParam(uri.getRawQuery());
      if (!StringUtils.hasText(videoId)) {
        return trimmedUrl;
      }
      return "https://youtu.be/" + videoId;
    } catch (URISyntaxException e) {
      return trimmedUrl;
    }
  }

  private String extractQueryParam(String rawQuery) {
    if (!StringUtils.hasText(rawQuery) || !StringUtils.hasText("v")) {
      return "";
    }
    String[] queryPairs = rawQuery.split("&");
    for (String queryPair : queryPairs) {
      if (!StringUtils.hasText(queryPair)) {
        continue;
      }
      int separatorIndex = queryPair.indexOf('=');
      String queryKey = separatorIndex >= 0 ? queryPair.substring(0, separatorIndex) : queryPair;
      if (!"v".equals(queryKey)) {
        continue;
      }
      String queryValue = separatorIndex >= 0 ? queryPair.substring(separatorIndex + 1) : "";
      return URLDecoder.decode(queryValue, StandardCharsets.UTF_8);
    }
    return "";
  }

  private String buildSourceVideoDisplayText(String sourceVideoUrl) {
    if (!StringUtils.hasText(sourceVideoUrl)) {
      return "";
    }
    String trimmedUrl = sourceVideoUrl.trim();
    if (trimmedUrl.startsWith("https://")) {
      return trimmedUrl.substring("https://".length());
    }
    if (trimmedUrl.startsWith("http://")) {
      return trimmedUrl.substring("http://".length());
    }
    return trimmedUrl;
  }

  /**
   * 为 RSS entry 添加 Podcasting 2.0 字幕标签
   *
   * @param entry   RSS entry
   * @param episode 节目信息
   */
  private void addSubtitleElements(SyndEntry entry, Episode episode, String appBaseUrl) {
    try {
      List<SubtitleInfo> subtitles = mediaService.getAvailableSubtitles(episode);
      if (subtitles.isEmpty()) {
        return;
      }

      List<Element> foreignMarkup = entry.getForeignMarkup();
      if (foreignMarkup == null) {
        foreignMarkup = new ArrayList<>();
        entry.setForeignMarkup(foreignMarkup);
      }

      for (SubtitleInfo subtitle : subtitles) {
        Element transcriptElement = new Element("transcript", PODCAST_NS);

        String subtitleUrl = mediaService.resolveSubtitleUrlForRss(appBaseUrl, episode, subtitle);
        if (!StringUtils.hasText(subtitleUrl)) {
          continue;
        }
        transcriptElement.setAttribute("url", subtitleUrl);

        String mimeType = subtitle.getFormat().equals("vtt") ? "text/vtt" : "application/x-subrip";
        transcriptElement.setAttribute("type", mimeType);
        transcriptElement.setAttribute("language", subtitle.getLanguage());
        transcriptElement.setAttribute("rel", "captions");

        foreignMarkup.add(transcriptElement);
        log.debug("[rss] transcript tag added: episodeId={} language={} format={}",
            episode.getId(), subtitle.getLanguage(), subtitle.getFormat());
      }
    } catch (Exception e) {
      log.warn("[rss] transcript tag add failed: episodeId={} reason={}", episode.getId(),
          e.getMessage(), e);
    }
  }

  /**
   * 为 RSS entry 添加 Podcasting 2.0 章节标签。
   *
   * @param entry   RSS entry
   * @param episode 节目信息
   */
  private void addChaptersElement(SyndEntry entry, Episode episode, String appBaseUrl) {
    try {
      String chapterUrl = mediaService.resolveChaptersUrlForRss(appBaseUrl, episode);
      if (!StringUtils.hasText(chapterUrl)) {
        return;
      }

      List<Element> foreignMarkup = entry.getForeignMarkup();
      if (foreignMarkup == null) {
        foreignMarkup = new ArrayList<>();
        entry.setForeignMarkup(foreignMarkup);
      }

      Element chaptersElement = new Element("chapters", PODCAST_NS);
      chaptersElement.setAttribute("url", chapterUrl);
      chaptersElement.setAttribute("type", "application/json");
      foreignMarkup.add(chaptersElement);
      log.debug("[rss] chapters tag added: episodeId={}", episode.getId());
    } catch (Exception e) {
      log.warn("[rss] chapters tag add failed: episodeId={} reason={}", episode.getId(),
          e.getMessage(), e);
    }
  }

  private String writeFeed(SyndFeed feed, String coverUrl) {
    try (StringWriter writer = new StringWriter()) {
      SyndFeedOutput output = new SyndFeedOutput();

      // 1. 不要直接 output 到 writer，而是先生成 JDOM Document 对象
      Document document = output.outputJDom(feed);

      // 2. 获取根节点 (<rss>)
      Element root = document.getRootElement();

      // 3. 【关键步骤】手动向根节点添加 Podcasting 2.0 的 Namespace 声明
      // 只要根节点有了这个声明，JDOM 在输出时就会自动移除子节点中多余的重复声明
      root.addNamespaceDeclaration(PODCAST_NS);

      // 4. 使用 JDOM 的输出工具将修改后的 Document 写出
      applyGlobalItunesTags(document, coverUrl);
      wrapItemDescriptionWithCdata(document);
      XMLOutputter xmlOutputter = new XMLOutputter(Format.getPrettyFormat());
      xmlOutputter.output(document, writer);

      return writer.toString();
    } catch (Exception e) {
      throw new RuntimeException(messageSource.getMessage("system.generate.rss.failed",
          null, LocaleContextHolder.getLocale()), e);
    }
  }

  /**
   * Resolves the enclosure MIME type from the media file extension.
   *
   * <p>Older downloads stored {@code audio/aac} for {@code .m4a} files, which describes a raw AAC
   * bitstream rather than the MPEG-4 container. Apple's podcast RSS specification expects
   * {@code audio/x-m4a} for M4A enclosures, so the file extension is authoritative here.
   */
  private String resolveEnclosureType(Episode episode) {
    String extension = MediaKeyUtil.extractExtension(episode.getMediaFilePath());
    return switch (extension) {
      case "m4a" -> "audio/x-m4a";
      case "mp4" -> "video/mp4";
      case "mp3" -> "audio/mpeg";
      case "webm" -> "video/webm";
      default -> StringUtils.hasText(episode.getMediaType())
          ? episode.getMediaType() : "audio/mpeg";
    };
  }

  private Duration convertToRomeDuration(String isoDuration) {
    if (isoDuration == null || isoDuration.isBlank()) {
      return new Duration();
    }
    try {
      // 1. 解析为 Java Duration
      java.time.Duration javaDuration = java.time.Duration.parse(isoDuration);
      // 2. 获取总毫秒数
      long millis = javaDuration.toMillis();
      // 3. 创建 ROME Duration
      return new Duration(millis);
    } catch (Exception e) {
      // 如果解析失败，返回一个0时长的对象并记录日志
      log.warn("[rss] duration parse failed: duration={}", isoDuration, e);
      return new Duration();
    }
  }

  private String getCoverUrl(Feed feed, String appBaseUrl) {
    String customCoverExt = feed.getCustomCoverExt();
    if (StringUtils.hasText(customCoverExt)) {
      String base = normalizeUrlProtocol(appBaseUrl);
      String coverUrl = base + "/media/feed/" + feed.getId() + "/cover";
      if (feed.getLastUpdatedAt() != null) {
        coverUrl += "?v=" + feed.getLastUpdatedAt().atZone(ZoneId.systemDefault()).toEpochSecond();
      }
      return coverUrl;
    }
    return feed.getCoverUrl();
  }

  private String normalizeUrlProtocol(String url) {
    if (!StringUtils.hasText(url)) {
      return url;
    }
    String normalized = url.trim();
    if (!normalized.startsWith("http://") && !normalized.startsWith("https://")) {
      return "http://" + normalized;
    }
    return normalized;
  }

  private void applyGlobalItunesTags(Document document, String coverUrl) {
    Element root = document.getRootElement();
    Element channel = root.getChild("channel");
    if (channel == null) {
      return;
    }

    root.addNamespaceDeclaration(ITUNES_NS);
    removeItunesOwner(channel);

    // Per RSS 2.0 and iTunes RSS spec, channel-level metadata MUST appear before <item> elements.
    // We insert itunes:explicit, itunes:category, and itunes:image at the position just before
    // the first <item> child so that validators and Apple Podcasts can discover them reliably.
    upsertItunesExplicit(channel);
    normalizeItunesCategory(channel);
    upsertItunesImage(channel, coverUrl);
  }

  private void removeItunesOwner(Element channel) {
    channel.removeChildren("owner", ITUNES_NS);
    channel.removeChildren("email", ITUNES_NS);
  }

  /**
   * Inserts or updates {@code <itunes:explicit>} in the channel element.
   *
   * <p>The element is placed immediately before the first {@code <item>} child so that
   * it appears in the channel metadata section of the feed, as required by Apple Podcasts.
   */
  private void upsertItunesExplicit(Element channel) {
    channel.removeChildren("explicit", ITUNES_NS);
    Element explicitElement = new Element("explicit", ITUNES_NS);
    explicitElement.setText(ITUNES_EXPLICIT_TEXT);
    insertBeforeFirstItem(channel, explicitElement);
  }

  /**
   * Replaces any existing {@code <itunes:category>} elements and inserts a canonical one
   * immediately before the first {@code <item>} child.
   */
  private void normalizeItunesCategory(Element channel) {
    channel.removeChildren("category", ITUNES_NS);
    Element categoryElement = new Element("category", ITUNES_NS);
    categoryElement.setAttribute("text", ITUNES_CATEGORY_TEXT);
    insertBeforeFirstItem(channel, categoryElement);
  }

  /**
   * Replaces any existing {@code <itunes:image>} and inserts the updated one immediately
   * before the first {@code <item>} child.
   */
  private void upsertItunesImage(Element channel, String coverUrl) {
    channel.removeChildren("image", ITUNES_NS);
    if (!StringUtils.hasText(coverUrl)) {
      return;
    }
    Element imageElement = new Element("image", ITUNES_NS);
    imageElement.setAttribute("href", coverUrl.trim());
    insertBeforeFirstItem(channel, imageElement);
  }

  /**
   * Inserts {@code element} into {@code channel} immediately before the first {@code <item>}
   * child. If no {@code <item>} is present the element is appended at the end.
   */
  private void insertBeforeFirstItem(Element channel, Element element) {
    List<Element> children = channel.getChildren();
    for (int i = 0; i < children.size(); i++) {
      if ("item".equals(children.get(i).getName())) {
        channel.addContent(i, element);
        return;
      }
    }
    // No <item> found — append at end (channel has no episodes yet)
    channel.addContent(element);
  }

  private void wrapItemDescriptionWithCdata(Document document) {
    Element root = document.getRootElement();
    Element channel = root.getChild("channel");
    if (channel == null) {
      return;
    }

    List<Element> itemElements = channel.getChildren("item");
    for (Element itemElement : itemElements) {
      Element descriptionElement = itemElement.getChild("description");
      if (descriptionElement == null) {
        continue;
      }

      String descriptionValue = descriptionElement.getText();
      if (descriptionValue == null) {
        descriptionValue = "";
      }

      descriptionElement.removeContent();
      descriptionElement.addContent(new CDATA(descriptionValue.replace("]]>", "]]&gt;")));
    }
  }
}
