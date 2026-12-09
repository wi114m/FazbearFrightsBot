package ua.linkup.games.mafia;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledFuture;

public class MafiaSession {
    private long chatId; // ID групи
    private int threadId; // ID гілки (топіку)
    private GamePhase phase;
    private List<MafiaPlayer> players;
    private Integer registrationMessageId; // ID повідомлення реєстрації (щоб його оновлювати)
    private int timeLeft; // Час, що залишився (в секундах)
    private ScheduledFuture<?> currentTimer;

    public MafiaSession(long chatId, int threadId) {
        this.chatId = chatId;
        this.threadId = threadId;
        this.phase = GamePhase.REGISTRATION;
        this.players = new ArrayList<>();
    }

    // Додавання гравця
    public void addPlayer(MafiaPlayer player) {
        players.add(player);
    }

    // Перевірка, чи гравець вже є у списку
    public boolean hasPlayer(long userId) {
        return players.stream().anyMatch(p -> p.getUserId() == userId);
    }

    // Гетери та сетери
    public List<MafiaPlayer> getPlayers() { return players; }

    public GamePhase getPhase() { return phase; }
    public void setPhase(GamePhase phase) { this.phase = phase; }

    public Integer getRegistrationMessageId() { return registrationMessageId; }
    public void setRegistrationMessageId(Integer registrationMessageId) { this.registrationMessageId = registrationMessageId; }

    public long getChatId() { return chatId; }
    public int getThreadId() { return threadId; }

    public int getTimeLeft() { return timeLeft; }
    public void setTimeLeft(int timeLeft) { this.timeLeft = timeLeft; }

    public void setCurrentTimer(ScheduledFuture<?> currentTimer) { this.currentTimer = currentTimer; }

    // Метод для безпечної зупинки таймера
    public void stopTimer() {
        if (currentTimer != null && !currentTimer.isCancelled()) {
            currentTimer.cancel(false);
        }
    }
}