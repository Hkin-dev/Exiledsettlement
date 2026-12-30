package com.hkin.exiledsettlement.fortification;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.settlement.*;
import net.minecraft.core.*;
import net.minecraft.nbt.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import java.util.*;

/** Junction geometry changes saved work orders only. Residents perform every world change. */
public final class WallJunctions {
    private WallJunctions() {}
    private static final Map<BuildingBlueprintTemplate,Set<Long>> REFERENCES=Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<BuildingBlueprintTemplate,Set<Long>> PROTECTED=Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<SettlementRecord,String> STAMPS=new WeakHashMap<>();
    private static final Map<BuildingBlueprintTemplate,Boolean> ELIGIBLE=Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<BuildingBlueprintTemplate,Long> ORDERS=Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<BuildingBlueprintTemplate,Set<Long>> STAIRS=Collections.synchronizedMap(new WeakHashMap<>());
    private static long column(BlockPos p){return BlockPos.asLong(p.getX(),0,p.getZ());}
    public static boolean eligible(BuildingBlueprintTemplate t){
        if(t.type()!=BuildingType.CITY_WALL)return false;
        return ELIGIBLE.computeIfAbsent(t,WallJunctions::plainWall);
    }
    private static boolean plainWall(BuildingBlueprintTemplate t){
        var d=CustomTemplateSnapshot.fortificationData(t);
        return !d.isEmpty() && !d.getBoolean("LegacySelection") && d.getList("ResolvedGates",Tag.TAG_COMPOUND).isEmpty();
    }
    private static boolean stairColumn(BuildingBlueprintTemplate t,BlockPos p){
        return STAIRS.computeIfAbsent(t,k->{var result=new HashSet<Long>();var d=CustomTemplateSnapshot.fortificationData(k);
            for(long v:d.getLongArray("Stairs")){var at=BlockPos.of(v);for(int x=-2;x<=2;x++)for(int z=-2;z<=2;z++)result.add(column(at.offset(x,0,z)));}
            if(d.contains("AccessStairColumns"))for(long v:d.getLongArray("AccessStairColumns"))result.add(v);
            else for(var cell:k.placements())if(cell.state().getBlock() instanceof net.minecraft.world.level.block.StairBlock||cell.state().is(Blocks.STONE_BRICK_WALL))result.add(column(cell.position()));
            return Set.copyOf(result);
        }).contains(column(p));
    }
    public static boolean reference(BuildingBlueprintTemplate t,BlockPos p){
        if(t.type()!=BuildingType.CITY_WALL)return false;
        return REFERENCES.computeIfAbsent(t,k->{var out=new HashSet<Long>();
            for(long v:CustomTemplateSnapshot.fortificationData(k).getLongArray("JunctionReferences"))out.add(v);
            return Set.copyOf(out);}).contains(p.asLong());
    }
    public static boolean protectedClearance(BuildingBlueprintTemplate t,BlockPos p){
        if(t.type()!=BuildingType.CITY_WALL)return false;
        return PROTECTED.computeIfAbsent(t,k->{var out=new HashSet<Long>();for(long v:CustomTemplateSnapshot.fortificationData(k).getLongArray("JunctionProtected"))out.add(v);return Set.copyOf(out);}).contains(p.asLong());
    }
    private record Member(CustomTemplateSnapshot snapshot,BuildingRecord building,BlueprintRecord blueprint,int sequence) {
        long order(){long v=ORDERS.computeIfAbsent(snapshot.template(),t->CustomTemplateSnapshot.fortificationData(t).getLong("JunctionOrder"));return v==0?sequence:v;}
    }
    private static List<Member> members(SettlementRecord s){
        var out=new ArrayList<Member>();int n=1;
        for(var b:s.buildings())if(b.active()&&!b.demolitionQueued()&&b.customTemplate()!=null&&eligible(b.customTemplate().template()))out.add(new Member(b.customTemplate(),b,null,n++));
        for(var b:s.formalBlueprints())if(!b.cancellationQueued()&&b.customTemplate()!=null&&eligible(b.customTemplate().template()))out.add(new Member(b.customTemplate(),null,b,n++));
        out.sort(Comparator.comparingLong(Member::order).thenComparingInt(Member::sequence));return out;
    }
    /** Non-wall reservations remain authoritative, including gates, stairs and bridges. */
    public static Integer surveyedFoot(SettlementRecord s,BlockPos at){
        if(at.getX()==s.corePosition().getX()&&at.getZ()==s.corePosition().getZ()
                ||com.hkin.exiledsettlement.road.BridgeService.column(s,at))return null;
        Integer foot=null;
        for(var b:s.buildings())if(b.active()){
            if(!b.containsColumn(at))continue;
            if (b.type() != BuildingType.CITY_WALL || b.demolitionQueued() || b.customTemplate() == null) return null;
            var t = b.customTemplate().template();
            if(!eligible(t)||stairColumn(t,at))return null;
            var f=FortificationGroundContract.feet(t).get(column(at));if(f!=null){if(foot!=null&&!foot.equals(f))return null;foot=f;}
        }
        for(var b:s.formalBlueprints())if(!b.cancellationQueued()){
            if(!b.containsColumn(at))continue;var t=BlueprintTemplates.create(b);
            if(!eligible(t)||stairColumn(t,at))return null;
            var f=FortificationGroundContract.feet(t).get(column(at));if(f!=null){if(foot!=null&&!foot.equals(f))return null;foot=f;}
        }
        return foot;
    }
    public static boolean compatible(BuildingBlueprintTemplate candidate, BuildingRecord existing) {
        return existing.type() == BuildingType.CITY_WALL && !existing.demolitionQueued()
                && existing.customTemplate() != null && compatible(candidate, existing.customTemplate().template());
    }

    public static boolean compatible(BuildingBlueprintTemplate a,BuildingBlueprintTemplate b){
        if(!eligible(a)||!eligible(b))return false;
        var af=FortificationGroundContract.feet(a);var bf=FortificationGroundContract.feet(b);
        for(var e:af.entrySet())if(bf.containsKey(e.getKey())&&(!e.getValue().equals(bf.get(e.getKey()))
                ||stairColumn(a,BlockPos.of(e.getKey()))||stairColumn(b,BlockPos.of(e.getKey()))))return false;
        return true;
    }
    public static CustomTemplateSnapshot preview(SettlementRecord s,CustomTemplateSnapshot candidate){
        if(!eligible(candidate.template()))return candidate;
        var list=members(s);int order=(int)list.stream().mapToLong(Member::order).max().orElse(0)+1;
        list.add(new Member(candidate,null,null,order));
        var result=derive(list).getLast();
        if(result.template().requirements().isEmpty())throw new IllegalArgumentException("这条墙线已被已有城墙完全覆盖，请向外延长");
        return result;
    }
    /** A stable first owner charges shared cells; every participant still validates their state. */
    private static List<CustomTemplateSnapshot> derive(List<Member> members){
        var sources=members.stream().map(m->m.snapshot().junctionSource()).toList();
        var maps=new ArrayList<LinkedHashMap<BlockPos,BlueprintPlacement>>();
        var feet=new ArrayList<Map<Long,Integer>>();var allFeet=new HashMap<Long,Integer>();
        for(var source:sources){
            var t=source.template();var f=FortificationGroundContract.feet(t);feet.add(f);
            for(var e:f.entrySet()){
                var old=allFeet.putIfAbsent(e.getKey(),e.getValue());
                if(old!=null&&!old.equals(e.getValue()))throw new IllegalArgumentException("交汇处墙脚高度不同，请调整新墙高度或移动交汇点");
            }
            var cells=new LinkedHashMap<BlockPos,BlueprintPlacement>();for(var p:t.placements())if(p.mode().isFinalStructure()&&!p.state().isAir())cells.put(p.position(),p);maps.add(cells);
        }
        var opened=new HashSet<BlockPos>();
        for(int i=0;i<sources.size();i++){
            var metadata=CustomTemplateSnapshot.fortificationData(sources.get(i).template());
            if(!metadata.getString("Mode").endsWith("stone"))continue;
            var detail=new HashSet<Long>();for(long v:metadata.getLongArray("ArchitectureDetails"))detail.add(v);
            for(var e:feet.get(i).entrySet()){
                var at=BlockPos.of(e.getKey());int foot=e.getValue();boolean interior=true;
                boolean joins=false;
                for(int j=0;j<feet.size();j++)if(j!=i){
                    if(feet.get(j).containsKey(e.getKey()))joins=true;
                    for(var d:Direction.Plane.HORIZONTAL)if(feet.get(j).containsKey(column(at.relative(d))))joins=true;
                }
                if(!joins||stairColumn(sources.get(i).template(),at))continue;
                for(var d:Direction.Plane.HORIZONTAL)if(!Objects.equals(allFeet.get(column(at.relative(d))),foot)){interior=false;break;}
                if(!interior)continue;
                for(int dy=5;dy<=7;dy++){
                    var p=at.atY(foot+dy);var cell=maps.get(i).get(p);
                    if(cell!=null&&(dy<=6&&cell.state().is(Blocks.STONE_BRICKS)||detail.contains(p.asLong()))){maps.get(i).remove(p);opened.add(p);}
                }
            }
        }
        var owners=new HashMap<BlockPos,Integer>();var canonical=new HashMap<BlockPos,BlueprintPlacement>();
        var sharing=new HashMap<BlockPos,Integer>();
        for(int i=0;i<maps.size();i++)for(var p:maps.get(i).values()){
            sharing.merge(p.position(),1,Integer::sum);
            if(owners.putIfAbsent(p.position(),i)==null)canonical.put(p.position(),p);
        }
        var output=new ArrayList<CustomTemplateSnapshot>();
        for(int i=0;i<sources.size();i++){
            final int index=i;var source=sources.get(i);var old=members.get(i).snapshot();
            var refs=new ArrayList<Long>();var cells=new ArrayList<BlueprintPlacement>();var walks=new HashSet<Long>();
            var metadata=CustomTemplateSnapshot.fortificationData(source.template());
            for(var p:maps.get(i).values()){
                var state=canonical.get(p.position());cells.add(new BlueprintPlacement(p.position(),state.state(),state.state().getBlock().asItem()));
                if(owners.get(p.position())!=i)refs.add(p.position().asLong());
            }
            for(long v:metadata.getLongArray("WalkFloors"))walks.add(v);
            for(var e:feet.get(i).entrySet()){
                var at=BlockPos.of(e.getKey()).atY(e.getValue()+4);
                if(maps.get(i).containsKey(at)&&!canonical.containsKey(at.above())&&!canonical.containsKey(at.above(2)))walks.add(at.asLong());
            }
            boolean joined=!refs.isEmpty()||opened.stream().anyMatch(p->feet.get(index).containsKey(column(p)))
                    || sources.size()>1&&feet.get(i).keySet().stream().anyMatch(k->{for(int j=0;j<feet.size();j++)if(j!=index&&feet.get(j).containsKey(k))return true;return false;});
            if(!joined&&!old.hasJunctionSource()){output.add(old);continue;}
            metadata.putLong("JunctionOrder",members.get(i).order());
            metadata.putLongArray("JunctionReferences",refs.stream().mapToLong(Long::longValue).toArray());
            metadata.putInt("JunctionShared",(int)maps.get(i).keySet().stream().filter(p->sharing.get(p)>1).count());
            int neighbours=0;
            for(int j=0;j<feet.size();j++)if(j!=i){final var other=feet.get(j);
                if(feet.get(i).entrySet().stream().anyMatch(e->{if(Objects.equals(other.get(e.getKey()),e.getValue()))return true;
                    for(var d:Direction.Plane.HORIZONTAL)if(Objects.equals(other.get(column(BlockPos.of(e.getKey()).relative(d))),e.getValue()))return true;return false;}))neighbours++;
            }
            metadata.putInt("JunctionNeighbours",neighbours);
            metadata.putLongArray("JunctionClearances",opened.stream().filter(p->feet.get(index).containsKey(column(p))&&!canonical.containsKey(p)).mapToLong(BlockPos::asLong).sorted().toArray());
            var clearanceCandidates=new HashSet<BlockPos>();
            for(var entry:source.template().entrances())for(int step=-1;step<=1;step++)for(int dy=0;dy<=1;dy++)clearanceCandidates.add(entry.position().relative(entry.outward(),step).above(dy));
            for(var p:canonical.keySet())if(feet.get(index).containsKey(column(p))&&!maps.get(index).containsKey(p))clearanceCandidates.add(p);
            metadata.putLongArray("JunctionProtected",clearanceCandidates.stream().filter(p->canonical.containsKey(p)&&!maps.get(index).containsKey(p)).mapToLong(BlockPos::asLong).sorted().toArray());
            metadata.putLongArray("WalkFloors",walks.stream().mapToLong(Long::longValue).sorted().toArray());
            output.add(CustomTemplateSnapshot.junction(source,cells,metadata));
        }
        return output;
    }
    public static void reconcile(ServerLevel level,SettlementRecord s){
        var list=members(s);if(list.stream().noneMatch(m->m.snapshot().hasJunctionSource()))return;
        String stamp=list.stream().map(m->m.snapshot().junctionSource().fingerprint()+":"+(m.building()!=null?m.building().id():m.blueprint().id())).reduce("",(a,b)->a+"/"+b);
        if(stamp.equals(STAMPS.get(s)))return;
        var next=derive(list);
        for(int i=0;i<list.size();i++){
            var m=list.get(i);var snapshot=next.get(i);if(snapshot.fingerprint().equals(m.snapshot().fingerprint()))continue;
            if(m.building()!=null){
                var b=m.building();var before=m.snapshot().template();b.withCustomTemplate(snapshot);
                for(var p:snapshot.template().placements())if(!reference(snapshot.template(),p.position())&&level.hasChunkAt(p.position())
                        && !BlueprintService.matchesPlacedState(level.getBlockState(p.position()),p.state()))b.markDamaged(p.position());
                for(var p:before.placements())if(snapshot.template().placementAt(p.position())==null)b.clearRepairPosition(p.position());
            }else{m.blueprint().withCustomTemplate(snapshot);m.blueprint().setProgressIndex(0);m.blueprint().markAssignmentChanged();}
        }
        STAMPS.put(s,stamp);SettlementSavedData.get(level).touch();
    }
    public static void tick(ServerLevel level){
        if(level.getGameTime()%20!=0)return;
        for(var s:SettlementSavedData.get(level).settlements())if(s.active())reconcile(level,s);
    }
    /** Cancellation/demolition must leave every live neighbour's required cells in place. */
    public static boolean retained(ServerLevel level,UUID excluding,BuildingType type,BlockPos p){
        if(type!=BuildingType.CITY_WALL)return false;
        var s=SettlementSavedData.get(level).findContaining(p).orElse(null);if(s==null)return false;
        for(var m:members(s)){
            var id=m.building()!=null?m.building().id():m.blueprint().id();if(id.equals(excluding))continue;
            var cell=m.snapshot().template().placementAt(p);if(cell!=null&&cell.mode().isFinalStructure())return true;
        }
        return false;
    }
    public static String summary(BuildingBlueprintTemplate t){
        if(!FortificationService.type(t.type()))return "";
        var d=CustomTemplateSnapshot.fortificationData(t);long[] nodes=d.getLongArray("Nodes");long length=1;
        for(int i=1;i<nodes.length;i++){var a=BlockPos.of(nodes[i-1]);var b=BlockPos.of(nodes[i]);length+=Math.abs((long)a.getX()-b.getX())+Math.abs((long)a.getZ()-b.getZ());}
        var f=FortificationGroundContract.feet(t);int min=f.values().stream().mapToInt(v->v).min().orElse(t.minCorner().getY());int max=f.values().stream().mapToInt(v->v).max().orElse(min);
        return (d.getString("Mode").endsWith("wood")?"木质城防":"石质城防")+" · 墙线 "+length+" 格\n墙脚标高 "+min+(min==max?"":"～"+max)+" · 主墙高 5 格\n本段负责 "+t.requirements().values().stream().mapToInt(v->v).sum()+" 格 · 共享 "+d.getInt("JunctionShared")+" 格\n相连墙段 "+d.getInt("JunctionNeighbours")+" 段 · 共享结构由先登记工地计料";
    }
    public static boolean inspectRepair(ServerLevel level,BuildingRecord b){
        if(!b.active()||b.demolitionQueued()||!FortificationService.type(b.type()))return false;
        boolean changed=false;var t=BlueprintTemplates.createForBuilding(b);
        for(var p:t.placements())if(p.mode().isFinalStructure()&&!reference(t,p.position())&&level.hasChunkAt(p.position())
                && !BlueprintService.matchesPlacedState(level.getBlockState(p.position()),p.state()))changed|=b.markDamaged(p.position());
        return changed;
    }
}
