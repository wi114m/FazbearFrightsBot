package ua.linkup.media;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import ua.linkup.core.Config;
import ua.linkup.core.Tasks;
import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public class ImageUtils {

    private static final Logger log = LoggerFactory.getLogger(ImageUtils.class);

    // Шлях до бінарника нейромережі з конфігу (REALESRGAN_PATH)
    private static final String REAL_ESRGAN_PATH = Config.REALESRGAN_PATH;

    // --- МЕТОД 1: Покращення якості (Real-ESRGAN) ---
    public static void enhanceImage(File inputFile, File outputFile) throws IOException {
        if (REAL_ESRGAN_PATH.isEmpty() || !new File(REAL_ESRGAN_PATH).exists()) {
            throw new IOException("Real-ESRGAN executable not found! Please check the path.");
        }

        List<String> command = new ArrayList<>();
        command.add(new File(REAL_ESRGAN_PATH).getAbsolutePath());

        command.add("-i");
        command.add(inputFile.getAbsolutePath());

        command.add("-o");
        command.add(outputFile.getAbsolutePath());

        // Модель
        command.add("-n");
        command.add("realesrgan-x4plus");

        // Розмір плитки (щоб не було квадратів/артефактів на слабких GPU)
        command.add("-t");
        command.add("128");

        // Якщо все ще є проблеми, можна увімкнути режим CPU (розкоментуй):
        // command.add("-g");
        // command.add("-1");

        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectErrorStream(true);
            Process process = Tasks.start(pb);

            // Читаємо логи (обов'язково, щоб процес не завис)
            try (var reader = new java.io.BufferedReader(new java.io.InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    log.info("[Real-ESRGAN] " + line);
                }
            }

            int exitCode = process.waitFor();
            if (exitCode != 0) {
                throw new IOException("Real-ESRGAN failed. Exit code: " + exitCode);
            }

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Enhancement interrupted", e);
        }
    }

    // --- МЕТОД 2: "Розширення" (Blur Background Effect) ---
    // Робить фото квадратним, заповнюючи порожнечу розмитим фоном
    public static void expandWithBlur(File inputFile, File outputFile) throws IOException {
        BufferedImage original = ImageIO.read(inputFile);
        int originalWidth = original.getWidth();
        int originalHeight = original.getHeight();

        // Визначаємо розмір квадрата (беремо більшу сторону)
        int newSize = Math.max(originalWidth, originalHeight);

        // Створюємо нове пусте зображення
        BufferedImage expanded = new BufferedImage(newSize, newSize, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = expanded.createGraphics();

        // Налаштовуємо якість рендерингу
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);

        // 1. ФОН: Малюємо розтягнутий оригінал на весь квадрат
        g.drawImage(original, 0, 0, newSize, newSize, null);

        // 2. ЗАТЕМНЕННЯ: Накладаємо напівпрозорий чорний шар на фон
        // (0, 0, 0, 150) -> 150 це рівень прозорості (від 0 до 255)
        g.setColor(new Color(0, 0, 0, 150));
        g.fillRect(0, 0, newSize, newSize);

        // 3. ЦЕНТР: Малюємо оригінальне фото по центру
        int x = (newSize - originalWidth) / 2;
        int y = (newSize - originalHeight) / 2;
        g.drawImage(original, x, y, null);

        // 4. РАМКА: Додаємо тінь/рамку навколо оригіналу для краси
        g.setColor(new Color(255, 255, 255, 50)); // Легка біла рамка
        g.setStroke(new BasicStroke(4)); // Товщина рамки
        g.drawRect(x, y, originalWidth, originalHeight);

        g.dispose();

        // Зберігаємо результат
        ImageIO.write(expanded, "jpg", outputFile);
    }
}