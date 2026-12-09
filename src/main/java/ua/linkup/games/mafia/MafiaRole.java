package ua.linkup.games.mafia;

public enum MafiaRole {
    MAFIA("🔫 Мафія"),
    DOCTOR("💊 Лікар"),
    DETECTIVE("🕵️ Комісар"),
    CIVILIAN("👨‍🌾 Мирний житель");

    private final String emojiName;

    MafiaRole(String emojiName) {
        this.emojiName = emojiName;
    }

    public String getEmojiName() {
        return emojiName;
    }
}