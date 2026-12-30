package com.hkin.exiledsettlement.blueprint;

import com.hkin.exiledsettlement.building.BuildingType;
import com.hkin.exiledsettlement.building.WarehouseCrafting;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

import java.util.Map;
import java.util.WeakHashMap;

/** Historic orders keep their input mapping. New orders use the reviewed price book. */
public final class PrimaryMaterials {
    private PrimaryMaterials() {}
    private static final java.util.regex.Pattern MASONRY = java.util.regex.Pattern.compile(
            "stone|slate|brick|andesite|diorite|granite|tuff|basalt|quartz|sand|glass|clay|terracotta|concrete|furnace|dirt|grass_block|gravel|mud|copper|iron|cauldron|anvil|obsidian|hopper");
    public static final int CURRENT=2;
    private static final Map<BuildingBlueprintTemplate, BuildingBlueprintTemplate> LEGACY = new WeakHashMap<>();
    private static final Map<BuildingBlueprintTemplate, BuildingBlueprintTemplate> CURRENT_TEMPLATES = new WeakHashMap<>();

    public static int readVersion(net.minecraft.nbt.CompoundTag tag) {
        if (!tag.contains("ConstructionPrice")) return 0;
        if (!tag.contains("ConstructionPrice",net.minecraft.nbt.Tag.TAG_INT))
            throw new IllegalArgumentException("Malformed construction price");
        return version(tag.getInt("ConstructionPrice"));
    }
    public static int version(int version) {
        if (version<0 || version>CURRENT) throw new IllegalArgumentException("Unsupported construction price "+version);
        return version;
    }
    static int forOrder(BuildingType type,int template) {
        if (!supported(type)) return 0;
        if (ConstructionPrices.reviewed(type,template)) return CURRENT;
        // Existing blueprint items can still refer to a historical shape.
        if (template<BlueprintTemplates.currentTemplateVersion(type)) return 1;
        throw new IllegalArgumentException("Unreviewed building specification " + type + "/" + template);
    }

    public static boolean supported(BuildingType type) {
        return switch (type) {
            case WAGON, STARTER_CAMP, CITY_WALL, CITY_GATE, LAMP_SMALL, LAMP_ARM, LAMP_DOUBLE,
                    BENCH, FLOWERBED, SIGNPOST, WELL, WOODSHED -> false;
            default -> true;
        };
    }

    public static BuildingBlueprintTemplate apply(boolean enabled, BuildingBlueprintTemplate base) {
        return apply(enabled?forOrder(base.type(),BlueprintTemplates.currentTemplateVersion(base.type())):0,base);
    }

    public static BuildingBlueprintTemplate apply(int price, BuildingBlueprintTemplate base) {
        if (version(price)==0 || !supported(base.type())) return base;
        if (base.constructionPrice()==price) return base;
        if (base.primaryMaterials()) throw new IllegalArgumentException("Cannot reprice a paid template");
        var cache=price==1 ? LEGACY : CURRENT_TEMPLATES;
        synchronized (cache) {
            return cache.computeIfAbsent(base, template->new BuildingBlueprintTemplate(template,price));
        }
    }

    static java.util.List<BlueprintPlacement> allocate(BuildingType type,int price,java.util.List<BlueprintPlacement> layout) {
        return switch(version(price)) {
            case 1 -> layout.stream().map(p->legacyPrice(type,p)).toList();
            case CURRENT -> ConstructionPrices.allocate(type,layout);
            default -> java.util.List.copyOf(layout);
        };
    }

    public static Item mineStep(int price, Item part) {
        return switch(version(price)) {
            case 1 -> legacyInput(BuildingType.MINE,part);
            case CURRENT -> ConstructionPrices.mineStep(part);
            default -> part;
        };
    }

    private static BlueprintPlacement legacyPrice(BuildingType type, BlueprintPlacement p) {
        if (p.material() == null) return p;
        if (p.mode() == BlueprintPlacementMode.FARM_WATER || p.state().is(net.minecraft.world.level.block.Blocks.WATER))
            return new BlueprintPlacement(p.position(), p.state(), Items.COBBLESTONE, p.mode());
        return new BlueprintPlacement(p.position(), p.state(), legacyInput(type, p.material()), p.mode(), 1, true);
    }

    /** Frozen v1 mapping. It is never consulted for a current specification. */
    private static Item legacyInput(BuildingType type, Item part) {
        String id = BuiltInRegistries.ITEM.getKey(part).getPath();
        Item input = id.endsWith("_log") || id.endsWith("_wood") || id.endsWith("_stem") || id.endsWith("_hyphae")
                ? Items.OAK_LOG : Items.OAK_PLANKS;
        if (type == BuildingType.BRICK_KILN && id.startsWith("brick")) input = Items.BRICKS;
        else if ((type == BuildingType.TOOL_WORKSHOP || type == BuildingType.SAWMILL)
                && (id.startsWith("iron_") || id.contains("anvil") || id.equals("stonecutter"))) input = Items.IRON_INGOT;
        else if (MASONRY.matcher(id).find())
            input = Items.COBBLESTONE;
        return input;
    }

    /** Combine the timber bill only for display, starter budgets and one-shot administrative payment.
     * Order costing uses real warehouse recipes and leaves spare boards in storage. */
    static Map<Item,Integer> bill(Map<Item,Integer> items, boolean enabled) {
        if (enabled) {
            int boards = items.getOrDefault(Items.OAK_PLANKS,0);
            if (boards > 0) {
                items.remove(Items.OAK_PLANKS);
                items.merge(Items.OAK_LOG, (boards+3)/4, Integer::sum);
            }
        }
        return java.util.Collections.unmodifiableMap(items);
    }

    public static Map<Item,Integer> display(Map<Item,Integer> items, boolean enabled) {
        return enabled && items.containsKey(Items.OAK_PLANKS)
                ? bill(new java.util.LinkedHashMap<>(items), true) : items;
    }

    public static boolean matches(Item input, Item actual) {
        return actual == input || ((input == Items.OAK_LOG || input == Items.COBBLESTONE)
                && WarehouseCrafting.interchangeableItems(input).contains(actual));
    }
}
