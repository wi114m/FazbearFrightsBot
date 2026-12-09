package ua.linkup.power;

/** Power source right now; batteryPercent is null when there is no battery or it is unknown. */
public record PowerState(boolean onMains, Integer batteryPercent) {}
