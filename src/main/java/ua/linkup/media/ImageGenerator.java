package ua.linkup.media;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import ua.linkup.core.Config;
import ua.linkup.core.DownloadsCleaner;
import ua.linkup.core.Messages;
import ua.linkup.core.Tasks;
import ua.linkup.core.Telegram;
import ua.linkup.security.InputValidator;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.UUID;

/** /imagine: Stable Diffusion through gen.py. Off unless FEATURE_IMAGINE=true. */
public class ImageGenerator {

    private static final Logger log = LoggerFactory.getLogger(ImageGenerator.class);

    private final Telegram tg;
    private final Tasks tasks;
    private final File downloadsDir;

    public ImageGenerator(Telegram tg, Tasks tasks, File downloadsDir) {
        this.tg = tg;
        this.tasks = tasks;
        this.downloadsDir = downloadsDir;
    }

    /** Handles the full "/imagine ..." text. */
    public void handleCommand(long chatId, String text, String lang) {
        if (!Config.FEATURE_IMAGINE) {
            tg.send(chatId, "🛠 Генерація зображень тимчасово недоступна.");
            return;
        }
        String prompt = InputValidator.sanitizePrompt(text.replaceFirst("/imagine", ""));
        if (prompt == null) {
            tg.send(chatId, "⚠️ Будь ласка, додайте опис після команди.\nНаприклад: `/imagine кіт у космосі`");
            return;
        }
        generate(chatId, prompt, lang);
    }

    private void generate(long chatId, String prompt, String lang) {
        tg.send(chatId, Messages.get(lang, "gen_start"));

        tasks.heavy("imagine", chatId, lang, () -> {
            File resultFile = new File(downloadsDir, "gen_" + UUID.randomUUID() + ".png");
            try {
                // Аргументи: 1 - текст, 2 - шлях для збереження
                ProcessBuilder pb = new ProcessBuilder(Config.PYTHON_PATH, Config.GEN_SCRIPT_PATH,
                        prompt, resultFile.getAbsolutePath());
                pb.redirectErrorStream(true);
                Process process = Tasks.start(pb);

                try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        log.info("AI_LOG: " + line);
                    }
                }
                int exitCode = process.waitFor();

                if (exitCode == 0 && resultFile.exists()) {
                    tg.sendDocument(chatId, resultFile, Messages.get(lang, "gen_done") + "\nPrompt: " + prompt, lang);
                } else {
                    tg.send(chatId, Messages.get(lang, "gen_error") + " (Code: " + exitCode + ")");
                }
            } catch (Exception e) {
                log.error("Unexpected error", e);
                tg.send(chatId, "❌ Java Error: " + e.getMessage());
            } finally {
                DownloadsCleaner.deleteQuietly(resultFile);
            }
        });
    }
}
