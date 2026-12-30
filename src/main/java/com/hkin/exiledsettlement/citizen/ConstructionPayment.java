package com.hkin.exiledsettlement.citizen;

import com.hkin.exiledsettlement.blueprint.BlueprintRecord;
import com.hkin.exiledsettlement.building.SettlementInventoryService;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import java.util.List;

/** A single installation against an existing work order. Keep the real variants
 * and components separate from the blueprint price until the world accepts it. */
final class ConstructionPayment implements AutoCloseable {
    private final ServerLevel level;
    private final SettlementRecord town;
    private final BlueprintRecord site;
    private final Item key;
    private final java.util.UUID worker;
    private final List<com.hkin.exiledsettlement.blueprint.SiteStock.Portion> pieces;
    private final ItemStack supplied;
    private final boolean ready;

    ConstructionPayment(ServerLevel level, SettlementRecord town, BlueprintRecord site, java.util.UUID worker, Item key, int price) {
        this.worker=worker;
        this.level=level;
        this.town=town;
        this.site=site;
        this.key=key;
        pieces=site.materials().takeLots(level,key,price);
        ready=key==null || price<=0 || !pieces.isEmpty() || SettlementInventoryService.hasCreativeSupply(level,town);
        supplied=ready && key!=null && price>0 ? new ItemStack(key,price) : ItemStack.EMPTY;
    }

    boolean ready() { return ready; }
    ItemStack stack() { return supplied; }
    private boolean closed;
    void commit() { supplied.setCount(0); }
    /** Move ownership to one persisted falling unit. It is not spent until landing. */
    void handOff(com.hkin.exiledsettlement.blueprint.SiteStock receipt) {
        if(closed || !ready || supplied.isEmpty())throw new IllegalStateException("Invalid payment handoff");
        for(var piece:pieces)receipt.add(level,key,piece.stack(),piece.warehouse());
        closed=true;
    }
    @Override public void close() {
        if(closed || pieces.isEmpty())return;
        closed=true;
        if(supplied.isEmpty()){
            for(var piece:pieces)town.ledger().record(com.hkin.exiledsettlement.settlement.TownLedger.Flow.BUILD,
                    worker,site.id(),piece.stack().getItem(),piece.stack().getCount());
            return;
        }
        site.materials().restore(level,key,pieces);
        if (site.cancellationQueued() || town.blueprint(site.id())!=site) town.releaseConstructionStock(site);
        supplied.setCount(0);
    }
}
