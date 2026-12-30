package com.hkin.exiledsettlement.building;
import com.hkin.exiledsettlement.network.*;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.server.level.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.*;
import net.neoforged.neoforge.network.PacketDistributor;
import java.util.*;

public final class WarehouseManagementService {
    private WarehouseManagementService() {}
    private static final Map<ServerPlayer,Long> REQUESTS=new WeakHashMap<>();
    public static void request(ServerPlayer player,WarehouseRequestPayload p) {
        var level=player.serverLevel();var data=SettlementSavedData.get(level);var s=data.findByCore(p.core()).orElse(null);
        if(s==null || !s.active() || !s.isMember(player.getUUID()) || !s.contains(player.blockPosition()))return;
        long now=level.getGameTime();if(now<REQUESTS.getOrDefault(player,Long.MIN_VALUE))return;REQUESTS.put(player,now+2);
        var response = handle(level, data, s, p);
        if (response != null) PacketDistributor.sendToPlayer(player, response);
    }

    private static List<BuildingRecord> stores(SettlementRecord settlement) {
        return settlement.buildings().stream().filter(b -> b.active() && WarehouseStock.applies(b))
                .sorted(Comparator.comparing(BuildingRecord::id)).toList();
    }

    static WarehouseSnapshotPayload handle(ServerLevel level, SettlementSavedData data, SettlementRecord settlement,
                                           WarehouseRequestPayload request) {
        var all = stores(settlement);
        int index = request.warehouse();
        if (index < -1 || request.page() < 0 || request.keep() < 0 || request.keep() > WarehouseStock.CAPACITY)
            return null;
        if (request.warehouseId() != null) {
            if (index < 0) return null;
            index = -1;
            for (int i = 0; i < all.size(); i++) {
                if (all.get(i).id().equals(request.warehouseId())) { index = i; break; }
            }
            if (index < 0)
                return snapshot(level, settlement, -1, 0, request.query(), "原仓库已移除，请重新选择。");
        } else if (index >= all.size() || request.apply() && index >= 0) {
            return snapshot(level, settlement, -1, 0, request.query(), "仓库列表已更新，请重新选择。");
        }
        String feedback = "";
        if (request.apply()) {
            var key = ResourceLocation.tryParse(request.item());
            if (key == null || !BuiltInRegistries.ITEM.containsKey(key) || BuiltInRegistries.ITEM.get(key) == Items.AIR
                    || BuiltInRegistries.ITEM.get(key) == com.hkin.exiledsettlement.registry.ModItems.CREATIVE_SUPPLY_CORE.get())
                return null;
            var targets = editable(index < 0 ? all : List.of(all.get(index)));
            String item = key.toString();
            if (targets.isEmpty()) feedback = "当前没有可设置余量的公共仓库。";
            else if (!ruleVersion(level, targets, item).equals(request.ruleVersion()))
                feedback = "仓库或余量规则已变更，请核对后重新保存。";
            else {
                for (var depot : targets) WarehouseInventoryService.stock(level, depot).rule(item, request.keep(), request.discard());
                data.touch();
                feedback = request.discard() ? "已保存，每座仓库保留 " + request.keep() + " 件。" : "已保存，全部保留。";
            }
        }
        return snapshot(level, settlement, index, request.page(), request.query(), feedback);
    }

    private static List<BuildingRecord> editable(List<BuildingRecord> selected) {
        return selected.stream().filter(b -> !b.type().isHouse()).toList();
    }

    // Sorted warehouse IDs and this item's rule define precisely which edit the player saw.
    private static UUID ruleVersion(ServerLevel level, List<BuildingRecord> targets, String item) {
        byte[] key = item.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var bytes = java.nio.ByteBuffer.allocate(key.length + 21 * targets.size());
        bytes.put(key);
        for (var depot : targets) {
            var rule = WarehouseInventoryService.stock(level, depot).rule(item);
            bytes.putLong(depot.id().getMostSignificantBits()).putLong(depot.id().getLeastSignificantBits());
            bytes.putInt(rule.keep()).put((byte)(rule.discard() ? 1 : 0));
        }
        return UUID.nameUUIDFromBytes(bytes.array());
    }

    public static WarehouseSnapshotPayload snapshot(ServerLevel level,SettlementRecord s,int index,int page,String query,String feedback) {
        var all = stores(s);
        var chosen = index < 0 ? all : List.of(all.get(index));
        var targets = editable(chosen);
        var counts=new TreeMap<String,Long>();var samples=new HashMap<String,ItemStack>();long used=0;
        for(var b:chosen) {
            var stock=WarehouseInventoryService.stock(level,b);used+=stock.quantity();
            for(int i=0;i<stock.getContainerSize();i++) {
                var item=stock.getItem(i);if(item.isEmpty())continue;
                String id=BuiltInRegistries.ITEM.getKey(item.getItem()).toString();counts.merge(id,(long)item.getCount(),Long::sum);samples.putIfAbsent(id,item.copyWithCount(1));
            }
        }
        // A valid item ID can configure treatment even when there is no stock yet.
        var key=ResourceLocation.tryParse(query.strip());
        if(key!=null && BuiltInRegistries.ITEM.containsKey(key) && BuiltInRegistries.ITEM.get(key)!=Items.AIR) {
            counts.putIfAbsent(key.toString(),0L);samples.putIfAbsent(key.toString(),new ItemStack(BuiltInRegistries.ITEM.get(key)));
        }
        String filter=query.toLowerCase(Locale.ROOT);var entries=counts.entrySet().stream().filter(e->WarehouseDisplayCategory.matches(samples.get(e.getKey()),filter)
                || !filter.startsWith("category:") && (e.getKey().contains(filter)
                || samples.get(e.getKey()).getHoverName().getString().toLowerCase(Locale.ROOT).contains(filter)
                || WarehouseCategory.classify(samples.get(e.getKey())).serializedName().contains(filter)))
                .sorted(Comparator.<Map.Entry<String,Long>>comparingLong(Map.Entry::getValue).reversed().thenComparing(Map.Entry::getKey)).toList();
        int pages=Math.max(1,(entries.size()+9)/10);page=Math.min(page,pages-1);var rows=new ArrayList<WarehouseSnapshotPayload.Row>();
        for(var e:entries.subList(page*10,Math.min(entries.size(),page*10+10))) {
            var rule=targets.isEmpty()?new WarehouseStock.Rule(WarehouseStock.CAPACITY,false):WarehouseInventoryService.stock(level,targets.getFirst()).rule(e.getKey());
            boolean mixed=targets.stream().anyMatch(b->!WarehouseInventoryService.stock(level,b).rule(e.getKey()).equals(rule));
            rows.add(new WarehouseSnapshotPayload.Row(e.getKey(),samples.get(e.getKey()),e.getValue(),rule.keep(),rule.discard(),mixed,ruleVersion(level,targets,e.getKey())));
        }
        String name=index<0?"全部仓库与住宅":(all.get(index).customName().isEmpty()?(all.get(index).type().isHouse()?"住宅 ":"仓库 ")+(index+1):all.get(index).customName());
        if(feedback.isEmpty() && index>=0 && all.get(index).type().isHouse())feedback="住宅独立库存 · 潜行右击床取放 · 仓管补充口粮、燃料和衣物 · 不执行余量清除";
        if(index>=0)name+=" · "+all.get(index).position().toShortString()+(all.get(index).operational()?"":" · 暂停使用");
        return new WarehouseSnapshotPayload(s.corePosition(),index,all.size(),name,used,(long)chosen.size()*WarehouseStock.CAPACITY,page,pages,query,feedback,targets.isEmpty(),index<0?null:all.get(index).id(),rows);
    }
}
