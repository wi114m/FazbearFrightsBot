package ua.linkup.media;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.telegram.telegrambots.meta.api.methods.send.SendSticker;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.api.objects.PhotoSize;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import ua.linkup.core.Config;
import ua.linkup.core.DownloadsCleaner;
import ua.linkup.core.Messages;
import ua.linkup.core.Tasks;
import ua.linkup.core.Telegram;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Photo menu and the tools behind it: upscale (Real-ESRGAN), background removal (rembg)
 * and stickers (rembg + ffmpeg -> 512px WebP). Buttons of disabled features are hidden.
 */
public class PhotoTools {

    private static final Logger log = LoggerFactory.getLogger(PhotoTools.class);

    private final Telegram tg;
    private final Tasks tasks;
    private final File downloadsDir;
    /** chatId -> file_id of the last photo sent there. */
    private final Map<Long, String> currentPhoto = new ConcurrentHashMap<>();

    public PhotoTools(Telegram tg, Tasks tasks, File downloadsDir) {
        this.tg = tg;
        this.tasks = tasks;
        this.downloadsDir = downloadsDir;
    }

    public void showMenu(long chatId, List<PhotoSize> photos, String lang) {
        currentPhoto.put(chatId, photos.get(photos.size() - 1).getFileId());

        var markupBuilder = InlineKeyboardMarkup.builder();
        if (Config.FEATURE_UPSCALE) {
            markupBuilder.keyboardRow(Collections.singletonList(
                    InlineKeyboardButton.builder().text(Messages.get(lang, "btn_enhance")).callbackData("IMG_ENHANCE").build()));
        }
        markupBuilder.keyboardRow(Collections.singletonList(
                InlineKeyboardButton.builder().text(Messages.get(lang, "btn_resize")).callbackData("IMG_RESIZE").build()));
        if (Config.FEATURE_REMOVE_BG) {
            markupBuilder.keyboardRow(Collections.singletonList(
                    InlineKeyboardButton.builder().text(Messages.get(lang, "btn_remove_bg")).callbackData("IMG_REMOVE_BG").build()));
            // Стікер теж потребує rembg
            markupBuilder.keyboardRow(Collections.singletonList(
                    InlineKeyboardButton.builder().text(Messages.get(lang, "btn_sticker")).callbackData("IMG_STICKER").build()));
        }
        tg.sendWithMarkup(chatId, Messages.get(lang, "photo_menu"), markupBuilder.build());
    }

    /** True if the callback is a photo-menu button (IMG_*); then it is handled here. */
    public boolean handleCallback(CallbackQuery callback, String lang) {
        String data = callback.getData();
        if (data == null || !data.startsWith("IMG_")) return false;
        long chatId = callback.getMessage().getChatId();
        Integer menuId = callback.getMessage().getMessageId();
        String callbackId = callback.getId();

        switch (data) {
            case "IMG_ENHANCE" -> {
                if (!Config.FEATURE_UPSCALE) tg.answerCallback(callbackId, Messages.get(lang, "coming_soon"));
                else enhance(chatId, callbackId, lang, menuId);
            }
            case "IMG_REMOVE_BG" -> {
                if (!Config.FEATURE_REMOVE_BG) tg.answerCallback(callbackId, Messages.get(lang, "coming_soon"));
                else removeBackground(chatId, callbackId, lang, menuId);
            }
            case "IMG_STICKER" -> {
                if (!Config.FEATURE_REMOVE_BG) tg.answerCallback(callbackId, Messages.get(lang, "coming_soon"));
                else createSticker(chatId, callbackId, lang, menuId);
            }
            default -> tg.answerCallback(callbackId, Messages.get(lang, "coming_soon")); // IMG_RESIZE
        }
        return true;
    }

    /** file_id of the chat's current photo, or null after telling the user it expired. */
    private String photoOrExpired(long chatId, String lang, Integer menuId) {
        String fileId = currentPhoto.get(chatId);
        if (fileId == null) {
            tg.send(chatId, Messages.get(lang, "photo_expired"));
            tg.deleteQuietly(chatId, menuId);
        }
        return fileId;
    }

    // --- Покращення якості (Real-ESRGAN) ---
    private void enhance(long chatId, String callbackId, String lang, Integer menuId) {
        String fileId = photoOrExpired(chatId, lang, menuId);
        if (fileId == null) return;
        tg.answerCallback(callbackId, Messages.get(lang, "ai_toast"));
        Integer statusId = tg.sendForId(chatId, Messages.get(lang, "ai_processing"));

        tasks.heavy("upscale", chatId, lang, () -> {
            try {
                File downloadedFile = tg.downloadPhoto(fileId, downloadsDir);
                if (downloadedFile == null) return;
                File resultFile = new File(downloadsDir, "enhanced_" + UUID.randomUUID() + ".jpg");

                ImageUtils.enhanceImage(downloadedFile, resultFile);

                if (resultFile.exists()) {
                    tg.sendDocument(chatId, resultFile, Messages.get(lang, "ai_caption"), lang);
                    DownloadsCleaner.deleteQuietly(downloadedFile);
                    DownloadsCleaner.deleteQuietly(resultFile);
                    tg.deleteQuietly(chatId, menuId);
                    tg.deleteQuietly(chatId, statusId);
                }
            } catch (Exception e) {
                log.error("Unexpected error", e);
                tg.send(chatId, Messages.format(lang, "ai_error", e.getMessage()));
                tg.deleteQuietly(chatId, statusId);
            }
        });
    }

    // --- Видалення фону (rembg) ---
    private void removeBackground(long chatId, String callbackId, String lang, Integer menuId) {
        String fileId = photoOrExpired(chatId, lang, menuId);
        if (fileId == null) return;
        tg.answerCallback(callbackId, Messages.get(lang, "ai_toast"));
        Integer statusId = tg.sendForId(chatId, Messages.format(lang, "bg_processing", "[░░░░░░░░░░] 0%"));
        if (statusId == null) return;

        tasks.heavy("remove-bg", chatId, lang, () -> {
            AtomicBoolean processing = new AtomicBoolean(true);

            // --- Анімація прогресу: rembg не повідомляє відсотки, тож рахуємо до 90% ---
            Thread progressThread = new Thread(() -> {
                int percent = 0;
                while (processing.get() && percent < 90) {
                    try {
                        Thread.sleep(1000);
                        percent += 5;
                        int filled = percent / 10;
                        String bar = "█".repeat(filled) + "░".repeat(10 - filled);
                        if (processing.get()) {
                            tg.editQuietly(chatId, statusId, Messages.format(lang, "bg_processing", "[" + bar + "] " + percent + "%"));
                        }
                    } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                }
            }, "remove-bg-progress");
            progressThread.start();

            try {
                File downloadedFile = tg.downloadPhoto(fileId, downloadsDir);
                if (downloadedFile == null) { processing.set(false); return; }
                File resultFile = new File(downloadsDir, "nobg_" + UUID.randomUUID() + ".png");

                ProcessBuilder pb = new ProcessBuilder(Config.REMBG_PATH, "i",
                        downloadedFile.getAbsolutePath(), resultFile.getAbsolutePath());
                pb.redirectErrorStream(true);
                Process process = Tasks.start(pb);

                StringBuilder outputLog = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        outputLog.append(line).append("\n");
                        log.info("REMBG LOG: " + line);
                    }
                }
                int exitCode = process.waitFor();
                processing.set(false);

                if (exitCode == 0 && resultFile.exists()) {
                    tg.editQuietly(chatId, statusId, Messages.format(lang, "bg_processing", "[██████████] 100%"));
                    tg.sendDocument(chatId, resultFile, Messages.get(lang, "bg_caption"), lang);
                    DownloadsCleaner.deleteQuietly(downloadedFile);
                    DownloadsCleaner.deleteQuietly(resultFile);
                    tg.deleteQuietly(chatId, menuId);
                    tg.deleteQuietly(chatId, statusId);
                } else {
                    String errorMsg = outputLog.toString();
                    if (errorMsg.length() > 300) errorMsg = errorMsg.substring(0, 300) + "...";
                    tg.send(chatId, "❌ Error (Code " + exitCode + "):\n" + errorMsg);
                    tg.deleteQuietly(chatId, statusId);
                    DownloadsCleaner.deleteQuietly(downloadedFile);
                }
            } catch (Exception e) {
                processing.set(false);
                log.error("Unexpected error", e);
                tg.send(chatId, "❌ Java Error: " + e.getMessage());
                tg.deleteQuietly(chatId, statusId);
            }
        });
    }

    // --- Стікер: rembg + ffmpeg -> WebP 512px ---
    private void createSticker(long chatId, String callbackId, String lang, Integer menuId) {
        String fileId = photoOrExpired(chatId, lang, menuId);
        if (fileId == null) return;
        tg.answerCallback(callbackId, Messages.get(lang, "ai_toast"));
        Integer statusId = tg.sendForId(chatId, Messages.format(lang, "sticker_processing", "0%"));
        if (statusId == null) return;

        tasks.heavy("sticker", chatId, lang, () -> {
            File downloadedFile = null, noBgFile = null, stickerFile = null;
            try {
                downloadedFile = tg.downloadPhoto(fileId, downloadsDir);
                if (downloadedFile == null) return;
                noBgFile = new File(downloadsDir, "temp_nobg_" + UUID.randomUUID() + ".png");
                stickerFile = new File(downloadsDir, "sticker_" + UUID.randomUUID() + ".webp");

                tg.editQuietly(chatId, statusId, Messages.format(lang, "sticker_processing", "30% (Removing BG...)"));

                // stdout/stderr rembg ніхто не читає, тож у DISCARD: інакше повний буфер підвісить процес
                Process pRembg = Tasks.start(new ProcessBuilder(Config.REMBG_PATH, "i",
                        downloadedFile.getAbsolutePath(), noBgFile.getAbsolutePath())
                        .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD));
                pRembg.waitFor();

                if (!noBgFile.exists()) {
                    tg.send(chatId, "❌ Error removing background for sticker.");
                    tg.deleteQuietly(chatId, statusId);
                    return;
                }

                tg.editQuietly(chatId, statusId, Messages.format(lang, "sticker_processing", "70% (Converting...)"));

                // Вимога Telegram: одна сторона 512px, інша <= 512px, формат WebP
                Process pFfmpeg = Tasks.start(new ProcessBuilder(
                        Config.FFMPEG_PATH,
                        "-i", noBgFile.getAbsolutePath(),
                        "-vf", "scale='if(gt(iw,ih),512,-1)':'if(gt(iw,ih),-1,512)'",
                        "-c:v", "libwebp",
                        "-quality", "75",
                        "-compression_level", "6",
                        "-loop", "0",
                        stickerFile.getAbsolutePath())
                        .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD));
                pFfmpeg.waitFor();

                if (stickerFile.exists()) {
                    tg.editQuietly(chatId, statusId, Messages.format(lang, "sticker_processing", "100%"));
                    tg.bot().execute(SendSticker.builder()
                            .chatId(String.valueOf(chatId))
                            .sticker(new InputFile(stickerFile))
                            .build());
                    tg.deleteQuietly(chatId, menuId);
                    tg.deleteQuietly(chatId, statusId);
                } else {
                    tg.send(chatId, "❌ Error creating webp file.");
                    tg.deleteQuietly(chatId, statusId);
                }
            } catch (Exception e) {
                log.error("Unexpected error", e);
                tg.send(chatId, "❌ Error: " + e.getMessage());
                tg.deleteQuietly(chatId, statusId);
            } finally {
                DownloadsCleaner.deleteQuietly(downloadedFile);
                DownloadsCleaner.deleteQuietly(noBgFile);
                DownloadsCleaner.deleteQuietly(stickerFile);
            }
        });
    }
}
