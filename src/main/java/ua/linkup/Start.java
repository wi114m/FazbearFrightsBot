package ua.linkup;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.telegram.telegrambots.meta.TelegramBotsApi;
import org.telegram.telegrambots.updatesreceivers.DefaultBotSession;
import ua.linkup.core.Config;
import ua.linkup.core.LinkUpBot;
import ua.linkup.storage.Database;

/** Entry point: java -jar linkup-bot.jar (settings from env / .env, see .env.example). */
public class Start {

    private static final Logger log = LoggerFactory.getLogger(Start.class);
    public static void main(String[] args) throws Exception {
        TelegramBotsApi botsApi = new TelegramBotsApi(DefaultBotSession.class);
        Database db = new Database(Config.DB_PATH);
        LinkUpBot bot = new LinkUpBot(db);
        botsApi.registerBot(bot);
        bot.registerCommands();
        log.info("Bot started ✅");
    }
}
