package ua.linkup.games.mafia;

public enum GamePhase {
    REGISTRATION, // Збір гравців
    NIGHT,        // Мафія, лікар і комісар роблять хід у ЛС
    DAY,          // Обговорення в топіку
    VOTING,       // Голосування, кого вигнати
    FINISHED      // Кінець гри
}