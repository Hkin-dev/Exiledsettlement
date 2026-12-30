package com.hkin.exiledsettlement.blueprint;

import com.hkin.exiledsettlement.building.MobRecoveryService;
import com.hkin.exiledsettlement.citizen.CitizenRecord;
import com.hkin.exiledsettlement.citizen.SettlementCitizenEntity;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

import java.util.*;

/** A reversible opening through the paid, unfinished shell. The geometry
 * comes from the actual plan, not a particular building, animal or facing.
 * The only authority to restore a removed component is its real drop. */
final class TemporaryPassage {
    private TemporaryPassage() {}
    private static final int MAX_CELLS=4;
    static final int RECHECK_TICKS=2400;
    private record Refusal(BlockState state, long retryAt) {}
    // Protection concerns a physical operation on the site, not a particular
    // employee. A veto can delay a retry, never grant permission on its own.
    private static final Map<BlueprintRecord,Map<BlockPos,Refusal>> REFUSALS=new WeakHashMap<>();

    private static boolean deferred(BlueprintRecord site, BlockPos p, BlockState state, long now) {
        var prior=REFUSALS.get(site);
        if (prior==null) return false;
        var veto=prior.get(p);
        if (veto!=null && veto.state().equals(state) && now<veto.retryAt()) return true;
        prior.remove(p);
        if (prior.isEmpty()) REFUSALS.remove(site);
        return false;
    }

    static boolean eligible(SettlementRecord town, BlueprintRecord site) {
        return town.autonomous() && site.primaryMaterials() && site.materials().ordered()
                && site.customTemplate()==null && site.terrainProject()==null && site.region()==null
                && !site.cancellationQueued() && town.blueprint(site.id())==site;
    }

    // A full cube with a reversible one-item input. Never detach doors,
    // furniture, glass, crops, fluid-filled blocks or an attachment's support.
    private static @Nullable Item material(ServerLevel l, BuildingBlueprintTemplate plan, BlockPos p) {
        var goal=plan.placementAt(p);
        if (goal==null || !goal.mode().isFinalStructure() || goal.materialCount()!=1
                || goal.state().hasBlockEntity() || !goal.state().getFluidState().isEmpty()
                || !goal.state().isCollisionShapeFullBlock(l,p)) return null;
        if (goal.state().is(BlockTags.LOGS) && goal.material()==Items.OAK_LOG
                || goal.state().is(BlockTags.PLANKS) && goal.material()==Items.OAK_PLANKS
                || goal.state().is(Blocks.COBBLESTONE) && goal.material()==Items.COBBLESTONE)
            return goal.material();
        return null;
    }

    static boolean siteCell(ServerLevel l,SettlementRecord town,BlueprintRecord site,
                                    BuildingBlueprintTemplate plan,BlockPos p) {
        if (!ConstructionAccess.safe(l,town,p) || !l.areEntitiesLoaded(net.minecraft.world.level.ChunkPos.asLong(p))
                || material(l,plan,p)==null || site.hasTemporaryFooting(p) || MobRecoveryService.owns(l,p)
                || town.decorations().forbidden(p) || town.terrain().suppressed.contains(p.asLong())
                || l.getBlockEntity(p)!=null) return false;
        var current=l.getBlockState(p);
        if (!current.isAir() && !current.equals(plan.placementAt(p).state())) return false;
        for (var side:Direction.values()) {
            var q=p.relative(side);
            if (!l.hasChunkAt(q) || !l.getFluidState(q).isEmpty() || l.getBlockEntity(q)!=null
                    || l.getBlockState(q).getBlock() instanceof FallingBlock) return false;
        }
        return true;
    }

    private static boolean stable(ServerLevel l,BlockPos p) {
        var block=l.getBlockState(p);
        return block.isCollisionShapeFullBlock(l,p) && !block.hasBlockEntity()
                && block.getFluidState().isEmpty() && !(block.getBlock() instanceof FallingBlock);
    }

    private static boolean overheadClear(ServerLevel l, BlockPos p) {
        return l.getEntitiesOfClass(LivingEntity.class,new AABB(p),a->a.isAlive() && !a.isSpectator()).isEmpty();
    }

    /** A worker revisits the current block, permissions, payment key and tool
     * on every action. A retry can never credit the same opening twice. */
    static boolean removeOne(ServerLevel l,SettlementRecord town,BlueprintRecord site,
                             BuildingBlueprintTemplate plan,BlockPos p,CitizenRecord worker,
                             SettlementCitizenEntity actor) {
        if (!eligible(town,site) || !siteCell(l,town,site,plan,p)
                || !TimedConstructionService.arrived(l,site,actor,p)) return false;
        var old=l.getBlockState(p);
        if (old.isAir() || !overheadClear(l,p.above()) || deferred(site,p,old,l.getGameTime())) return false;
        var key=material(l,plan,p);
        int slot=worker.findInventorySlot(stack -> key==Items.COBBLESTONE
                ? stack.is(ItemTags.PICKAXES) && stack.isCorrectToolForDrops(old) : stack.is(ItemTags.AXES));
        if (old.requiresCorrectToolForDrops() && slot<0) return false;
        var tool=slot<0 ? ItemStack.EMPTY : worker.inventoryItem(slot);
        var result=SiteClearance.clear(l,p,actor,tool,p::equals);
        if ("PROTECTED_AREA".equals(result.failure()) && old.equals(l.getBlockState(p))) {
            var refusals=REFUSALS.computeIfAbsent(site,k->new HashMap<>());
            long now=l.getGameTime();
            refusals.values().removeIf(prior->prior.retryAt()<=now);
            refusals.put(p.immutable(),new Refusal(old,now+RECHECK_TICKS));
        }
        if (!result.failure().isEmpty() || !result.removed().contains(p)) return false;
        for (var drop:result.drops()) {
            if (drop.is(old.getBlock().asItem())) site.materials().add(l,key,drop);
            else net.minecraft.world.level.block.Block.popResource(l,p,drop);
        }
        if (slot>=0) worker.damageInventoryItem(slot,1);
        return true;
    }

    record Opening(List<BlockPos> cells,BlockPos first,Direction out,int width,int height) {
        private static Opening of(BlockPos origin,Direction out,int width,int height) {
            var cells=new ArrayList<BlockPos>();
            var first=origin.immutable();
            for (int h=height-1;h>=0;h--) for (int u=0;u<width;u++)
                cells.add(first.relative(out.getCounterClockWise(),u).above(h));
            return new Opening(List.copyOf(cells),first,out,width,height);
        }

        CompoundTag save() {
            var tag=new CompoundTag();
            tag.putInt("Version",1);
            tag.putLong("First",first.asLong());
            tag.putString("Out",out.getSerializedName());
            tag.putInt("Width",width);
            tag.putInt("Height",height);
            return tag;
        }

        static @Nullable Opening load(CompoundTag tag) {
            var out=Direction.byName(tag.getString("Out"));
            int w=tag.getInt("Width"), h=tag.getInt("Height");
            if (tag.getInt("Version")!=1 || !tag.contains("First",Tag.TAG_LONG) || out==null
                    || !out.getAxis().isHorizontal() || w<1 || h<1 || (long)w*h>MAX_CELLS) return null;
            return of(BlockPos.of(tag.getLong("First")),out,w,h);
        }

        boolean inPlan(BuildingBlueprintTemplate plan) {
            if (first.getY()!=plan.anchor().getY()) return false;
            for (var p:cells) {
                var target=plan.placementAt(p);
                if (target==null || !target.mode().isFinalStructure() || target.state().isAir()) return false;
            }
            return true;
        }

        boolean restored(ServerLevel level, BuildingBlueprintTemplate plan) {
            for (var p:cells)
                if (!level.getBlockState(p).equals(plan.placementAt(p).state())) return false;
            return true;
        }

        private int exterior(BuildingBlueprintTemplate t) {
            return 1+switch(out) {
                case NORTH -> first.getZ()-t.minCorner().getZ();
                case SOUTH -> t.maxCorner().getZ()-first.getZ();
                case WEST -> first.getX()-t.minCorner().getX();
                case EAST -> t.maxCorner().getX()-first.getX();
                default -> throw new IllegalArgumentException();
            };
        }
        private int edgeMargin(BuildingBlueprintTemplate t) {
            int margin=Integer.MAX_VALUE;
            for (var p:cells) {
                margin=Math.min(margin,out.getAxis()==Direction.Axis.Z
                    ? Math.min(p.getX()-t.minCorner().getX(),t.maxCorner().getX()-p.getX())
                    : Math.min(p.getZ()-t.minCorner().getZ(),t.maxCorner().getZ()-p.getZ()));
            }
            return margin;
        }
        int closed(ServerLevel l) {
            int result=0;
            for (var p:cells) if (!l.getBlockState(p).isAir()) result++;
            return result;
        }

        /** Both sides have room for the whole body. Beyond the shell the
         * corridor has to lead outside the site, across supported ground. */
        boolean viable(ServerLevel l, SettlementRecord town, BlueprintRecord site, BuildingBlueprintTemplate plan) {
            var missing=new IdentityHashMap<Item,Integer>();
            for (var p:cells) {
                if (!siteCell(l,town,site,plan,p)) return false;
                if (l.getBlockState(p).isAir()) missing.merge(material(l,plan,p),1,Integer::sum);
                for (var d:Direction.values()) {
                    var q=p.relative(d);
                    if (cells.contains(q)) continue;
                    if (d.getAxis()==out.getAxis()) {
                        if (!l.getBlockState(q).isAir()) return false;
                    } else if (!stable(l,q)) return false;
                }
            }
            for (var e:missing.entrySet()) if (site.materials().count(l,e.getKey())<e.getValue()) return false;
            for (int u=0;u<width;u++) {
                var base=first.relative(out.getCounterClockWise(),u);
                if (!overheadClear(l,base.above(height))) return false;
                for (int d=-width;d<exterior(plan)+width;d++) {
                    if (d==0) continue;
                    var step=base.relative(out,d);
                    if (!ConstructionAccess.safe(l,town,step)
                            || !l.getBlockState(step.below()).isFaceSturdy(l,step.below(),Direction.UP)) return false;
                    for(int h=0;h<height;h++) {
                        var p=step.above(h);
                        if (!l.getFluidState(p).isEmpty() || !l.getBlockState(p).getCollisionShape(l,p).isEmpty()) return false;
                    }
                }
            }
            return true;
        }

        private boolean leadsOut(Animal a) {
            return (a.getX()-first.getX()-.5)*out.getStepX()
                    + (a.getZ()-first.getZ()-.5)*out.getStepZ()<0;
        }
    }

    static @Nullable Opening find(ServerLevel l,SettlementRecord town,BlueprintRecord site,
                                   BuildingBlueprintTemplate plan,Animal trapped) {
        return find(l,town,site,plan,trapped,Set.of());
    }

    static @Nullable Opening find(ServerLevel l,SettlementRecord town,BlueprintRecord site,
                                   BuildingBlueprintTemplate plan,Animal trapped,Set<Opening> tried) {
        // A recorded opening takes precedence over current path and cost estimates.
        // Rechecking viability is mandatory before a worker can take another block.
        if (!eligible(town,site)) return null;
        var current=site.passage();
        if (current!=null && current.inPlan(plan) && !current.restored(l,plan)) return current;
        int width=(int)Math.ceil(trapped.getBbWidth()),height=(int)Math.ceil(trapped.getBbHeight());
        if (width<1 || height<1 || (long)width*height>MAX_CELLS) return null;
        var y=plan.anchor().getY();
        var options=new ArrayList<Opening>();
        for (var p:BlockPos.betweenClosed(plan.minCorner().atY(y),plan.maxCorner().atY(y))) {
            if (material(l,plan,p)==null) continue;
            for (var out:Direction.Plane.HORIZONTAL) {
                var opening=Opening.of(p,out,width,height);
                if (!tried.contains(opening) && opening.leadsOut(trapped)
                        && opening.viable(l,town,site,plan)) options.add(opening);
            }
        }
        // Reuse a partial opening first, keep corners intact, then choose the
        // shortest safe way through the shell. Never open two routes at once.
        return options.stream().min(Comparator.comparingInt((Opening o)->o.closed(l))
                .thenComparingInt(o->-o.edgeMargin(plan)).thenComparingInt(o->o.exterior(plan))
                .thenComparingDouble(o->o.first().distToCenterSqr(trapped.position()))).orElse(null);
    }
}
