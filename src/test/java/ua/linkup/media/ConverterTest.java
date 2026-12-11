package ua.linkup.media;

import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Document;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.Video;
import org.telegram.telegrambots.meta.api.objects.Voice;
import ua.linkup.core.FakeTelegram;
import ua.linkup.core.Messages;

import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ConverterTest {

    static Message message(String chatType) {
        Message m = new Message();
        m.setChat(new Chat(1L, chatType));
        m.setFrom(new User(1L, "Ann", false));
        return m;
    }

    static Video video(long size) {
        Video v = new Video();
        v.setFileId("F");
        v.setFileUniqueId("U");
        v.setFileSize(size);
        return v;
    }

    @Test
    void recognisesVideoVoiceAndVideoDocuments() {
        Message m = message("private");
        m.setVideo(video(1000));
        assertEquals("video", Converter.sourceOf(m).kind());

        Message voice = message("private");
        Voice v = new Voice();
        v.setFileId("V");
        v.setFileUniqueId("VU");
        voice.setVoice(v);
        assertEquals("voice", Converter.sourceOf(voice).kind());

        Message doc = message("private");
        Document d = new Document();
        d.setFileId("D");
        d.setFileUniqueId("DU");
        d.setMimeType("video/quicktime");
        doc.setDocument(d);
        assertEquals("video", Converter.sourceOf(doc).kind());

        Message pdf = message("private");
        Document p = new Document();
        p.setMimeType("application/pdf");
        pdf.setDocument(p);
        assertNull(Converter.sourceOf(pdf));
    }

    @Test
    void offersMenuInPrivateChatsOnlyAndRefusesHugeFiles() {
        FakeTelegram tg = new FakeTelegram() {
            @Override
            public org.telegram.telegrambots.meta.api.objects.Message sendWithMarkup(
                    long chatId, String text,
                    org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup markup) {
                sent.add(text);
                return null;
            }
        };
        Converter c = new Converter(tg, null, new File("."), null);

        Message group = message("supergroup");
        group.setVideo(video(1000));
        assertFalse(c.offer(group, "uk"), "no menu under every video in a group");

        Message ok = message("private");
        ok.setVideo(video(1000));
        assertTrue(c.offer(ok, "uk"));
        assertEquals(Messages.get("uk", "convert_menu_video"), tg.sent.get(0));

        Message huge = message("private");
        huge.setVideo(video(Converter.DOWNLOAD_LIMIT + 1));
        assertTrue(c.offer(huge, "uk"));
        assertEquals(Messages.get("uk", "convert_too_big"), tg.sent.get(1));
    }

    @Test
    void commandsKeepUserInputOutAndLimitLength() {
        File in = new File("in.mp4"), out = new File("out.mp4");
        List<String> gif = FfmpegCommands.gif(in, out);
        assertTrue(gif.contains("-an"), "GIFs are silent");
        assertEquals(String.valueOf(FfmpegCommands.GIF_MAX_SECONDS), gif.get(gif.indexOf("-t") + 1));
        assertEquals(out.getAbsolutePath(), gif.get(gif.size() - 1));
        assertEquals(in.getAbsolutePath(), gif.get(gif.indexOf("-i") + 1));

        List<String> note = FfmpegCommands.videoNote(in, out);
        assertEquals(String.valueOf(FfmpegCommands.NOTE_MAX_SECONDS), note.get(note.indexOf("-t") + 1));
        assertTrue(note.stream().anyMatch(a -> a.contains("crop=") && a.contains("384:384")), note.toString());

        assertTrue(FfmpegCommands.mp3(in, out).contains("libmp3lame"));
    }

    @Test
    void gifButtonUnderADownloadedVideoUsesThatVideo() {
        FakeTelegram tg = new FakeTelegram();
        Converter converter = new Converter(tg, null, new java.io.File("unused"), null);
        org.telegram.telegrambots.meta.api.objects.CallbackQuery cb = new org.telegram.telegrambots.meta.api.objects.CallbackQuery();
        cb.setId("1");
        cb.setData(Converter.GIF_FROM_MESSAGE);
        org.telegram.telegrambots.meta.api.objects.Message m = new org.telegram.telegrambots.meta.api.objects.Message();
        m.setChat(new org.telegram.telegrambots.meta.api.objects.Chat(5L, "private"));
        cb.setMessage(m);

        assertTrue(converter.handleCallback(cb, "en"));
        assertEquals(ua.linkup.core.Messages.get("en", "callback_expired"), tg.callbacks.get(0), "no video in the message");

        org.telegram.telegrambots.meta.api.objects.Video video = new org.telegram.telegrambots.meta.api.objects.Video();
        video.setFileId("F");
        video.setFileUniqueId("U");
        video.setFileSize(Converter.DOWNLOAD_LIMIT + 1);
        m.setVideo(video);
        assertTrue(converter.handleCallback(cb, "uk"));
        assertEquals(ua.linkup.core.Messages.get("uk", "gif_too_big"), tg.callbacks.get(1));
        assertTrue(Converter.GIF_FROM_MESSAGE.length() <= 64);
    }
}
