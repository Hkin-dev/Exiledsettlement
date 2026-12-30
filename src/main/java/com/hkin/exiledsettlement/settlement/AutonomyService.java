package com.hkin.exiledsettlement.settlement;

import com.hkin.exiledsettlement.blueprint.*;
import com.hkin.exiledsettlement.building.*;
import com.hkin.exiledsettlement.citizen.*;
import net.minecraft.server.level.ServerLevel;
import java.util.*;

import static com.hkin.exiledsettlement.building.BuildingType.*;

/** Plans autonomous work through the same recruitment, surveying and order services used by owners. */
public final class AutonomyService {
    static final int PLANNING_INTERVAL = 40;

    private static final Map<SettlementRecord, Search> SEARCH = new WeakHashMap<>();
    private static final class Search {
        final AutonomySurvey survey=new AutonomySurvey();
        String reason="", growth="", repair="", workHold="";
        long announce,nextAdmission;
        String obstacle="";
        boolean seedNeeded;
    }

    static Map<net.minecraft.world.item.Item,Integer> foodPlot(SettlementRecord town){
        var search=SEARCH.get(town);
        return search==null || town.community().constructionPaused()?Map.of():search.survey.foodPlot(town);
    }
    static int pendingIron(SettlementRecord town){
        var search=SEARCH.get(town);
        return search==null || !town.autonomous() || town.community().constructionPaused() ? 0:search.survey.pendingIron();
    }

    public static boolean missingSource(ServerLevel level,SettlementRecord town){
        var search=SEARCH.get(town);
        return search!=null && !town.community().constructionPaused() && (search.seedNeeded || search.survey.missingSource(town.ledger().ticks()));
    }
    public static boolean needsSurfaceSupply(ServerLevel level,SettlementRecord town,net.minecraft.world.item.Item group){
        var search=SEARCH.get(town);
        return search!=null && !town.community().constructionPaused() && (search.survey.shortOf(level,town,group)
                || group==net.minecraft.world.item.Items.OAK_LOG && search.seedNeeded && ForestrySupply.needsSeed(level,town));
    }
    public static String status(SettlementRecord town){
        if(!town.construction.clear())return town.construction.issue();
        var s=SEARCH.get(town);
        if(s==null)return "等待自治检查";
        String supply=PioneerHarvest.status(town);
        return s.reason+(s.seedNeeded?" · 林场缺树苗":"")+" · "+s.growth+(supply.isEmpty()?"":" · "+supply)
                +(s.repair.isEmpty()?"":" · "+s.repair)+(s.workHold.isEmpty()?"":" · "+s.workHold);
    }

    public static int report(net.minecraft.commands.CommandSourceStack source) {
        var level = source.getLevel();
        var towns = SettlementSavedData.get(level).settlements().stream()
                .filter(t -> t.active() && t.autonomous())
                .sorted(Comparator.comparingDouble(t -> t.corePosition().distToCenterSqr(source.getPosition())))
                .limit(12).toList();
        if (towns.isEmpty()) source.sendSuccess(() -> net.minecraft.network.chat.Component.literal("本维度暂无自治聚落"),false);
        for (var town : towns) {
            var status = SEARCH.get(town);
            int held = AutonomyTickets.held(level,town.id());
            boolean running=level.isPositionEntityTicking(town.corePosition());
            String state = running ? (held>0 ? "后台运行 "+held+" 区块" : "已加载运行")
                    : held>0 ? "加载中" : level.hasChunkAt(town.corePosition()) ? "仅加载地形" : "等待轮换";
            String text = (town.natural() ? "自然 · " : "自建 · ") + town.name() + "  " + town.corePosition().toShortString()
                    + "  " + town.aliveCitizenCount() + " 人  " + state
                    + (!running || status == null ? "" : "  " + status(town));
            source.sendSuccess(() -> net.minecraft.network.chat.Component.literal(text),false);
        }
        return towns.size();
    }

    static void initialField(SettlementRecord town,PioneerSite.Field plot) {
        SEARCH.computeIfAbsent(town,k->new Search()).survey.offer(plot);
    }

    public static void tick(ServerLevel level) {
        if (level.getGameTime() % PLANNING_INTERVAL != 0) return;
        var data = SettlementSavedData.get(level);
        for (var s : data.simulation(level)) {
            if (!s.active() || !s.autonomous() || s.aliveCitizenCount() == 0 || !level.hasChunkAt(s.corePosition())) continue;
            var search = SEARCH.computeIfAbsent(s,k -> new Search());
            search.repair=s.repairs.notice(level,s);
            search.workHold="";
            if (s.community().evacuation) {
                search.reason="避难中";search.growth="暂停接纳居民";s.ledger().resetDemand();
                continue;
            }
            if (s.level().next()!=null && s.operationalBuildingCount()>=s.level().buildingsForNextLevel()
                    && (s.level()==SettlementLevel.CAMP || s.aliveCitizenCount()>=s.level().populationCap()))
                SettlementProgressionService.upgradeChecked(data,s);

            var plan=new TownPlan(level,s);
            plan.shifts.apply(data);
            String active="";
            for(var order:plan.orders) {
                var name=typeLabel(order.type());
                var waiting=plan.holds.getOrDefault(order.id(),"");
                if(waiting.isEmpty()){
                    if(active.isEmpty())active="已下单 · "+name;
                }else if(search.workHold.isEmpty()){
                    search.workHold=name+waiting;
                }
            }
            var ledger=s.ledger();
            if(!s.construction.clear()){
                ledger.resetDemand();
                continue;
            }
            String vacancy=plan.shifts.shortage();
            long day=CommunityLifeService.day(level);
            boolean repeated=ledger.vacancy(vacancy,level.getGameTime(),level.getDayTime(),
                    plan.shifts.observed(),PLANNING_INTERVAL);
            boolean target=plan.people<AutonomyConfig.POPULATION.get();
            // A durable vacancy and a free bed are separate prerequisites.
            // The cooldown is for the transaction, not the survey cursor.
            String additionalBedFor="";
            if(!target)search.growth="已达自治目标";
            else if(!plan.supply.canGrow())search.growth=plan.supply.restriction();
            else if(!plan.shifts.observed())search.growth="等待复核在岗居民";
            else if(vacancy.isEmpty())search.growth="现有人手足够";
            else if(!SimulationShare.daylight(level.getDayTime()))search.growth="下一班复核缺工 · "+vacancy.split("/")[0];
            else if(!repeated)search.growth="核实缺工 · "+vacancy.split("/")[0]+"，已观察 "+ledger.uncoveredWork()+" 工作刻";
            else if(ledger.lastHire()>=0 && ledger.ticks()-ledger.lastHire()<TownLedger.DAY)
                search.growth="观察新居民安置与供给";
            else if(plan.people>=s.level().populationCap())search.growth="已达等级人口上限";
            else if(s.housingCapacity()<=plan.people){
                additionalBedFor=vacancy;
                search.growth="持续缺工 · "+vacancy.split("/")[0]+"，需可入住的房屋";
            }
            else if(level.getGameTime()<search.nextAdmission)search.growth=search.obstacle;
            else {
                String blocker=plan.shifts.hiringBlocker(plan,vacancy);
                if(!blocker.isEmpty()){
                    search.obstacle=blocker;

                }else{
                    var accepted=SettlementProgressionService.admit(level,data,s,true);
                    if(accepted.success()){
                        s.community().event(day,"连续缺工且余粮充足，接纳新居民 · "+vacancy.split("/")[0]);
                        search.growth="已接纳一人 · "+vacancy.split("/")[0];
                        data.touch();
                        continue;
                    }
                    search.obstacle=switch(accepted.reason()){
                        case "NOT_ENOUGH_FOOD" -> "入村费用或公共储备不足";
                        case "POPULATION_CAP_REACHED" -> "已达等级人口上限";
                        case "NO_HOUSING_CAPACITY" -> "需可入住的房屋";
                        default -> accepted.reason();
                    };
                }
                search.nextAdmission=level.getGameTime()+200;
                search.growth=search.obstacle;
            }
            // Keep the survey cursor and all paid orders. The food, haul and
            // heating shifts above still run while construction is suspended.
            if(s.community().constructionPaused()){
                search.reason="紧急保供 · 暂停新建、维修与拆除";
                search.seedNeeded=false;
                PioneerHarvest.idle(s);
                continue;
            }
            var goals=plan.projects(!additionalBedFor.isEmpty());
            long now=level.getGameTime();
            var decision=search.survey.decide(plan,goals,additionalBedFor);
            search.seedNeeded=ForestrySupply.needsSeed(level,s,plan.stock);
            if(!search.seedNeeded && !search.survey.missingSource(s.ledger().ticks()))PioneerHarvest.idle(s);
            if(decision==null){
                search.reason=plan.soilGap!=null ? typeLabel(plan.soilGap.order().type())
                        +"地基还缺泥土 × "+plan.soilGap.count()
                        :!active.isEmpty()?active
                    :!search.workHold.isEmpty()?"工单待处理"
                        :!plan.damaged.isEmpty()?"恢复现有设施 · "+typeLabel(plan.damaged.iterator().next())
                        :search.survey.idleReason(now);
                continue;
            }
            var step=decision.step();
            var type=decision.type();
            String facility=typeLabel(type);
            search.reason=switch (step) {
                case ORDERED -> "已下单 · "+facility;
                case SURVEY -> "选址中 · "+facility;
                case LOADING -> "等待地块加载 · "+facility;
                case OCCUPIED -> "等待工地腾空 · "+facility;
                case SHORT -> facility+"缺料 "+decision.detail();
                case WAITING -> decision.detail();
                case EXHAUSTED -> facility+"暂未找到合适空地";
            };
            if (step==AutonomySurvey.Step.ORDERED) {
                s.community().event(CommunityLifeService.day(level),"居民已安排施工 " + facility+" · "+decision.detail());
                data.touch();
            } else if (step==AutonomySurvey.Step.EXHAUSTED && now>=search.announce) {
                s.community().event(CommunityLifeService.day(level),search.reason);
                search.announce=now+24000;
                data.touch();
            }
        }
    }

    private static String typeLabel(BuildingType type) {
        return switch(type) {
            case FARM_FIELD -> "农田"; case TREE_FARM -> "树场"; case MINE -> "矿场";
            case HOUSE, HOUSE_2, HOUSE_3, COURTYARD_HOME, SPRUCE_HOME, GALLERY_HOME -> "住宅"; case TOOL_WORKSHOP -> "工具作坊"; case WAREHOUSE -> "仓库";
            case HUNTING_LODGE -> "猎人小屋"; case FISHING_HUT -> "渔屋"; case SAWMILL -> "锯木厂"; case SCHOOL -> "学校"; case RESTAURANT -> "餐厅"; case TAVERN -> "酒馆"; default -> "公共设施";
        };
    }

}
