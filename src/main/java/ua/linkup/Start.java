package ua.linkup;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.meta.TelegramBotsApi;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import org.telegram.telegrambots.meta.generics.BotSession;
import org.telegram.telegrambots.updatesreceivers.DefaultBotSession;
import ua.linkup.core.Config;
import ua.linkup.core.LinkUpBot;
import ua.linkup.storage.Database;

/** Entry point: java -jar linkup-bot.jar (settings from env / .env, see .env.example). */
public class Start {

    private static final Logger log = LoggerFactory.getLogger(Start.class);

    /** How long a stop (systemctl stop, Ctrl+C) waits for running downloads. */
    private static final long SHUTDOWN_WAIT_SECONDS = 30;

    public static void main(String[] args) throws Exception {
        Database db = new Database(Config.DB_PATH);
        LinkUpBot bot = new LinkUpBot(db);
        BotSession[] session = new BotSession[1];

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            log.info("Shutting down...");
            if (session[0] != null) session[0].stop(); // no new updates
            bot.shutdown(SHUTDOWN_WAIT_SECONDS);
            db.close();
            log.info("Bye");
        }, "shutdown"));

        session[0] = register(bot);
        bot.registerCommands();
        log.info("Bot started ✅");
    }

    /**
     * Registers the bot, retrying while Telegram is unreachable: after a power cut the server
     * often boots before the router has internet. A rejected token (401) is fatal: no retry.
     */
    private static BotSession register(LinkUpBot bot) throws Exception {
        TelegramBotsApi botsApi = new TelegramBotsApi(DefaultBotSession.class);
        long delaySeconds = 5;
        while (true) {
            try {
                return botsApi.registerBot(bot);
            } catch (Exception e) {
                if (isUnauthorized(e)) {
                    log.error("Telegram rejected BOT_TOKEN (401). Check the token in .env / environment.");
                    System.exit(2);
                }
                log.warn("Cannot reach Telegram ({}), retrying in {} s", rootMessage(e), delaySeconds);
                Thread.sleep(delaySeconds * 1000);
                delaySeconds = Math.min(delaySeconds * 2, 60);
            }
        }
    }

    private static boolean isUnauthorized(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof TelegramApiRequestException r && r.getErrorCode() != null && r.getErrorCode() == 401) return true;
        }
        return false;
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) t = t.getCause();
        return t.getClass().getSimpleName() + ": " + t.getMessage();
    }
}
