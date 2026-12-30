package com.hkin.exiledsettlement.decoration;

import com.google.gson.*;
import com.hkin.exiledsettlement.building.BuildingType;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Frozen component versions and bounded planning parameters. */
public final class DecorationCatalog {
    public record Entry(String id, BuildingType type, int version, int family, int cost,int usageClearance) {
        public String translationKey() { return "decoration.exiledsettlement." + id; }
        public String displayName() { return NAMES_ZH.get(translationKey()).getAsString(); }
    }
    private record Version(BuildingType type, int version) {}
    private static final Map<Version, Entry> BY_VERSION = new HashMap<>();
    public static final Map<String, Entry> ENTRIES = new LinkedHashMap<>();
    private static final JsonObject NAMES_ZH;
    public static final int ATTEMPTS, PENDING_LIMIT, WOOD_RESERVE;
    static {
        try (var input = DecorationCatalog.class.getResourceAsStream("/data/exiledsettlement/decoration/catalog.json")) {
            if (input == null) throw new IllegalStateException("Missing decoration catalog");
            var root = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
            if (root.get("schema_version").getAsInt() != 1) throw new IllegalStateException("Decoration catalog version");
            ATTEMPTS = Math.clamp(root.get("attempts_per_cycle").getAsInt(), 1, 16);
            PENDING_LIMIT = Math.clamp(root.get("pending_limit").getAsInt(), 1, 8);
            WOOD_RESERVE = Math.clamp(root.get("wood_reserve").getAsInt(), 0, 1024);
            for (var element : root.getAsJsonArray("entries")) {
                var e = element.getAsJsonObject(); var id = e.get("id").getAsString();
                var entry = new Entry(id, BuildingType.fromSerializedName(e.get("type").getAsString()), e.get("version").getAsInt(), e.get("family").getAsInt(), e.get("cost").getAsInt(),e.has("usage_clearance")?Math.clamp(e.get("usage_clearance").getAsInt(),0,3):0);
                if (ENTRIES.put(id, entry) != null || BY_VERSION.put(new Version(entry.type(), entry.version()), entry) != null)
                    throw new IllegalStateException("Duplicate decoration " + id);
            }
        } catch (IOException e) { throw new IllegalStateException(e); }
        try (var in = DecorationCatalog.class.getResourceAsStream("/assets/exiledsettlement/lang/zh_cn.json")) {
            NAMES_ZH = JsonParser.parseReader(new InputStreamReader(Objects.requireNonNull(in), StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException e) { throw new IllegalStateException(e); }
    }
    public static Entry byVersion(BuildingType type, int version) { return BY_VERSION.get(new Version(type, version)); }
    public static String translationKey(BuildingType type, int version) {
        var entry = byVersion(type,version);
        return entry == null ? type.translationKey() : entry.translationKey();
    }
    private DecorationCatalog() { }
}
