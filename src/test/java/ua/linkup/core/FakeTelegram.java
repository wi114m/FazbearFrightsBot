package ua.linkup.core;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Records what the bot would send instead of calling Telegram. */
public class FakeTelegram extends Telegram {
    public final List<String> sent = new CopyOnWriteArrayList<>();
    public final List<String> callbacks = new CopyOnWriteArrayList<>();

    public FakeTelegram() { super(null); }

    @Override public void send(long chatId, String text) { sent.add(text); }
    @Override public void send(long chatId, String text, String parseMode) { sent.add(text); }
    @Override public void sendToThread(long chatId, Integer threadId, String text) { sent.add(text); }
    @Override public Integer sendForId(long chatId, String text) { sent.add(text); return 1; }
    @Override public void deleteQuietly(long chatId, Integer messageId) {}
    @Override public void answerCallback(String callbackId, String text) { callbacks.add(text); }
}
