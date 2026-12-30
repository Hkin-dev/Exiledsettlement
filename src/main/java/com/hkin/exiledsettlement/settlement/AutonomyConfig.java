package com.hkin.exiledsettlement.settlement;

import net.neoforged.neoforge.common.ModConfigSpec;

public final class AutonomyConfig {
    public static final ModConfigSpec SPEC;
    public static final ModConfigSpec.BooleanValue GENERATE;
    public static final ModConfigSpec.IntValue SLOTS, INTERVAL, POPULATION, SPACING;
    static {
        var b = new ModConfigSpec.Builder();
        GENERATE = b.comment("Survey newly generated overworld chunks for independent camps.")
                .define("generateSettlements", true);
        SPACING = b.comment("Candidate cell side in chunks. Minimum centre separation is 256 blocks.")
                .defineInRange("spacingChunks", 24, 20, 128);
        SLOTS = b.comment("Maximum autonomous towns kept ticking per dimension. Zero disables background tickets.")
                .defineInRange("backgroundTowns", 2, 0, 8);
        INTERVAL = b.comment("Game ticks per rotation. 6000 ticks = five minutes at 20 TPS.")
                .defineInRange("rotationTicks", 6000, 1200, 48000);
        POPULATION = b.comment("Stop automatic recruitment at this population. Housing and food are still required.")
                .defineInRange("recruitmentTarget", 24, 6, 256);
        SPEC = b.build();
    }
    private AutonomyConfig() {}
}
