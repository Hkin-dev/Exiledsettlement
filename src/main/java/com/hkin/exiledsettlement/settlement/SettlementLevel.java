package com.hkin.exiledsettlement.settlement;

import org.jetbrains.annotations.Nullable;

import java.util.Locale;

public enum SettlementLevel {
    CAMP(12, 3, 32, 2),
    HAMLET(24, 6, 40, 4),
    VILLAGE(64, 10, 48, 6),
    TOWN(128, 14, 56, 9),
    CITY(256, Integer.MAX_VALUE, 64, 12);

    private final int populationCap;
    private final int buildingsForNextLevel;
    private final int migrantFoodCost;
    private final int boundaryRadiusChunks;

    SettlementLevel(int populationCap, int buildingsForNextLevel, int migrantFoodCost, int boundaryRadiusChunks) {
        this.populationCap = populationCap;
        this.buildingsForNextLevel = buildingsForNextLevel;
        this.migrantFoodCost = migrantFoodCost;
        this.boundaryRadiusChunks = boundaryRadiusChunks;
    }

    public int populationCap() {
        return populationCap;
    }

    public int buildingsForNextLevel() {
        return buildingsForNextLevel;
    }

    public int migrantFoodCost() {
        return migrantFoodCost;
    }

    public int boundaryRadiusChunks() {
        return boundaryRadiusChunks;
    }

    public int chunkLoadingLimit() {
        return switch (this) {
            case CAMP -> 9;
            case HAMLET -> 16;
            case VILLAGE -> 25;
            case TOWN -> 36;
            case CITY -> 49;
        };
    }

    @Nullable
    public SettlementLevel next() {
        return ordinal() + 1 < values().length ? values()[ordinal() + 1] : null;
    }

    public String serializedName() {
        return name().toLowerCase(Locale.ROOT);
    }

    public String translationKey() {
        return "settlement_level.exiledsettlement." + serializedName();
    }

    public static SettlementLevel fromSerializedName(String value) {
        for (SettlementLevel level : values()) {
            if (level.serializedName().equals(value)) return level;
        }
        return CAMP;
    }
}
