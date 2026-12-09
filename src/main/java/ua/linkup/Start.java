package ua.linkup;

import org.telegram.telegrambots.meta.TelegramBotsApi;
import org.telegram.telegrambots.updatesreceivers.DefaultBotSession;
import ua.linkup.core.LinkUpBot;

/** Entry point: java -jar linkup-bot.jar (settings from env / .env, see .env.example). */
public class Start {
    public static void main(String[] args) throws Exception {
        TelegramBotsApi botsApi = new TelegramBotsApi(DefaultBotSession.class);
        LinkUpBot bot = new LinkUpBot();
        botsApi.registerBot(bot);
        bot.registerCommands();
        System.out.println("Bot started ✅");
    }
}
