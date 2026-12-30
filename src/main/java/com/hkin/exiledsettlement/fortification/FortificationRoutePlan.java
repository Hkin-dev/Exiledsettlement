package com.hkin.exiledsettlement.fortification;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.BuildingType;
import com.hkin.exiledsettlement.registry.ModBlocks;
import com.hkin.exiledsettlement.road.RoadSpaceData;
import com.hkin.exiledsettlement.settlement.SettlementRecord;
import com.hkin.exiledsettlement.terrain.InstantTerrainService;
import com.hkin.exiledsettlement.terrain.TerrainSurface;
import net.minecraft.core.*;
import net.minecraft.nbt.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.StairsShape;
import net.minecraft.world.level.levelgen.Heightmap;
import java.util.*;

/** A bounded, read-only survey. Every accepted cell is frozen in one owned structure. */
public final class FortificationRoutePlan {
    public final FortificationLayout layout;
    public String problem="";
    public CustomTemplateSnapshot snapshot;
    public final Map<BlockPos,BlockState> clearances=new LinkedHashMap<>();
    public final List<String> warnings=new ArrayList<>();
    private static final int MAX_ROUTE=1024, MAX_COLUMNS=8192, SUPPORT_DEPTH=16;
    private record Row(BlockPos at,Direction forward,int segment){}
    private static final class Column {
        final BlockPos at; int owner=-1,reference,ground=Integer.MIN_VALUE,scan,scanned;
        boolean required,started,wall,platform,stair,rail,exterior;
        String unavailable="";
        Integer road,deck,bottom; BlockState groundState,topState;
        Column(BlockPos at,int reference){this.at=at.atY(0);this.reference=reference;}
    }
    private static final class Gate {
        final FortificationLayout.Gate intent; final int segment; final double progress; final Direction tangent,outward;
        int row=-1,surface; final Set<BlockPos> floors=new LinkedHashSet<>();
        Gate(FortificationLayout.Gate intent,int segment,double progress,Direction tangent,Direction outward){this.intent=intent;this.segment=segment;this.progress=progress;this.tangent=tangent;this.outward=outward;}
        BlockPos at(int across,int inward,int y){return intent.position().relative(outward.getClockWise(),across).relative(outward.getOpposite(),inward).atY(y);}
    }
    private record Stair(int row,Direction forward,Direction inward){}
    private record GradeKey(int y,int slope,int flight,int flat,int trend){}
    private record GradeValue(double cost,GradeKey previous){}
    private final List<Row> route=new ArrayList<>();
    private final LinkedHashMap<Long,Column> columns=new LinkedHashMap<>();
    private final List<Gate> gates=new ArrayList<>();
    private final List<Stair> stairs=new ArrayList<>();
    private final Set<Long> wall=new LinkedHashSet<>(),walk=new LinkedHashSet<>(),gateFloorColumns=new HashSet<>(),stairOpenings=new HashSet<>();
    private final Set<Integer> landingRows=new HashSet<>();
    private final Map<BlockPos,BlockState> cells=new LinkedHashMap<>();
    private final List<BlueprintEntrance> entrances=new ArrayList<>();
    private final List<Map<GradeKey,GradeValue>> grades=new ArrayList<>();
    private final Map<Integer,Integer> fixedDecks=new HashMap<>();
    private final Set<BlockPos> walkFloors=new LinkedHashSet<>(),gateFloors=new LinkedHashSet<>();
    private final Map<Long,Integer> detailFeet=new LinkedHashMap<>();
    private final Set<Long> detailCells=new LinkedHashSet<>();
    private final Set<BlockPos> detailClearance=new HashSet<>();
    private final Set<Long> accessColumns=new HashSet<>();
    private int detailRow;
    private List<Column> samples=List.of(),buildColumns=List.of();
    private List<BlueprintPlacement> checks;
    private CustomTemplateSnapshot candidate;
    private int phase,sampleCursor,gradeRow,gradeCandidate,buildCursor,checkCursor,foundationCursor;
    private int[] naturals,heights;
    private List<Integer> gradeCandidates;
    private Map<GradeKey,GradeValue> gradeLayer;
    private int fillBlocks,cutBlocks,deepColumns,maxFill,maxCut;
    private boolean closed;

    public FortificationRoutePlan(FortificationLayout layout){
        this.layout=Objects.requireNonNull(layout);
        try{prepare();}catch(IllegalArgumentException failure){problem=failure.getMessage();}
    }
    public List<BlockPos> route(){return route.stream().map(Row::at).toList();}
    public Set<BlockPos> resolvedGateFloors(){return Set.copyOf(gateFloors);}
    public Set<BlockPos> walkFloors(){return Set.copyOf(walkFloors);}
    private int depth(){return layout.stone()?4:1;}
    private static long key(BlockPos p){return BlockPos.asLong(p.getX(),0,p.getZ());}
    private Direction inward(Direction forward){return layout.insideRight()?forward.getClockWise():forward.getCounterClockWise();}
    private static Direction direction(BlockPos a,BlockPos b){
        int dx=Integer.compare(b.getX(),a.getX()),dz=Integer.compare(b.getZ(),a.getZ());
        return Math.abs((long)b.getX()-a.getX())>=Math.abs((long)b.getZ()-a.getZ())?(dx>=0?Direction.EAST:Direction.WEST):(dz>=0?Direction.SOUTH:Direction.NORTH);
    }
    private static long horizontalDistance(BlockPos a,BlockPos b){long x=(long)a.getX()-b.getX(),z=(long)a.getZ()-b.getZ();return x*x+z*z;}
    private static void reject(String message){throw new IllegalArgumentException(message);}
    private void prepare(){
        var nodes=layout.nodes();closed=key(nodes.getFirst())==key(nodes.getLast());
        if(closed && layout.gates().isEmpty())reject("请先独立放置城门，再从门的两侧接墙；不要把墙线首尾封死");
        for(var intent:layout.gates()){
            int selected=-1;double best=Double.POSITIVE_INFINITY,progress=0;
            for(int i=0;i<nodes.size()-1;i++){
                var a=nodes.get(i);var b=nodes.get(i+1);double dx=(long)b.getX()-a.getX(),dz=(long)b.getZ()-a.getZ();
                double t=(((long)intent.position().getX()-a.getX())*dx+((long)intent.position().getZ()-a.getZ())*dz)/(dx*dx+dz*dz);
                double clamped=Math.clamp(t,0,1),x=a.getX()+clamped*dx,z=a.getZ()+clamped*dz;
                double distance=Math.pow(intent.position().getX()-x,2)+Math.pow(intent.position().getZ()-z,2);
                if(distance<best){best=distance;selected=i;progress=t;}
            }
            if(selected<0 || best>9 || progress<=0 || progress>=1)reject("城门中心需在墙线附近，请移到直段中间："+intent.position().toShortString());
            var a=nodes.get(selected);var b=nodes.get(selected+1);
            int clearance=layout.standaloneGate()?9:36;
            if(horizontalDistance(a,intent.position())<clearance || horizontalDistance(b,intent.position())<clearance)reject("城门离折点或端点至少留6格，以放下门柱和连接肩部");
            Direction tangent=direction(a,b);gates.add(new Gate(intent,selected,progress,tangent,inward(tangent).getOpposite()));
        }
        for(int segment=0;segment<nodes.size()-1;segment++){
            final int part=segment;var local=gates.stream().filter(g->g.segment==part).sorted(Comparator.comparingDouble(g->g.progress)).toList();
            BlockPos previous=nodes.get(segment);
            for(var g:local){
                int shoulder=layout.standaloneGate()?3:4;
                var before=g.intent.position().relative(g.tangent,-shoulder);var after=g.intent.position().relative(g.tangent,shoulder);
                if(horizontalDistance(previous,before)<4 && !previous.equals(nodes.get(segment)))reject("两个城门距离太近，连接肩部重叠");
                append(previous,before,segment);append(before,after,segment);previous=after;
            }
            append(previous,nodes.get(segment+1),segment);
        }
        if(route.size()<2)reject("墙线太短");
        if(closed && key(route.getFirst().at())==key(route.getLast().at()))route.removeLast();
        Set<Long> seen=new HashSet<>();for(var r:route)if(!seen.add(key(r.at())))reject("墙线折回或相交，请移动折点");
        for(int i=0;i<route.size();i++){
            Row old=route.get(i);Direction next=i+1<route.size()?direction(old.at(),route.get(i+1).at()):closed?direction(old.at(),route.getFirst().at()):old.forward();
            route.set(i,new Row(old.at(),next,old.segment()));
        }
        for(int i=0;i<route.size();i++){
            Row row=route.get(i);Direction n=inward(row.forward());
            for(int side=0;side<depth();side++)addWall(row.at().relative(n,side),i);
            if(i>0 || closed){var prior=route.get((i+route.size()-1)%route.size());Direction old=inward(prior.forward());
                if(old!=n){
                    if(old==n.getOpposite())reject("墙线存在掉头，请移除折回节点");
                    // A solid inner-corner join avoids a one-cell throat between offset strips.
                    for(int a=0;a<depth();a++)for(int b=0;b<depth();b++)addWall(row.at().relative(old,a).relative(n,b),i);
                }
                if(prior.segment()!=row.segment())for(int j=Math.max(0,i-3);j<=Math.min(route.size()-1,i+3);j++)landingRows.add(j);
            }
            if(i%3==0)for(int side=1;side<=3;side++){var c=column(row.at().relative(n,-side),row.at().getY());c.exterior=true;}
        }
        // Non-adjacent parallel runs must not silently fuse into a wide solid building.
        for(int i=0;i<route.size();i++)for(int j=i+8;j<route.size();j++){
            if(closed && i+route.size()-j<8)continue;
            if(horizontalDistance(route.get(i).at(),route.get(j).at())<4)reject("两段墙线过近或自交，请留出转角和步道空间");
        }
        if(layout.stone())for(long k:wall){var p=BlockPos.of(k);boolean interior=true;for(var d:Direction.Plane.HORIZONTAL)if(!wall.contains(key(p.relative(d)))){interior=false;break;}if(interior)walk.add(k);}
        // Independent gates expose two full-width wall-walk ports. Their cells
        // belong to the gate; adjacent wall ends stop one column outside them.
        if(layout.stone() && layout.standaloneGate())for(var row:List.of(route.getFirst(),route.getLast()))
            for(int side=1;side<=2;side++)walk.add(key(row.at().relative(inward(row.forward()),side)));
        for(var gate:gates){
            for(int i=0;i<route.size();i++)if(key(route.get(i).at())==key(gate.intent.position())){gate.row=i;break;}
            int shoulder=layout.standaloneGate()?3:4;
            if(gate.row<shoulder || gate.row+shoulder>=route.size())reject("城门直段不足，无法保留连接肩部");
            for(int r=-3;r<=3;r++)for(int side=0;side<depth();side++){
                var p=gate.at(r,side,gate.intent.position().getY());if(!wall.contains(key(p)))reject("城门与墙线未连成完整直段，请调整相邻折点");
            }
            for(int across=-1;across<=1;across++)for(int side=-3;side<depth()+3;side++){
                var c=column(gate.at(across,side,gate.intent.position().getY()),gate.intent.position().getY());
                if(!gateFloorColumns.add(key(c.at)))reject("城门平台互相重叠，请拉开门位");
                c.required=true;c.platform=true;
            }
        }
        for(var point:layout.stairs()){
            int index=nearestRow(point);if(horizontalDistance(point,route.get(index).at())>36)reject("登墙口需靠近墙线内侧");
            if(index<1 || index+1>=route.size())reject("登墙口需离端点留两格空间");
            var row=route.get(index);if(route.get(index-1).forward()!=row.forward() || route.get(index+1).forward()!=row.forward())reject("登墙口请选择有两格连续直墙的位置");
            for(var g:gates)if(Math.abs(g.row-index)<6)reject("登墙口靠近城门通道，请沿墙移开");
            var step=new Stair(index,row.forward(),inward(row.forward()));stairs.add(step);
            for(int across=-1;across<=2;across++)for(int side=depth();side<=depth()+24;side++)column(row.at().relative(step.forward(),across).relative(step.inward(),side),point.getY());
        }
        samples=List.copyOf(columns.values());
    }
    private void append(BlockPos a,BlockPos b,int segment){
        long dx=Math.abs((long)b.getX()-a.getX()),dz=Math.abs((long)b.getZ()-a.getZ());
        if(dx+dz>MAX_ROUTE || route.size()+dx+dz>MAX_ROUTE)reject("单次墙线过长，请分期提交（最多1024格基准线）");
        int sx=Integer.compare(b.getX(),a.getX()),sz=Integer.compare(b.getZ(),a.getZ()),x=a.getX(),z=a.getZ();long ix=0,iz=0;
        if(route.isEmpty())route.add(new Row(a,direction(a,b),segment));
        while(ix<dx || iz<dz){
            if(ix<dx && (iz==dz || (2*ix+1)*dz<=(2*iz+1)*dx)){x+=sx;ix++;}else{z+=sz;iz++;}
            int y=(int)Math.round(a.getY()+((long)b.getY()-a.getY())*(double)(ix+iz)/Math.max(1,dx+dz));
            route.add(new Row(new BlockPos(x,y,z),direction(a,b),segment));
        }
    }
    private int nearestRow(BlockPos p){int selected=0;long best=Long.MAX_VALUE;for(int i=0;i<route.size();i++){long d=horizontalDistance(p,route.get(i).at());if(d<best){best=d;selected=i;}}return selected;}
    private Column column(BlockPos p,int reference){
        long k=key(p);var c=columns.get(k);if(c==null){if(columns.size()>=MAX_COLUMNS)reject("墙线勘察范围超过8192列，请分期提交");c=new Column(p,reference);columns.put(k,c);}return c;
    }
    private void addWall(BlockPos p,int row){
        var c=column(p,route.get(row).at().getY());c.required=true;c.wall=true;wall.add(key(p));
        if(c.owner<0 || horizontalDistance(p,route.get(row).at())<horizontalDistance(p,route.get(c.owner).at()))c.owner=row;
    }

    /** Budget counts individual surface probes, grading candidates and construction columns. */
    public void survey(ServerLevel level,SettlementRecord settlement,int budget){
        if(!problem.isEmpty() || snapshot!=null)return;
        long deadline=System.nanoTime()+2_000_000L;int work=Math.max(1,Math.min(256,budget));
        try{
            do {
                if(phase==0){if(sampleCursor<samples.size()){if(sample(level,settlement,samples.get(sampleCursor)))sampleCursor++;}
                    else {beginGrade(level,settlement);phase=1;}}
                else if(phase==1){if(gradeRow<route.size())grade();else {chooseHeights();resolveGeometry(level);phase=2;}}
                else if(phase==2){if(foundationCursor<buildColumns.size()){if(foundation(level,settlement,buildColumns.get(foundationCursor)))foundationCursor++;}else phase=3;}
                else if(phase==3){
                    if(buildCursor<buildColumns.size())build(level,buildColumns.get(buildCursor++));
                    else if(detailRow<route.size()){
                        if(detailRow==0)prepareDetailClearance();
                        detail(level,settlement,detailRow++);
                    }else {finishStructure(level,settlement);phase=4;}
                }
                else if(phase==4){
                    if(checkCursor<checks.size()){
                        var p=checks.get(checkCursor++);String error=BlueprintService.validateCustomCell(level,settlement,ConstructionWorkArea.template(candidate.template()),p,clearances);
                        if(!error.isEmpty())reject(error);
                    }else {snapshot=candidate;cutBlocks=clearances.size();phase=5;return;}
                }
            }while(--work>0 && System.nanoTime()<deadline);
        }catch(IllegalArgumentException failure){problem=failure.getMessage();}
    }
    private boolean sample(ServerLevel level,SettlementRecord s,Column c){
        if(!c.started){
            c.started=true;
            if(!s.contains(c.at.atY(c.reference)) || !level.hasChunkAt(c.at)){c.unavailable="超出领地或区块未加载";if(c.required)reject(c.unavailable+"："+c.at.toShortString());return true;}
            if(InstantTerrainService.reserved(s,c.at)){
                var oldFoot=!layout.standaloneGate()&&layout.gates().isEmpty()?WallJunctions.surveyedFoot(s,c.at):null;
                if(oldFoot!=null){c.ground=oldFoot-1;c.groundState=Blocks.DIRT.defaultBlockState();return true;}
                c.unavailable="与正式建筑、桥梁或已登记设施冲突";if(c.required)reject(c.unavailable+"："+c.at.toShortString());return true;
            }
            c.road=RoadSpaceData.get(level).columnHeight(c.at);
            c.scan=Math.min(level.getMaxBuildHeight()-1,level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,c.at.getX(),c.at.getZ())-1);
        }
        if(c.scan<level.getMinBuildHeight() || c.scanned++>=96){c.unavailable="96格地表勘察内没有合适地面";if(c.required)reject(c.unavailable+"："+c.at.toShortString());return true;}
        var p=c.at.atY(c.scan--);var state=level.getBlockState(p);
        if(!state.getFluidState().isEmpty()){c.unavailable="墙线或门口平台遇到水体，请绕行或结束墙段";if(c.required)reject(c.unavailable+"："+p.toShortString());return true;}
        if(state.is(BlockTags.LOGS) || state.is(BlockTags.LEAVES) || TerrainSurface.barrier(state))return false;
        if(TerrainSurface.ground(level,p,state)){c.ground=p.getY();c.groundState=state;return true;}
        return false;
    }
    private void beginGrade(ServerLevel level,SettlementRecord settlement){
        naturals=new int[route.size()];heights=new int[route.size()];
        var byOwner=new ArrayList<List<Integer>>(route.size());for(int i=0;i<route.size();i++)byOwner.add(new ArrayList<>());
        for(var c:columns.values())if(c.wall && c.owner>=0 && c.ground!=Integer.MIN_VALUE)byOwner.get(c.owner).add(c.ground);
        for(int i=0;i<route.size();i++){
            var local=byOwner.get(i);Collections.sort(local);
            var center=columns.get(key(route.get(i).at()));int surface=local.isEmpty()?center.ground:local.get(local.size()/2);
            naturals[i]=surface+4+layout.heightOffset();
        }
        // The first selected grade is authoritative. Short terrain fluctuations
        // are absorbed by foundations; the far end does not force another rise.
        int[] raw=naturals.clone();
        for(int i=1;i<naturals.length;i++){
            var window=new ArrayList<Integer>();for(int j=Math.max(0,i-6);j<=Math.min(raw.length-1,i+6);j++)window.add(raw[j]);
            Collections.sort(window);naturals[i]=window.get(window.size()/2);
        }
        if(!layout.standaloneGate())fixedDecks.put(0,naturals[0]);
        if(!layout.standaloneGate()&&layout.gates().isEmpty())for(var c:columns.values())if(c.wall&&c.owner>=0){
            var oldFoot=WallJunctions.surveyedFoot(settlement,c.at);if(oldFoot==null)continue;
            int deck=oldFoot+4;var prior=fixedDecks.put(c.owner,deck);
            if(prior!=null&&prior!=deck&&c.owner!=0)reject("交汇处已有墙脚高度不同，请移动墙线");
        }
        if(layout.stone() && !layout.standaloneGate() && !closed){
            var ports=existingWalks(settlement);
            pinConnection(0,route.getFirst().forward().getOpposite(),ports);
            pinConnection(route.size()-1,route.getLast().forward(),ports);
        }
        for(var g:gates){
            Integer fixed=null;var ground=new ArrayList<Integer>();
            for(int across=-1;across<=1;across++)for(int side=-3;side<depth()+3;side++){
                var c=columns.get(key(g.at(across,side,0)));ground.add(c.ground);
                if(c.road!=null){
                    if(fixed!=null && !fixed.equals(c.road))reject("城门平台跨越不同道路高度，请将门移到水平路段");fixed=c.road;
                    var state=level.getBlockState(c.at.atY(c.road));var shape=state.getCollisionShape(level,c.at.atY(c.road));
                    boolean dirtPath=state.is(Blocks.DIRT_PATH);
                    boolean fullTop=!shape.isEmpty() && Block.isFaceFull(shape,Direction.UP) && shape.max(Direction.Axis.Y)==1;
                    if(!state.getFluidState().isEmpty() || state.getBlock() instanceof StairBlock || state.getBlock() instanceof SlabBlock || !(dirtPath || fullTop))
                        reject("城门需水平路面（土径或完整地面），不能放在道路台阶或半砖上");
                }
            }
            Collections.sort(ground);int suggested=ground.get(ground.size()/2);
            g.surface=g.intent.surface()==Integer.MIN_VALUE?(fixed==null?suggested:fixed):g.intent.surface();
            if(fixed!=null && fixed!=g.surface)reject("城门标高与既有道路不同，请使用道路实际高度："+fixed);
            if(Math.abs((long)g.surface-suggested)>16)reject("城门调高超出当前16格支撑方案，请移动门位");
            int shoulder=layout.standaloneGate()?3:4;
            for(int d=-shoulder;d<=shoulder;d++){
                int target=g.surface+(Math.abs(d)<=1?5:4);Integer old=fixedDecks.put(g.row+d,target);
                if(old!=null && old!=target)reject("城门肩部标高相互冲突，请拉开门位");
            }
        }
    }
    private static Map<Long,Integer> existingWalks(SettlementRecord s){
        var out=new HashMap<Long,Integer>();
        for(var b:s.buildings())if(b.active()&&!b.demolitionQueued()&&FortificationService.type(b.type()))addWalks(BlueprintTemplates.createForBuilding(b),out);
        for(var b:s.formalBlueprints())if(!b.cancellationQueued()&&FortificationService.type(b.type()))addWalks(BlueprintTemplates.create(b),out);
        return out;
    }
    private static void addWalks(BuildingBlueprintTemplate t,Map<Long,Integer> out){
        var data=CustomTemplateSnapshot.fortificationData(t);
        for(long packed:data.getLongArray("WalkFloors")){var p=BlockPos.of(packed);out.put(key(p),p.getY());}
        if(data.getLongArray("WalkFloors").length==0)FortificationGroundContract.feet(t).forEach((k,y)->{
            var p=BlockPos.of(k).atY(y+4);var floor=t.placementAt(p);
            if(floor==null||!floor.state().is(Blocks.STONE_BRICKS))return;
            for(int dy=1;dy<=2;dy++){var above=t.placementAt(p.above(dy));if(above!=null&&above.mode().isFinalStructure()&&!above.state().isAir())return;}
            out.put(k,p.getY());
        });
    }
    private void pinConnection(int index,Direction outward,Map<Long,Integer> ports){
        var row=route.get(index);var n=inward(row.forward());Integer deck=null;int connected=0;
        for(int side=1;side<=2;side++){
            var at=row.at().relative(n,side);var target=ports.get(key(at.relative(outward)));
            if(target!=null){if(deck!=null&&!deck.equals(target))reject("接墙处墙顶不平，请移到城门的水平接头");deck=target;connected++;}
        }
        if(connected==0)return;
        if(connected!=2)reject("接墙处需要对齐两格宽步道，请对齐城门两侧");
        fixedDecks.put(index,deck);for(int side=1;side<=2;side++)walk.add(key(row.at().relative(n,side)));
    }
    private void grade(){
        if(gradeCandidates==null){
            var fixed=fixedDecks.get(gradeRow);var candidates=new ArrayList<Integer>();
            if(fixed!=null)candidates.add(fixed);else for(int dy=-3;dy<=3;dy++)candidates.add(naturals[gradeRow]+dy);
            gradeCandidates=candidates;gradeCandidate=0;gradeLayer=new LinkedHashMap<>();
        }
        int y=gradeCandidates.get(gradeCandidate++);double earth=Math.pow(y-naturals[gradeRow],2)*2;
        if(gradeRow==0)gradeLayer.put(new GradeKey(y,0,0,3,0),new GradeValue(earth,null));
        else for(var old:grades.getLast().entrySet()){
            var k=old.getKey();int rise=y-k.y();if(Math.abs(rise)>1)continue;
            if(rise!=0 && (landingRows.contains(gradeRow)||landingRows.contains(gradeRow-1)))continue;
            boolean gateShoulder=gates.stream().anyMatch(g->Math.abs(g.row-gradeRow)<=6);
            if(rise!=0 && k.slope()==0 && k.trend()!=0 && k.flat()<8 && !gateShoulder)continue;
            if(rise!=0 && k.flight()>=4 && k.flat()<3)continue;
            if(rise!=0 && k.trend()!=0 && rise!=k.trend() && k.flat()<3)continue;
            int flight=rise==0?k.flight():k.flat()>=3?1:k.flight()+1,flat=rise==0?Math.min(12,k.flat()+1):1;
            int trend=rise==0?k.trend():rise;
            double cost=old.getValue().cost()+earth+Math.abs(rise)*32+(rise!=k.slope()?12:0)+(rise!=0&&k.trend()!=0&&rise!=k.trend()?96:0);
            var next=new GradeKey(y,rise,flight,flat,trend);var prior=gradeLayer.get(next);
            if(prior==null || cost<prior.cost())gradeLayer.put(next,new GradeValue(cost,k));
        }
        if(gradeCandidate==gradeCandidates.size()){
            if(gradeLayer.isEmpty())reject("这段坡度或转角放不下连续步道与平台，请增加沿坡折点或移动门位："+route.get(gradeRow).at().toShortString());
            grades.add(gradeLayer);gradeCandidates=null;gradeLayer=null;gradeRow++;
        }
    }
    private void chooseHeights(){
        GradeKey selected=grades.getLast().entrySet().stream().min(Comparator.comparingDouble((Map.Entry<GradeKey,GradeValue> e)->e.getValue().cost()).thenComparingInt(e->e.getKey().y())).orElseThrow().getKey();
        for(int i=route.size()-1;i>=0;i--){heights[i]=selected.y();selected=grades.get(i).get(selected).previous();}
        if(closed && Math.abs(heights[0]-heights[heights.length-1])>1)reject("闭合接头高差过大，请调整闭合点或沿坡走向");
        grades.clear();
    }
    private void resolveGeometry(ServerLevel level){
        for(long k:wall){var c=columns.get(k);c.deck=heights[c.owner];}
        // Offset strips can overlap at a diagonal corner. Propagate only upward,
        // by the smallest amount needed for a one-block adjacent rise.
        for(int pass=0;pass<16;pass++){
            boolean changed=false;
            for(long k:wall){var c=columns.get(k);for(var d:Direction.Plane.HORIZONTAL){var n=columns.get(key(c.at.relative(d)));if(n==null||!n.wall||n.deck==null)continue;
                if(n.deck>c.deck+1){if(fixedDecks.containsKey(c.owner))reject("城门连接肩部与坡地转角冲突，请移动门位");c.deck=n.deck-1;changed=true;}
            }}
            if(!changed)break;if(pass==15)reject("墙顶坡度无法在局部连续衔接，请调整折点");
        }
        for(var g:gates){
            for(int across=-1;across<=1;across++)for(int side=-3;side<depth()+3;side++){
                var c=columns.get(key(g.at(across,side,0)));c.platform=true;c.required=true;
                if(side<0 || side>=depth()){c.deck=g.surface;c.wall=false;walk.remove(key(c.at));}
                else c.deck=g.surface+5;
                var floor=c.at.atY(g.surface);g.floors.add(floor);gateFloors.add(floor);
            }
            entrances.add(new BlueprintEntrance(g.at(0,-3,g.surface+1),g.outward));
            entrances.add(new BlueprintEntrance(g.at(0,depth()+2,g.surface+1),g.outward.getOpposite()));
        }
        for(var stair:stairs)resolveStair(stair);
        if(entrances.isEmpty()){
            Row first=route.getFirst();Direction inner=inward(first.forward());var c=columns.get(key(first.at()));
            entrances.add(new BlueprintEntrance(first.at().relative(inner,depth()).atY(c.deck-3),inner));
        }
        for(long k:wall){var c=columns.get(k);if(c.deck!=null){int cut=c.ground-(c.deck-4),fill=(c.deck-4)-c.ground;maxCut=Math.max(maxCut,cut);maxFill=Math.max(maxFill,fill);if(fill>2)deepColumns++;}}
        for(var c:columns.values())if(c.exterior&&c.ground!=Integer.MIN_VALUE){int row=nearestRow(c.at);if(c.ground+1>=heights[row]-1){warnings.add("墙边需要降坡；黄色墙脚带已约束公共整地，请开启整地后修整");break;}}
        if(deepColumns>0 || maxCut>2)warnings.add("包含较大土方：最大补高"+maxFill+"格、局部切入地面"+maxCut+"格，请审阅实物预览");
        buildColumns=columns.values().stream().filter(c->c.deck!=null).toList();
        for(var c:buildColumns)if(!c.unavailable.isEmpty())reject(c.unavailable+"："+c.at.toShortString());
        for(var c:buildColumns)if(c.road!=null && !gateFloorColumns.contains(key(c.at)))reject("墙体、转角或登墙梯与道路冲突，请移动墙线或在此设置城门："+c.at.toShortString());
        if(layout.stone() && walk.isEmpty())reject("墙线过短或转角过密，放不下两格墙顶步道");
    }
    private void resolveStair(Stair stair){
        Row row=route.get(stair.row());int deck=heights[stair.row()];int selected=-1,best=Integer.MAX_VALUE;
        for(int rise=1;rise<=12;rise++){
            int length=rise+((rise-1)/4)*3+3;
            var c=columns.get(key(row.at().relative(stair.inward(),depth()+length-1)));
            if(c==null||c.ground==Integer.MIN_VALUE||!c.unavailable.isEmpty())continue;
            int earth=Math.abs(deck-rise-c.ground);if(earth<=2 && earth<best){selected=rise;best=earth;}
        }
        if(selected<0)reject("登墙口内侧放不下双宽楼梯和平台，请沿墙换位置");
        int current=deck,flight=0,side=depth();
        for(int step=0;step<selected;step++){
            if(flight==4){for(int landing=0;landing<3;landing++,side++)stairColumn(row,stair,side,current,null);flight=0;}
            stairColumn(row,stair,side++,current,stair.inward().getOpposite());current--;flight++;
        }
        for(int landing=0;landing<3;landing++)stairColumn(row,stair,side++,current,null);
        for(int across=0;across<2;across++){
            var p=row.at().relative(stair.forward(),across).relative(stair.inward(),depth()-1);stairOpenings.add(key(p));walk.add(key(p));
            var c=columns.get(key(p));if(c==null || !c.wall)reject("登墙口未接到完整墙面");
            if(c.deck!=deck)reject("登墙口跨越墙顶高差，请移到水平墙段");
        }
    }
    private void stairColumn(Row row,Stair stair,int side,int deck,Direction facing){
        for(int across=-1;across<=2;across++){
            var c=columns.get(key(row.at().relative(stair.forward(),across).relative(stair.inward(),side)));
            if(c==null)reject("登墙梯超出勘察范围");
            if(c.wall || c.platform || c.stair)reject("登墙梯与墙身、门口或另一条楼梯重叠");
            c.stair=true;c.rail=across<0 || across>1;c.required=true;c.deck=deck;c.topState=facing==null || c.rail?Blocks.STONE_BRICKS.defaultBlockState():Blocks.STONE_BRICK_STAIRS.defaultBlockState().setValue(StairBlock.FACING,facing);
        }
    }
    private boolean foundation(ServerLevel level,SettlementRecord s,Column c){
        int foot=foot(c);
        if(c.bottom==null){
            if(!s.contains(c.at.atY(foot)) || !level.hasChunkAt(c.at) || level.isOutsideBuildHeight(c.at.atY(c.deck+4)))reject("墙身或基础超出已加载领地/建造高度："+c.at.toShortString());
            c.bottom=foot;c.scanned=0;
        }
        var below=c.at.atY(foot-1-c.scanned++);
        if(c.scanned>SUPPORT_DEPTH || level.isOutsideBuildHeight(below))reject("墙脚下16格内没有真实支撑，请移动墙线："+c.at.toShortString());
        var state=level.getBlockState(below);if(!state.getFluidState().isEmpty())reject("基础遇到水体，请调整墙线："+below.toShortString());
        if(FarmEarthworkPlan.support(level,below) && !state.is(BlockTags.LOGS)&&!state.is(BlockTags.LEAVES)){
            c.bottom=below.getY()+1;return true;
        }
        return false;
    }
    private int foot(Column c){
        for(var g:gates)if(g.floors.contains(c.at.atY(g.surface)))return g.surface;
        return c.stair || c.platform&&!c.wall?Math.min(c.deck,c.ground):c.deck-4;
    }
    private void put(BlockPos p,BlockState state){
        cells.put(p.immutable(),state);
        if(cells.size()>CustomTemplateSnapshot.MAX_BLOCKS)reject("本次城墙超过32768个施工方块，请分期提交");
    }
    private void build(ServerLevel level,Column c){
        Gate gate=null;boolean tunnel=false;int floor=0;
        for(var g:gates)if(g.floors.contains(c.at.atY(g.surface))){gate=g;floor=g.surface;tunnel=c.wall;break;}
        int top=c.deck;
        for(int y=c.bottom;y<=top;y++){
            if(tunnel && y>floor && y<floor+5)continue;
            BlockState state=layout.stone()?Blocks.STONE_BRICKS.defaultBlockState():Blocks.SPRUCE_LOG.defaultBlockState();
            if(gate!=null && y<=floor)state=Blocks.COBBLESTONE.defaultBlockState();
            if(gate!=null && y==floor && c.road!=null)state=level.getBlockState(c.at.atY(floor));
            if(c.stair && y==top)state=c.topState;
            put(c.at.atY(y),state);if(y>c.ground && y<=foot(c))fillBlocks++;
        }
        if(layout.stone() && c.wall){
            boolean interior=walk.contains(key(c.at));
            if(interior){
                var higher=new ArrayList<Direction>();
                for(var d:Direction.Plane.HORIZONTAL){var n=columns.get(key(c.at.relative(d)));if(n!=null && n.wall && walk.contains(key(n.at)) && n.deck>top)higher.add(d);}
                if(higher.isEmpty())walkFloors.add(c.at.atY(top));
                else {
                    if(higher.stream().anyMatch(d->columns.get(key(c.at.relative(d))).deck>top+1))reject("墙顶相邻高差超过一级，请移动折点");
                    Direction facing=higher.getFirst();BlockState state=Blocks.STONE_BRICK_STAIRS.defaultBlockState().setValue(StairBlock.FACING,facing);
                    if(higher.contains(facing.getCounterClockWise()))state=state.setValue(StairBlock.SHAPE,StairsShape.INNER_LEFT);
                    else if(higher.contains(facing.getClockWise()))state=state.setValue(StairBlock.SHAPE,StairsShape.INNER_RIGHT);
                    if(higher.contains(facing.getOpposite()))reject("墙顶出现双向夹坡，请调整折点或城门位置");
                    put(c.at.atY(top+1),state);walkFloors.add(c.at.atY(top+1));
                }
            }else if(!stairOpenings.contains(key(c.at))){
                put(c.at.atY(top+1),Blocks.STONE_BRICKS.defaultBlockState());
                if((c.at.getX()+c.at.getZ())%2==0)put(c.at.atY(top+2),Blocks.STONE_BRICKS.defaultBlockState());
            }
        }
        if(c.stair && !c.rail)walkFloors.add(c.at.atY(top));
        if(c.rail)put(c.at.atY(top+1),Blocks.STONE_BRICK_WALL.defaultBlockState());
    }
    private void prepareDetailClearance(){
        for(var g:gates)for(int across=-1;across<=1;across++)for(int y=1;y<=4;y++){
            var state=ModBlocks.CITY_GATE_PANEL.get().defaultBlockState().setValue(CityGateBlock.FACING,g.outward)
                    .setValue(CityGateBlock.COLUMN,across+1).setValue(CityGateBlock.ROW,y-1)
                    .setValue(CityGateBlock.OPEN,true).setValue(CityGateBlock.MODE,0);
            put(g.at(across,layout.stone()?1:0,g.surface+y),state);
        }
        for(var p:walkFloors){detailClearance.add(p);detailClearance.add(p.above());detailClearance.add(p.above(2));}
        for(var p:gateFloors)for(int h=0;h<=4;h++)detailClearance.add(p.above(h));
        for(var e:entrances)for(int d=-1;d<=1;d++)for(int h=0;h<=1;h++)detailClearance.add(e.position().relative(e.outward(),d).above(h));
        for(var c:buildColumns)if(c.stair || c.rail)accessColumns.add(key(c.at));
        for(var entry:cells.entrySet())if(entry.getValue().getBlock() instanceof StairBlock
                || entry.getValue().is(Blocks.STONE_BRICK_WALL))accessColumns.add(key(entry.getKey()));
    }
    private void detail(ServerLevel level,SettlementRecord settlement,int index){
        var row=route.get(index);
        for(var gate:gates)if(Math.abs(index-gate.row)<=3){
            var along=gate.outward.getClockWise();
            int across=(row.at().getX()-gate.intent.position().getX())*along.getStepX()
                    +(row.at().getZ()-gate.intent.position().getZ())*along.getStepZ();
            FortificationDetails.apply(layout.stone()?"gate_stone":"gate_wood",across+4,gate.at(across,0,gate.surface),
                    along,gate.outward.getOpposite(),level,settlement,cells,this::detailProtected,detailFeet,detailCells);
            return;
        }
        int foot=heights[index]-4;
        FortificationDetails.apply(layout.stone()?"wall_stone":"wall_wood",FortificationDetails.wallCourse(index,route.size()),
                row.at().atY(foot),row.forward(),inward(row.forward()),level,settlement,cells,this::detailProtected,detailFeet,detailCells);
    }
    private boolean detailProtected(BlockPos p){return detailClearance.contains(p)||accessColumns.contains(key(p));}
    private void finishStructure(ServerLevel level,SettlementRecord s){
        var resolved=new ListTag();
        for(var g:gates){
            var tag=new CompoundTag();tag.putLong("Center",g.intent.position().atY(g.surface).asLong());tag.putInt("Surface",g.surface);tag.putString("Facing",g.outward.getName());tag.putInt("Depth",depth());
            tag.putLongArray("Floors",g.floors.stream().mapToLong(BlockPos::asLong).toArray());tag.putLong("EntranceOutside",g.at(0,-3,g.surface+1).asLong());tag.putLong("EntranceInside",g.at(0,depth()+2,g.surface+1).asLong());resolved.add(tag);
        }
        if(layout.standaloneGate()){
            var g=gates.getFirst();var lateral=g.outward.getClockWise();var center=g.intent.position();
            cells.keySet().removeIf(p->Math.abs((p.getX()-center.getX())*lateral.getStepX()+(p.getZ()-center.getZ())*lateral.getStepZ())>3);
            walkFloors.removeIf(p->!cells.containsKey(p));
        }
        var metadata=layout.save();metadata.put("ResolvedGates",resolved);metadata.putLongArray("WalkFloors",walkFloors.stream().mapToLong(BlockPos::asLong).toArray());
        metadata.putInt("GroundProfileVersion",FortificationGroundContract.VERSION);
        var profiles=new LinkedHashMap<Long,Integer>();
        for(var c:buildColumns)if(cells.containsKey(c.at.atY(c.deck)))profiles.put(key(c.at),c.stair?c.deck:foot(c));
        metadata.putLongArray("CoreGroundProfiles",profiles.entrySet().stream().mapToLong(e->BlockPos.of(e.getKey()).atY(e.getValue()).asLong()).toArray());
        detailFeet.forEach(profiles::putIfAbsent);
        metadata.putLongArray("GroundProfiles",profiles.entrySet().stream().mapToLong(e->BlockPos.of(e.getKey()).atY(e.getValue()).asLong()).toArray());
        metadata.putLongArray("ArchitectureDetails",detailCells.stream().mapToLong(Long::longValue).toArray());
        metadata.putLongArray("AccessStairColumns",accessColumns.stream().mapToLong(Long::longValue).toArray());
        metadata.putInt("MaximumFill",maxFill);metadata.putInt("MaximumCut",maxCut);
        var placements=cells.entrySet().stream().map(e->new BlueprintPlacement(e.getKey(),e.getValue(),e.getValue().getBlock().asItem())).toList();
        BlockPos anchor=placements.stream().map(BlueprintPlacement::position).filter(p->s.buildingAt(p)==null&&s.blueprintAt(p)==null).findFirst()
                .orElseThrow(()->new IllegalArgumentException("墙线没有可用登记点"));Direction facing=gates.isEmpty()?inward(route.getFirst().forward()).getOpposite():gates.getFirst().outward;
        String name=layout.standaloneGate()?(layout.stone()?"独立石城门":"独立木城门"):(layout.stone()?"石城墙":"木寨墙")+(gates.isEmpty()?"":"与城门");
        candidate=CustomTemplateSnapshot.createFortification(name,gates.isEmpty()?BuildingType.CITY_WALL:BuildingType.CITY_GATE,anchor,facing,placements,entrances,metadata);
        candidate=WallJunctions.preview(s,candidate);
        String exitProblem=FortificationConstruction.planningProblem(level,candidate.template());if(!exitProblem.isEmpty())reject(exitProblem);
        var work=ConstructionWorkArea.template(candidate.template());String conflict=BlueprintService.validateProjectionReservations(s,work);if(!conflict.isEmpty())reject(conflict);
        checks=work.placements();
    }
    public String description(){
        if(!problem.isEmpty())return problem;
        if(snapshot==null)return "正在逐段勘察墙基、地形、门口及施工占地，尚未安排施工";
        if(layout.standaloneGate())return (layout.stone()?"独立石城门":"独立木城门")+"：7格宽，门洞3格净宽、4格净高，内外各3格水平平台。\n城门单独计料施工；可从两侧继续接墙。\n共"+snapshot.template().requirements().values().stream().mapToInt(Integer::intValue).sum()+"份结构材料，清障"+cutBlocks+"格。";
        return (layout.stone()?"石城墙":"木寨墙")+"，基准线"+route.size()+"格，"+layout.nodes().size()+"节点，城门"+gates.size()+"座，登墙口"+stairs.size()+"处。\n"
                +"共"+snapshot.template().placements().size()+"个施工方块，清障"+cutBlocks+"格，补高基础"+fillBlocks+"格。\n"
                +"城门3格净宽、4格净高，内外各有3格水平落脚平台；门外完整道路需另行接通。\n"
                +(warnings.isEmpty()?"":String.join("\n",new LinkedHashSet<>(warnings))+"\n")
                +"确认时从仓库扣除建材，缺料不登记。";
    }
}
