package ua.linkup.games.mafia;

public class MafiaPlayer {
    private long userId;
    private String name;
    private MafiaRole role;
    private boolean isAlive;

    public MafiaPlayer(long userId, String name) {
        this.userId = userId;
        this.name = name;
        this.isAlive = true; // При старті всі живі
    }

    // Гетери та сетери
    public long getUserId() { return userId; }
    public String getName() { return name; }

    public MafiaRole getRole() { return role; }
    public void setRole(MafiaRole role) { this.role = role; }

    public boolean isAlive() { return isAlive; }
    public void setAlive(boolean alive) { isAlive = alive; }
}