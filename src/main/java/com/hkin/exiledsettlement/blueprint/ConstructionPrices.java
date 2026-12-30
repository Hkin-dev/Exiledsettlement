package com.hkin.exiledsettlement.blueprint;

import com.google.gson.Gson;
import com.hkin.exiledsettlement.building.BuildingType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * A price version is an economic contract. Installations retain the template's
 * actual block states and order. Allocate whole inputs on the intact layout
 * once, before any existing-world checks or worker assignments.
 */
final class ConstructionPrices {
    private ConstructionPrices() {}
    private record Group(String input, List<String> parts) {}
    private record Plan(int template, boolean field, Map<String,Integer> units) {}
    private record Book(int version, Map<String,Group> groups, Map<String,Map<String,String>> overrides,
                        Set<String> fields, Set<String> mine, Map<String,Plan> buildings) {}
    private static final Book BOOK = load();
    private static final Map<Item,String> PARTS = new IdentityHashMap<>();
    private static final Map<String,Item> INPUTS = new HashMap<>();
    private static Book load() {
        try (var stream = ConstructionPrices.class.getResourceAsStream("/data/exiledsettlement/construction/prices_v2.json")) {
            if (stream==null) throw new IllegalStateException("Missing construction price book");
            var book = new Gson().fromJson(new InputStreamReader(stream, StandardCharsets.UTF_8), Book.class);
            if (book.version()!=2) throw new IllegalStateException("Construction price book version mismatch");
            return book;
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }
    private static Item item(String name) {
        var key = ResourceLocation.withDefaultNamespace(name);
        return BuiltInRegistries.ITEM.getOptional(key).filter(i->i!=Items.AIR)
                .orElseThrow(()->new IllegalStateException("Missing priced item " + name));
    }
    static {
        BOOK.groups.forEach((id,group)->{
            var input = item(group.input);
            if (input!=Items.OAK_LOG && input!=Items.OAK_PLANKS && input!=Items.COBBLESTONE
                    && input!=Items.BRICKS && input!=Items.IRON_INGOT) throw new IllegalStateException("Unknown input " + input);
            INPUTS.put(id,input);
            for (var part : group.parts) if (PARTS.put(item(part),id)!=null)
                throw new IllegalStateException("Duplicate construction group for " + part);
        });
        BOOK.overrides.forEach((type,changes)->changes.forEach((name,id)->{
            if (!BOOK.buildings.containsKey(type) || !PARTS.containsKey(item(name)) || !INPUTS.containsKey(id))
                throw new IllegalStateException("Invalid group override " + type + "/" + name + "/" + id);
        }));
        for (var type : BuildingType.values()) if (PrimaryMaterials.supported(type)) {
            var p = plan(type);
            if (p.field!=type.isDynamicArea() || p.field!=(p.units==null))
                throw new IllegalStateException("Invalid specification for " + type);
            if (!p.field) p.units.forEach((id,count)->{
                if (count<=0 || !INPUTS.containsKey(id)) throw new IllegalStateException("Invalid budget " + type + "/" + id);
            });
        }
    }
    private static Plan plan(BuildingType type) {
        return Objects.requireNonNull(BOOK.buildings.get(type.name()),"Missing construction price for " + type);
    }
    static boolean reviewed(BuildingType type,int template) { return plan(type).template==template; }
    private static String group(BuildingType type, Item part, Object where) {
        var id = PARTS.get(part);
        var key = BuiltInRegistries.ITEM.getKey(part);
        if (id==null) throw new IllegalArgumentException("No cost group for " + type + " at " + where + " (" + key + ")");
        return BOOK.overrides.getOrDefault(type.name(),Map.of()).getOrDefault(key.getPath(),id);
    }
    static Item mineStep(Item part) {
        var id = group(BuildingType.MINE,part,"expansion");
        if (!BOOK.mine.contains(BuiltInRegistries.ITEM.getKey(part).getPath()))
            throw new IllegalArgumentException("No expansion price for " + part);
        return INPUTS.get(id);
    }
    static List<BlueprintPlacement> allocate(BuildingType type,List<BlueprintPlacement> layout) {
        var plan=plan(type);
        var output=new ArrayList<>(layout);
        var members=new LinkedHashMap<String,List<Integer>>();
        for (int i=0;i<layout.size();i++) {
            var p=layout.get(i);
            if (p.material()==null) continue; // secondary bed/door, clearance or tilling
            var id=group(type,p.material(),p.position());
            if (plan.field) {
                // Fence lengths, gates, irrigation, paths and shed units vary
                // with the selected rectangle and direction. Only surveyed
                // functional modules participate in variable-area pricing.
                if (!BOOK.fields.contains(BuiltInRegistries.ITEM.getKey(p.material()).getPath()))
                    throw new IllegalArgumentException("Unpriced field part " + type + " at " + p.position() + " " + p.material());
                output.set(i,install(p,INPUTS.get(id),1));
            } else {
                if (!plan.units.containsKey(id))
                    throw new IllegalArgumentException("Unbudgeted group " + type + "/" + id + " at " + p.position() + " " + p.material());
                members.computeIfAbsent(id,ignored->new ArrayList<>()).add(i);
            }
        }
        if (!plan.field) plan.units.forEach((id,budget)->{
            var list=members.get(id);
            if (list==null) throw new IllegalArgumentException("Budget has no owner " + type + "/" + id);
            // Coordinates, never the builder, discovery order, or the remaining
            // work mask, define which unit belongs to which position.
            if (budget!=list.size()) list.sort(Comparator.comparing(i->layout.get(i).position()));
            int charged=0;
            for (int k=0;k<list.size();k++) {
                int end=(int)((long)(k+1)*budget/list.size());
                int index=list.get(k);
                output.set(index,install(layout.get(index),INPUTS.get(id),end-charged));
                charged=end;
            }
        });
        return List.copyOf(output);
    }
    private static BlueprintPlacement install(BlueprintPlacement p,Item input,int count) {
        if (p.mode()==BlueprintPlacementMode.FARM_WATER || p.state().is(Blocks.WATER))
            return new BlueprintPlacement(p.position(),p.state(),Items.COBBLESTONE,p.mode(),count);
        return new BlueprintPlacement(p.position(),p.state(),count==0?null:input,p.mode(),count,true);
    }
}
