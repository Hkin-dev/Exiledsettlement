package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.terrain.TerrainSurface;
import com.hkin.exiledsettlement.blueprint.BlueprintService;
import com.hkin.exiledsettlement.blueprint.BlueprintTemplates;
import com.hkin.exiledsettlement.building.BuildingType;
import com.hkin.exiledsettlement.terrain.TerrainConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.EnumMap;
import java.util.Map;
import java.util.List;
import java.util.SequencedSet;

import static com.hkin.exiledsettlement.building.BuildingType.*;

/** A separate cursor per objective. A temporarily busy plot is not a failed
 * terrain survey. No claim, debit or world mutation is kept between passes. */
final class AutonomySurvey {
    private static final int INNER_SITES = 15*15;
    /** Each pass visits the full grid once. The small camp has no second,
     * larger grid. Try compact farmland before accepting any timber work. */
    private record Pattern(int span, int openEnd, int woodedStart, int end) {
        static Pattern forSite(SettlementRecord town, BuildingType type) {
            int radius=Math.clamp(town.boundaryRadiusChunks(),2,4);
            int span=radius*8-1;
            int count=span*span;
            int open=count==INNER_SITES ? INNER_SITES : INNER_SITES+count;
            int compact=open+(type.isDynamicArea() ? count : 0);
            return new Pattern(span,open,compact,compact+(town.natural() ? count : 0));
        }
    }
    /** An excavation and an embankment have separate costs. Measure every
     * column against the same camp floor, regardless of scan direction.
     * Search the nearest, flattest ground first. Fields stay low to avoid a
     * second topsoil layer. Only fixed sites in the detailed natural survey
     * can use both sides of the two-block grading envelope, after a full pass. */
    private record Grade(int cut, int fill) {
        private static final int MAX_RISE = 6;

        static Grade budget(boolean field, boolean detailed, int round, int cursor) {
            if (round==0 && cursor<100) return field ? new Grade(1,0) : new Grade(0,1);
            if (round==0 && cursor<INNER_SITES) return new Grade(1,1);
            if (field) return new Grade(2,1);
            return detailed && round>0 ? new Grade(2,2) : new Grade(1,2);
        }

        boolean fits(int low, int high, int campFloor) {
            return low>=campFloor-MAX_RISE && high<=campFloor+MAX_RISE && high-cut<=low+fill;
        }

        int platform(int low, int high, boolean field) {
            return Math.clamp(Math.floorDiv(low+high+(field ? 0 : 1),2),high-cut,low+fill);
        }
    }
    private static final int SITES_PER_PASS = 4;
    private static final int ACCESS_ATTEMPTS = 15;
    private final EnumMap<BuildingType,Progress> objectives=new EnumMap<>(BuildingType.class);

    private List<BuildingType> goals = List.of();
    private PioneerSite.Field firstField;
    void offer(PioneerSite.Field field){firstField=field;}

    /** A preference among autonomous proposals only. It does not claim land,
     * change player permissions, commit materials or bypass a fresh survey. */
    private static final List<Direction> ADJACENT=List.of(Direction.NORTH,Direction.SOUTH,
            Direction.EAST,Direction.WEST);

    private static final class Progress {
        int cursor;
        int offset;
        boolean refine;
        int round;
        int waits,attempts,quoted;
        Bid best;
        String shortage="";
        Request request;
        long retryAt;
        BlueprintService.Admission last;
        AutonomyPlot preferred;
        Pattern pattern;
        boolean detailedSurvey;
        void advance() {
            waits=0;
            if (refine && offset<ADJACENT.size()) {
                offset++;
                return;
            }
            offset=0;
            refine=false;
            cursor++;
        }
    }

    // Nothing here owns land or inventory. Keep only enough information to
    // repeat the full site and quotation checks immediately before ordering.
    private record Candidate(BlockPos center,Direction facing,int side,Grade grade,boolean wooded) {}
    private record Bid(BuildingType type,Candidate location,AutonomyPlot plot,BlockPos anchor,BlockPos far,
                       BlueprintService.AutonomousQuote price,int travel,int fill,int cut,long pass) {
        double score(SiteEconomy.Supply stock){
            return SiteEconomy.score(stock,type,price,travel,fill,cut);
        }
    }
    record Decision(Step step,BuildingType type,String detail){}
    private long pass;
    private static final int COMPARISON_PASSES=14;
    private static final int ALTERNATIVES=3;

    /** Group proposals by the service they provide. A slow house or an
     * unfunded large field cannot hide a smaller affordable alternative.
     * Only count turns in which this town can really be surveyed. */
    private String bedFor="",housingWait="";
    private long housingCheck;
    Decision decide(TownPlan plan,SequencedSet<BuildingType> priorities,String additionalBedFor){
        var town=plan.town;
        long now=plan.level.getGameTime();
        pass++;
        objectives.entrySet().removeIf(e->!priorities.contains(e.getKey())
                || !e.getValue().pattern.equals(Pattern.forSite(town,e.getKey())));
        if(!bedFor.equals(additionalBedFor)){
            bedFor=additionalBedFor;
            housingWait="";
            housingCheck=0;
        }
        // Search positions and prices are proposals. A failed path check
        // suspends only that proposal; it never discards rival housing bids.
        boolean blocked=!bedFor.isEmpty() && now<housingCheck && town.housingCapacity()>=plan.people;
        goals=priorities.stream().filter(t->!blocked || !t.isHouse()).toList();
        if(goals.isEmpty() && blocked && priorities.stream().anyMatch(BuildingType::isHouse))
            return new Decision(Step.WAITING,HOUSE,housingWait);
        var supply=SiteEconomy.supply(plan);
        // Every eighth survey also visits a deferred service. A blocked
        // earlier objective never monopolises the whole exploration budget.
        var services=new java.util.LinkedHashSet<SiteEconomy.Need>();
        for(var type:goals)if(available(type,now) || best(type)!=null)services.add(SiteEconomy.need(type));
        if(services.isEmpty())return null;
        var need=services.getFirst();
        if(services.size()>1 && pass%8==0)
            need=List.copyOf(services).get(1+(int)((pass/8-1)%(services.size()-1)));
        int found=0;
        long first=Long.MAX_VALUE;
        Bid winner=null;
        BuildingType next=null;
        int fewest=Integer.MAX_VALUE;
        for(var type:goals){
            if(SiteEconomy.need(type)!=need)continue;
            var progress=objectives.computeIfAbsent(type,k->new Progress());
            progress.pattern=Pattern.forSite(town,type);
            if(progress.best!=null){
                first=Math.min(first,progress.best.pass);
                found+=progress.quoted;
                if(winner==null || progress.best.score(supply)<winner.score(supply))winner=progress.best;
            }
            if(available(type,now) && progress.attempts<fewest){next=type;fewest=progress.attempts;}
        }
        if(winner!=null && (next==null || found>=ALTERNATIVES || pass-first>=COMPARISON_PASSES))
            return submit(plan,winner,found);
        if(next==null)return null;
        var progress=objectives.get(next);
        progress.attempts++;
        var held=waiting(next,town.ledger().ticks());
        if(held!=null && com.hkin.exiledsettlement.building.ConstructionOrder.withdraw(
                plan.level,town,held.bill,null,next).isEmpty()){
            // A site skipped because of a real shortage does not go to
            // the back of a multi-thousand-location survey after delivery.
            progress.request=null;
            progress.last=evaluate(plan,next,progress,held.site,null,supply);
            if(progress.best!=null)return new Decision(Step.SURVEY,next,"");
            if(progress.detailedSurvey)return new Decision(Step.SURVEY,next,"");
        }
        var step=advance(plan,next,supply);
        // The first food plot has already been compared in the founding
        // survey. Do not spend another selection window on it.
        if(progress.best!=null && next==FARM_FIELD && plan.sites(FARM_FIELD).isEmpty())
            return submit(plan,progress.best,1);
        return new Decision(step,next,step==Step.SHORT?progress.shortage:"");
    }
    private Bid best(BuildingType type){
        var p=objectives.get(type);
        return p==null?null:p.best;
    }
    /** Only a concrete, surveyed plot can compete for material. Keep its
     * address with the price, so a new delivery can reopen this exact bid
     * and the last check before harvest can detect an intervening edit. */
    private record Request(BuildingType purpose,Candidate site,BlockPos anchor,BlockPos far,
                           Map<net.minecraft.world.item.Item,Integer> bill,long expires) {
        int weight(){
            return com.hkin.exiledsettlement.blueprint.PrimaryMaterials.display(bill,true)
                    .values().stream().mapToInt(Integer::intValue).sum();
        }
    }
    private Request waiting(BuildingType type,long elapsed){
        var p=objectives.get(type);
        return p==null || !goals.contains(type) || p.best!=null || p.request==null
                || p.request.expires()<elapsed ? null : p.request;
    }
    Map<net.minecraft.world.item.Item,Integer> foodPlot(SettlementRecord town){
        if(!goals.contains(FARM_FIELD))return Map.of();
        var ready=best(FARM_FIELD);
        if(ready!=null)return ready.price.bill();
        var request=waiting(FARM_FIELD,town.ledger().ticks());
        return request==null?Map.of():request.bill();
    }
    /** A building is not evidence that its deliveries are reaching the
     * stores. Give the existing producer and its cargo the first chance.
     * Wilderness gathering is restricted to foundation industries and
     * a surveyed replacement food supply, never speculative upgrades. */
    boolean shortOf(ServerLevel level,SettlementRecord town,net.minecraft.world.item.Item group){
        if(!town.natural() || town.creativeCoreInstalled() || !town.construction.clear()
                || town.community().evacuation || !town.autonomous())return false;
        var supply=group==net.minecraft.world.item.Items.OAK_LOG?TREE_FARM:MINE;
        if(AutonomyBudget.funded(town,supply) && !town.ledger().drySource(town,group))return false;
        for(var type:goals){
            var request=waiting(type,town.ledger().ticks());
            if(request==null || type!=FARM_FIELD && AutonomyBudget.funded(town,type))continue;
            var quote=BlueprintService.quoteAutonomous(level,town,type,request.anchor,request.far,request.site.facing);
            if(quote.state()!=BlueprintService.Admission.SHORT || !quote.bill().equals(request.bill))continue;
            if(com.hkin.exiledsettlement.blueprint.PrimaryMaterials.display(quote.shortage(),true)
                    .getOrDefault(group,0)>0)return true;
        }
        return false;
    }
    boolean missingSource(long elapsed){
        return goals.stream().anyMatch(type->waiting(type,elapsed)!=null);
    }
    int pendingIron(){
        var bid=best(SAWMILL);
        return bid==null ? 0:bid.price.bill().getOrDefault(net.minecraft.world.item.Items.IRON_INGOT,0);
    }
    private Decision submit(TownPlan plan,Bid bid,int found){
        // Homeless residents have an immediate claim. Extra housing for a
        // prospective worker requires a live, independently reachable job.
        // A quote kept from yesterday cannot authorise this payment.
        if(bid.type.isHouse() && plan.town.housingCapacity()>=plan.people){
            if(plan.town.housingCapacity()>plan.people || bedFor.isEmpty()
                    || !plan.supply.canGrow() || !plan.shifts.observed())
                return new Decision(Step.WAITING,bid.type,"待复核住房需求");
            housingWait=plan.shifts.hiringBlocker(plan,bedFor);
            if(!housingWait.isEmpty()){
                housingCheck=plan.level.getGameTime()+200;
                return new Decision(Step.WAITING,bid.type,housingWait);
            }
        }
        var p=objectives.get(bid.type);
        var result=evaluate(plan,bid.type,p,bid.location,bid,SiteEconomy.supply(plan));
        p.last=result;
        if(result==BlueprintService.Admission.ORDERED){
            // A new building occupies land, material and workers. None of
            // the contemporaneous estimates may be used to commit another.
            objectives.clear();
            return new Decision(Step.ORDERED,bid.type,"比较 "+found+" 处，预计填土 "+bid.fill+" 格");
        }
        if((result==BlueprintService.Admission.OCCUPIED || result==BlueprintService.Admission.LOADING)
                && ++p.waits<ACCESS_ATTEMPTS)
            return new Decision(result==BlueprintService.Admission.OCCUPIED?Step.OCCUPIED:Step.LOADING,bid.type,"");
        p.best=null;p.quoted=0;p.waits=0;
        if(result==BlueprintService.Admission.SHORT){
            p.retryAt=plan.level.getGameTime()+200;
            return new Decision(Step.SHORT,bid.type,p.shortage);
        }
        p.preferred=null;
        return new Decision(Step.SURVEY,bid.type,"");
    }

    private boolean heldForEarlierGoal(BuildingType type, AutonomyPlot plot) {
        for (var other:goals) {
            if (other==type) break;
            if(SiteEconomy.need(other)==SiteEconomy.need(type))continue;
            var waiting=objectives.get(other);
            if (waiting!=null && waiting.preferred!=null
                    && waiting.preferred.overlaps(plot.min(),plot.max())) return true;
        }
        return false;
    }

    boolean available(BuildingType type,long now) {
        var p=objectives.get(type);
        return p==null || p.retryAt<=now;
    }

    String idleReason(long now) {
        boolean delayed=false;
        for (var p:objectives.values()) {
            if (p.retryAt<=now) continue;
            if (p.last==BlueprintService.Admission.SHORT) return "等待建材";
            delayed=true;
        }
        return delayed ? "等待重新勘察" : "维持生产";
    }

    enum Step { ORDERED, SURVEY, OCCUPIED, LOADING, SHORT, EXHAUSTED, WAITING }

    private Step advance(TownPlan plan,BuildingType type,SiteEconomy.Supply supply) {
        var town=plan.town;
        var level=plan.level;
        var p=objectives.computeIfAbsent(type,k->new Progress());
        var pattern=Pattern.forSite(town,type);
        p.pattern=pattern;
        p.detailedSurvey=false;
        for (int i=0;i<SITES_PER_PASS;i++) {
            // A detour or a whole-tree check gets the remaining budget for this pass.
            if (p.detailedSurvey) break;
            p.preferred=p.best==null?null:p.best.plot;
            p.last=explore(plan,type,p,pattern,supply);
            switch (p.last) {
                case READY -> {
                    p.advance();
                    wrap(p,pattern,level.getGameTime());
                    return Step.SURVEY;
                }
                case ORDERED -> throw new IllegalStateException("Survey committed an order");
                case SHORT -> {
                    p.advance();
                    if(!wrap(p,pattern,level.getGameTime()))p.retryAt=level.getGameTime()+200;
                    return Step.SHORT;
                }
                case LOADING, OCCUPIED -> {
                    // Count active decisions, not time spent unloaded or waiting for a slot.
                    if (++p.waits<ACCESS_ATTEMPTS)
                        return p.last==BlueprintService.Admission.LOADING ? Step.LOADING : Step.OCCUPIED;
                }
                case UNSUITABLE -> {}
            }
            p.advance();
            if(wrap(p,pattern,level.getGameTime()))return Step.EXHAUSTED;
            if (p.cursor==INNER_SITES || p.cursor==pattern.openEnd() || p.cursor==pattern.woodedStart()) break;
        }
        return Step.SURVEY;
    }

    private boolean wrap(Progress p,Pattern pattern,long now){
        if(p.cursor<pattern.end())return false;
        p.cursor=0;
        p.round++;
        p.retryAt=now+24000;
        return true;
    }

    /** The planner will grade the public shoulders too. A flat roof of a cliff can
     * otherwise send every free worker to the riverbed for the very first fill.
     * Read only already loaded columns, including any loose layers below the surface. */
    static boolean safeShoulders(ServerLevel level, BlockPos min, BlockPos max, int height, boolean field) {
        int platform = TerrainConfig.MARGIN.get();
        int margin = Math.max(platform, TerrainConfig.PUBLIC_MARGIN.get());
        for (int x=min.getX()-margin; x<=max.getX()+margin; x++) {
            for (int z=min.getZ()-margin; z<=max.getZ()+margin; z++) {
                int dx=Math.max(0,Math.max(min.getX()-x,x-max.getX()));
                int dz=Math.max(0,Math.max(min.getZ()-z,z-max.getZ()));
                if (dx+dz==0) continue;
                if (!level.hasChunkAt(new BlockPos(x,0,z))) return false;
                int surface=level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,x,z)-1;
                // Allow a gradual slope away from the work area. A distant
                // corner of the public survey is not the builder's doorstep.
                // Field crews work right out to the fence and take repeated trips
                // around it. Prefer gentler outdoor shoulders for these sites.
                int drop=Math.max(dx,dz)<=platform ? 3 : field ? 5 : Math.min(10,3+(dx+dz)/2);
                if (height-surface>drop) return false;
                // Public grading can disturb loose terrain outside the plot.
                var at=new BlockPos(x,surface,z);
                if (TerrainSurface.unstableSediment(level,at,level.getBlockState(at))) return false;
            }
        }
        return true;
    }

    private static boolean directApproach(ServerLevel level, SettlementRecord s, BlockPos center, int height) {
        // Inspect the three-wide approach as well as the two ends. Roofs and
        // normal hills may be walked around, but avoid crossing open drops.
        var core=s.corePosition();
        int dx=center.getX()-core.getX(), dz=center.getZ()-core.getZ();
        int length=Math.max(Math.abs(dx),Math.abs(dz));
        for (int i=1; i<length; i++) {
            double f=(double)i/length;
            int x=core.getX()+(int)Math.round(dx*f), z=core.getZ()+(int)Math.round(dz*f);
            double grade=(core.getY()-1)*(1-f)+height*f;
            for (int j=-1; j<=1; j++) {
                int u=x+(Math.abs(dx)<Math.abs(dz)?j:0);
                int v=z+(Math.abs(dx)<Math.abs(dz)?0:j);
                if (!level.hasChunkAt(new BlockPos(u,0,v))) return false;
                int surface=level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,u,v)-1;
                var at=new BlockPos(u,surface,v);
                if (grade-surface>3 || s.community().danger(at)
                        || TerrainSurface.unstableSediment(level,at,level.getBlockState(at))
                        || (j==0 && !level.getFluidState(at).isEmpty()
                        && !level.getFluidState(at.below()).isEmpty())) return false;
            }
        }
        return true;
    }

    /** Raw sandstone directly under a sand cap is part of the excavated
     * stratum. Never treat exposed, cut, smooth or decorative masonry as sand. */
    static boolean buriedSandstone(ServerLevel level, BlockPos at) {
        if (!level.getBlockState(at).is(Blocks.SANDSTONE)) return false;
        var top=level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,at).below();
        if (top.getY()<=at.getY() || !level.getBlockState(top).is(Blocks.SAND)) return false;
        for (int y=at.getY()+1;y<top.getY();y++) {
            var over=level.getBlockState(at.atY(y));
            if (!over.is(Blocks.SAND) && !over.is(Blocks.SANDSTONE)) return false;
        }
        return true;
    }

    private BlueprintService.Admission explore(TownPlan plan,BuildingType type,Progress progress,
            Pattern pattern,SiteEconomy.Supply supply) {
        var s=plan.town;
        int n=progress.cursor, round=progress.round;
        int span = n < INNER_SITES ? 15 : pattern.span();
        boolean wooded=n>=pattern.woodedStart();
        int index = Math.floorMod((long)n*97, span*span);
        // Each 4 x 4 cell eventually sees every offset and orientation, even
        // when an earlier rotation found no practical entrance.
        var center = s.corePosition().offset((index%span-span/2)*4 + (round & 3),0,
                (index/span-span/2)*4 + ((round * 3 + (round >>> 2)) & 3));
        Direction facing = Direction.getNearest(s.corePosition().getX()-center.getX(),0,s.corePosition().getZ()-center.getZ());
        if (!facing.getAxis().isHorizontal()) facing=Direction.SOUTH;
        for (int i=0; i<((round + (round >>> 4)) & 3); i++) facing = facing.getClockWise();
        // Keep the facing. A translated proposal still goes through every
        // height, permission, approach, occupation and price check afresh.
        if (progress.offset!=0) center=center.relative(ADJACENT.get(progress.offset-1));
        int side = AutonomyBudget.preferredSide(type);
        if (type.isDynamicArea() && n >= pattern.openEnd()) side = Math.max(type.minimumAreaSize(),side-2);
        if(type==FARM_FIELD && firstField!=null){
            var field=firstField;
            firstField=null;
            side=field.last().getX()-field.first().getX()+1;
            facing=field.facing();
            center=field.first().offset((side-1)/2,0,(side-1)/2);
        }
        var candidate=new Candidate(center,facing,side,Grade.budget(type.isDynamicArea(),wooded,round,n),wooded);
        return evaluate(plan,type,progress,candidate,null,supply);
    }

    private BlueprintService.Admission evaluate(TownPlan plan,BuildingType type,Progress progress,
            Candidate site,Bid selected,SiteEconomy.Supply supply) {
        var level=plan.level;
        var s=plan.town;
        var origin=BlockPos.ZERO;
        var center=site.center;
        var facing=site.facing;
        int side=site.side;
        boolean wooded=site.wooded;
        var base = type.isDynamicArea() ? BlueprintTemplates.createArea(type,origin,origin.offset(side-1,0,side-1),facing)
                : BlueprintTemplates.create(type,origin,facing);
        var offset = center.offset(-(base.minCorner().getX()+base.maxCorner().getX())/2,0,
                -(base.minCorner().getZ()+base.maxCorner().getZ())/2);
        var min = base.minCorner().offset(offset);
        var max = base.maxCorner().offset(offset);
        if (!s.contains(min) || !s.contains(max)) return BlueprintService.Admission.UNSUITABLE;
        var plot=new AutonomyPlot(min,max);
        if (heldForEarlierGoal(type,plot) || !plot.available(s))
            return BlueprintService.Admission.UNSUITABLE;
        var grade=site.grade;
        var heights=new int[(max.getX()-min.getX()+1)*(max.getZ()-min.getZ()+1)];
        int count=0;
        int campFloor=s.corePosition().getY()-1;
        int low=Integer.MAX_VALUE, high=Integer.MIN_VALUE;
        for (int x=min.getX(); x<=max.getX(); x++) for (int z=min.getZ(); z<=max.getZ(); z++) {
            var column=new BlockPos(x,0,z);
            if (!level.hasChunkAt(column) || s.community().danger(column)) return BlueprintService.Admission.UNSUITABLE;
            var ground=level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,column).below();
            if (wooded) ground=AutonomyWoodland.surface(level,ground);
            if (s.decorations().forbidden(ground) || s.terrain().suppressed.contains(ground.asLong())) return BlueprintService.Admission.UNSUITABLE;
            var block=level.getBlockState(ground);
            if (!block.is(BlockTags.DIRT) && !block.is(Blocks.STONE) && !block.is(Blocks.GRAVEL)
                    && !block.is(Blocks.SAND)) return BlueprintService.Admission.UNSUITABLE;
            if (TerrainSurface.unstableSediment(level,ground,block)) return BlueprintService.Admission.UNSUITABLE;
            heights[count++]=ground.getY();
            low=Math.min(low,ground.getY());
            high=Math.max(high,ground.getY());
            if (!grade.fits(low,high,campFloor)) return BlueprintService.Admission.UNSUITABLE;
        }
        int height=grade.platform(low,high,type.isDynamicArea());
        if (!safeShoulders(level,min,max,height,type.isDynamicArea())) return BlueprintService.Admission.UNSUITABLE;
        // When both banks need two blocks of work, prove a reversible walk
        // to the shoulder even if there is no ravine on the straight line.
        if (high-height==2 && height-low==2 || !directApproach(level,s,center,height)) {
            if (!wooded) return BlueprintService.Admission.UNSUITABLE;
            progress.detailedSurvey=true;
            if (!SurveyAccess.detour(level,s,min,max,height)) return BlueprintService.Admission.UNSUITABLE;
        }
        var anchor=offset.atY(height+1);
        // The normal manual planner permits clearing existing structures. Autonomous
        // orders must restrict the entire excavation and headroom to natural terrain.
        int bottom = anchor.getY()+base.minCorner().getY();
        int top = Math.max(anchor.getY()+base.maxCorner().getY(),anchor.getY()+5);
        var woodland=wooded ? new AutonomyWoodland(level,s) : null;
        for (var pos : BlockPos.betweenClosed(min.atY(bottom),max.atY(top))) {
            if (!level.getWorldBorder().isWithinBounds(pos)) return BlueprintService.Admission.UNSUITABLE;
            var state = level.getBlockState(pos);
            if (state.isAir()) continue;
            if (state.hasBlockEntity() || !state.getFluidState().isEmpty()
                    || TerrainSurface.unstableSediment(level,pos,state)) return BlueprintService.Admission.UNSUITABLE;
            if (state.is(BlockTags.DIRT) || state.is(BlockTags.BASE_STONE_OVERWORLD)
                    || state.is(Blocks.GRAVEL) || state.is(Blocks.SAND) || state.is(Blocks.SNOW)
                    || state.is(Blocks.SHORT_GRASS) || state.is(Blocks.TALL_GRASS)
                    || state.is(BlockTags.FLOWERS) || state.is(Blocks.FERN) || state.is(Blocks.LARGE_FERN)
                    || state.is(Blocks.SANDSTONE) && s.natural() && buriedSandstone(level,pos)
                    || state.is(BlockTags.COAL_ORES) || state.is(BlockTags.IRON_ORES)
                    || state.is(BlockTags.COPPER_ORES)) continue;
            if (woodland!=null && com.hkin.exiledsettlement.citizen.TreeSurvey.candidate(state)) {
                progress.detailedSurvey=true;
                if (woodland.eligible(pos)) continue;
            }
            return BlueprintService.Admission.UNSUITABLE;
        }
        if(type==FISHING_HUT){
            progress.detailedSurvey=true;
            if(!FishingGround.proposal(level,s,anchor,min,max,height))return BlueprintService.Admission.UNSUITABLE;
        }
        if(type==HUNTING_LODGE && !com.hkin.exiledsettlement.citizen.CitizenWorkService.huntingAvailable(level,s,anchor))
            return BlueprintService.Admission.UNSUITABLE;
        var far=type.isDynamicArea() ? anchor.offset(side-1,0,side-1) : anchor;
        if (wooded && !type.isDynamicArea()) {
            progress.refine=true;
            progress.detailedSurvey=true;
        }
        if(selected!=null){
            if(!selected.anchor.equals(anchor) || !selected.far.equals(far))return BlueprintService.Admission.UNSUITABLE;
            return BlueprintService.acceptAutonomous(level,s,type,anchor,far,facing,selected.price);
        }
        var price=BlueprintService.quoteAutonomous(level,s,type,anchor,far,facing);
        if(price.state()==BlueprintService.Admission.SHORT){
            if(s.natural() && AutonomyBudget.SOURCES.contains(type)
                    && (!AutonomyBudget.funded(s,type) || type==FARM_FIELD && plan.foodPressure)){
                var request=new Request(type,site,anchor,far,price.bill(),s.ledger().ticks()+2400);
                if(progress.request==null || progress.request.expires()<s.ledger().ticks()
                        || request.weight()<progress.request.weight())progress.request=request;
            }
            progress.shortage=com.hkin.exiledsettlement.blueprint.CivilMaterials.describe(price.shortage());
            progress.preferred=plot;
            return BlueprintService.Admission.SHORT;
        }
        if(price.state()!=BlueprintService.Admission.READY && price.state()!=BlueprintService.Admission.OCCUPIED)
            return price.state();
        int cut=0,fill=0;
        for(int y:heights){cut+=Math.max(0,y-height);fill+=Math.max(0,height-y);}
        var bid=new Bid(type,site,plot,anchor,far,price,center.atY(height+1).distManhattan(s.corePosition()),fill,cut,
                progress.best==null?pass:progress.best.pass);
        if(progress.best==null || bid.score(supply)<progress.best.score(supply))progress.best=bid;
        progress.quoted++;
        progress.preferred=progress.best.plot;
        return BlueprintService.Admission.READY;
    }
}
