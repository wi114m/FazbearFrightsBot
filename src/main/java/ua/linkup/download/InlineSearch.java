package ua.linkup.download;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.meta.api.methods.AnswerInlineQuery;
import org.telegram.telegrambots.meta.api.objects.inlinequery.InlineQuery;
import org.telegram.telegrambots.meta.api.objects.inlinequery.inputmessagecontent.InputTextMessageContent;
import org.telegram.telegrambots.meta.api.objects.inlinequery.result.InlineQueryResult;
import org.telegram.telegrambots.meta.api.objects.inlinequery.result.InlineQueryResultArticle;
import org.telegram.telegrambots.meta.api.objects.inlinequery.result.cached.InlineQueryResultCachedAudio;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import ua.linkup.core.Config;
import ua.linkup.core.Messages;
import ua.linkup.core.Tasks;
import ua.linkup.core.Telegram;
import ua.linkup.core.UserSettings;
import ua.linkup.storage.FileCacheDao;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * Inline mode: "@bot song name" in any chat. Tracks someone already downloaded are inserted
 * as real audio straight from Telegram's cache. Others are inserted as "🎵 Title — Artist"
 * with a button that opens the bot and sends the track there (t.me/bot?start=song_ID).
 * Telegram cannot turn a sent text message into audio later, and a bot cannot upload
 * a file during the few seconds an inline answer may take.
 */
public class InlineSearch {

    private static final Logger log = LoggerFactory.getLogger(InlineSearch.class);
    static final int MAX_RESULTS = 8;
    /** Deep-link payload that sends a YouTube track: "song_<videoId>". */
    public static final String SONG_PAYLOAD = "song_";

    private final Telegram tg;
    private final Tasks tasks;
    private final FileCacheDao cache;
    private final UserSettings settings;
    private final BooleanSupplier noPower;
    private final Function<String, List<YouTubeSong>> search;

    public InlineSearch(Telegram tg, Tasks tasks, FileCacheDao cache, UserSettings settings, BooleanSupplier noPower) {
        this(tg, tasks, cache, settings, noPower, YouTubeSearch::search);
    }

    InlineSearch(Telegram tg, Tasks tasks, FileCacheDao cache, UserSettings settings, BooleanSupplier noPower,
                 Function<String, List<YouTubeSong>> search) {
        this.tg = tg;
        this.tasks = tasks;
        this.cache = cache;
        this.settings = settings;
        this.noPower = noPower;
        this.search = search;
    }

    /** Answers in the background: a search takes a few seconds. */
    public void answer(InlineQuery query) {
        tasks.light(() -> {
            try {
                tg.bot().execute(build(query));
            } catch (Exception e) {
                log.warn("Inline answer failed: {}", e.getMessage()); // the user typed on: the query expired
            }
        });
    }

    AnswerInlineQuery build(InlineQuery query) {
        String lang = Messages.langOf(query.getFrom());
        String text = query.getQuery() == null ? "" : query.getQuery().trim();
        List<InlineQueryResult> results = new ArrayList<>();
        if (noPower.getAsBoolean()) {
            String notice = Messages.get(lang, "inline_no_power");
            results.add(article("power", notice, "", notice, null, null));
        } else if (text.length() >= 2) {
            String format = settings != null ? settings.audioFormat(query.getFrom().getId()) : UserSettings.DEFAULT_AUDIO;
            for (YouTubeSong song : search.apply(text)) {
                if (song.videoId == null || !song.videoId.matches("[\\w-]{6,20}")) continue;
                results.add(result(song, format, lang));
                if (results.size() == MAX_RESULTS) break;
            }
        }
        AnswerInlineQuery answer = new AnswerInlineQuery();
        answer.setInlineQueryId(query.getId());
        answer.setResults(results);
        answer.setCacheTime(results.isEmpty() ? 5 : 300);
        answer.setIsPersonal(true); // cached tracks depend on the user's audio format
        return answer;
    }

    private InlineQueryResult result(YouTubeSong song, String format, String lang) {
        FileCacheDao.CachedFile cached = cache != null ? cache.get(DownloadService.songKey(song.videoId, format)) : null;
        if (cached != null && "audio".equals(cached.kind())) {
            InlineQueryResultCachedAudio audio = new InlineQueryResultCachedAudio();
            audio.setId("a" + song.videoId);
            audio.setAudioFileId(cached.fileId());
            return audio;
        }
        String title = MusicHandler.cleanTitle(song.title);
        String author = MusicHandler.cleanTitle(song.author);
        InlineKeyboardMarkup listen = InlineKeyboardMarkup.builder()
                .keyboardRow(List.of(InlineKeyboardButton.builder()
                        .text(Messages.get(lang, "inline_listen"))
                        .url(deepLink(song.videoId))
                        .build()))
                .build();
        return article("l" + song.videoId, title, author, "🎵 " + title + (author.isEmpty() ? "" : " — " + author),
                "https://i.ytimg.com/vi/" + song.videoId + "/hqdefault.jpg", listen);
    }

    static String deepLink(String videoId) {
        return "https://t.me/" + Config.BOT_USERNAME + "?start=" + SONG_PAYLOAD + videoId;
    }

    private static InlineQueryResultArticle article(String id, String title, String description, String message,
                                                    String thumbnail, InlineKeyboardMarkup markup) {
        InlineQueryResultArticle a = new InlineQueryResultArticle();
        a.setId(id);
        a.setTitle(title.isEmpty() ? "🎵" : title);
        a.setDescription(description);
        InputTextMessageContent content = new InputTextMessageContent();
        content.setMessageText(message);
        a.setInputMessageContent(content);
        if (thumbnail != null) a.setThumbnailUrl(thumbnail);
        if (markup != null) a.setReplyMarkup(markup);
        return a;
    }
}
