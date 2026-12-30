package com.hkin.exiledsettlement.gametest;

import com.hkin.exiledsettlement.ExiledSettlementMod;
import com.hkin.exiledsettlement.citizen.ConstructionPlanningBudget;
import com.hkin.exiledsettlement.citizen.SettlementCitizenEntity;
import com.hkin.exiledsettlement.registry.ModEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The same tests also run over the old R2 runtime: all commits use its existing
 * production entry, without linking to the newly introduced timing wrapper.
 * A nearly spent slice makes even a short real search cross the existing limit;
 * these are budget/behavior assertions, not a wall-clock performance benchmark.
 */
@net.neoforged.fml.common.EventBusSubscriber(modid = ExiledSettlementMod.MOD_ID,
        bus = net.neoforged.fml.common.EventBusSubscriber.Bus.MOD)
@GameTestHolder("exiledsettlement_performance")
@PrefixGameTestTemplate(false)
public final class CommitNavigationBudgetPerformanceGameTests {
    private static final long LIMIT = 2_000_000L;
    private static final long ALMOST_SPENT = LIMIT - 1L;
    private static final Method COMMIT = method(SettlementCitizenEntity.class,
            "commitProbedDestination", BlockPos.class, double.class);
    private static final Field NAVIGATION = field(Mob.class, "navigation");

    private CommitNavigationBudgetPerformanceGameTests() { }

    @net.neoforged.bus.api.SubscribeEvent
    public static void register(RegisterGameTestsEvent event) {
        if ("performance0181".equals(System.getProperty("exiledsettlement.testSuite")))
            event.register(CommitNavigationBudgetPerformanceGameTests.class);
    }

    @GameTest(templateNamespace = "exiledsettlement_performance", template = "empty",
            batch = "perf_commit_success", timeoutTicks = 80)
    public static void committedPathSpendsTimeBeforeNextUncachedProbe(GameTestHelper h) {
        Fixture f = new Fixture(h, 0, 80, 1);
        try {
            var actor = f.actors.getFirst();
            BlockPos target = f.origin.offset(23, 0, 5);
            try (var scope = ConstructionPlanningBudget.begin(actor, f.task)) {
                setNanos(scope, ALMOST_SPENT);
                h.assertTrue(commit(actor, target), "Real reachable destination was not committed");
                assertExactLivePath(h, actor, target);
                diagnostic("success", f, actor, scope);
                assertDeferredProbe(h, actor, target.north(), "successful live commit");
                h.assertTrue(ConstructionPlanningBudget.snapshot(f.level, actor.getUUID()).residentPaths() == 1,
                        "Commit was charged twice or deferred probe consumed a path slot");
                h.assertTrue(nanos(scope) >= LIMIT, "Successful live search time was not charged");
            }
            pass(h, "commit_success_time");
        } finally { f.finish(); }
    }

    @GameTest(templateNamespace = "exiledsettlement_performance", template = "empty",
            batch = "perf_commit_shared", timeoutTicks = 100)
    public static void committedTimeIsSharedAndAdmissionRecoversNextRealTick(GameTestHelper h) {
        Fixture f = new Fixture(h, 1, 100, 2);
        var first = f.actors.getFirst();
        var second = f.actors.get(1);
        long[] committedTick = {Long.MIN_VALUE};
        h.startSequence().thenWaitUntil(() -> h.assertTrue(
                first.tickCount >= 2 && second.tickCount >= 2 && first.onGround() && second.onGround(),
                "Residents have not naturally entered grounded entity ticking"))
                .thenExecute(() -> {
            try {
                committedTick[0] = f.level.getGameTime();
                try (var scope = ConstructionPlanningBudget.begin(first, f.task)) {
                    setNanos(scope, ALMOST_SPENT);
                    h.assertTrue(commit(first, f.origin.offset(23, 0, 5)), "First resident did not commit a real path");
                }
                try (var scope = ConstructionPlanningBudget.begin(second, f.task)) {
                    diagnostic("shared", f, second, scope);
                    assertDeferredProbe(h, second, f.origin.offset(23, 0, 7), "another resident's committed time");
                    h.assertTrue(ConstructionPlanningBudget.snapshot(f.level, second.getUUID()).residentPaths() == 0,
                            "Rejected resident consumed a path slot");
                }
            } catch (RuntimeException | Error failure) { f.finish(); throw failure; }
        }).thenExecuteAfter(1, () -> {
            try {
                h.assertTrue(f.level.getGameTime() == committedTick[0] + 1L,
                        "Recovery did not occur on the immediately following real server tick");
                try (var scope = ConstructionPlanningBudget.begin(second, f.task)) {
                    h.assertTrue(nanos(scope) == 0L, "Prior tick's committed time leaked into the new slice");
                    BlockPos target = f.origin.offset(23, 0, 7);
                    System.out.println("PERF0181_COMMIT_RECOVERY tick=" + f.level.getGameTime()
                            + " actorTicks=" + second.tickCount + " pos=" + second.position()
                            + " onGround=" + second.onGround());
                    h.assertTrue(commit(second, target), "Waiting resident did not resume a real navigation commit");
                    assertExactLivePath(h, second, target);
                    h.assertTrue(ConstructionPlanningBudget.snapshot(f.level, second.getUUID()).residentPaths() == 1,
                            "Next tick commit was not charged exactly once");
                }
                pass(h, "commit_shared_next_tick");
            } finally { f.finish(); }
        });
    }

    @GameTest(templateNamespace = "exiledsettlement_performance", template = "empty",
            batch = "perf_commit_movement", timeoutTicks = 200)
    public static void commitYieldKeepsLiveMovementRouteTaskAndHeldCargo(GameTestHelper h) {
        Fixture f = new Fixture(h, 2, 200, 1);
        var actor = f.actors.getFirst();
        BlockPos target = f.origin.offset(23, 0, 5);
        actor.beginConstructionRouteTask(f.task, target);
        actor.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.COBBLESTONE, 7));
        Path original;
        Vec3 start = actor.position();
        try {
            try (var scope = ConstructionPlanningBudget.begin(actor, f.task)) {
                setNanos(scope, ALMOST_SPENT);
                h.assertTrue(commit(actor, target), "Movement fixture did not commit a real path");
                original = actor.getNavigation().getPath();
                assertDeferredProbe(h, actor, target.north(), "moving resident's committed time");
                boolean deferredCommit = false;
                try { commit(actor, target.south()); }
                catch (ConstructionPlanningBudget.Deferred expected) { deferredCommit = true; }
                h.assertTrue(deferredCommit, "Spent slice allowed a second navigation commit");
                assertMovementState(h, actor, original, target, f.task);
            }
        } catch (RuntimeException | Error failure) { f.finish(); throw failure; }
        h.startSequence().thenWaitUntil(() -> {
            assertMovementState(h, actor, original, target, f.task);
            h.assertTrue(actor.position().distanceToSqr(start) > 0.25D,
                    "Resident has not continued real movement after the planning yield");
        }).thenExecute(() -> {
            try {
                System.out.println("PERF0181_COMMIT_MOVEMENT distance=" + actor.position().distanceTo(start));
                pass(h, "commit_preserves_live_movement");
            } finally { f.finish(); }
        });
    }

    @GameTest(templateNamespace = "exiledsettlement_performance", template = "empty",
            batch = "perf_commit_unreachable", timeoutTicks = 80)
    public static void unreachableRealCommitStillSpendsTimeAndKeepsExistingPath(GameTestHelper h) {
        Fixture f = new Fixture(h, 3, 80, 1);
        try {
            var actor = f.actors.getFirst();
            BlockPos enclosed = f.origin.offset(17, 0, 11);
            for (BlockPos cell : BlockPos.betweenClosed(enclosed.offset(-1, 0, -1), enclosed.offset(1, 3, 1)))
                if (cell.getX() != enclosed.getX() || cell.getZ() != enclosed.getZ())
                    f.level.setBlock(cell, net.minecraft.world.level.block.Blocks.STONE_BRICKS.defaultBlockState(), 2);
            h.assertTrue(commit(actor, f.origin.offset(23, 0, 5)), "Initial active path was not reachable");
            Path original = actor.getNavigation().getPath();
            try (var scope = ConstructionPlanningBudget.begin(actor, f.task)) {
                setNanos(scope, ALMOST_SPENT);
                h.assertTrue(!commit(actor, enclosed), "Commit crossed a real closed stone enclosure");
                h.assertTrue(actor.getNavigation().getPath() == original,
                        "Unreachable commit replaced the already running path");
                diagnostic("unreachable", f, actor, scope);
                assertDeferredProbe(h, actor, enclosed.east(3), "unreachable real search");
                h.assertTrue(nanos(scope) >= LIMIT, "Unreachable search time was not charged");
            }
            pass(h, "commit_unreachable_time");
        } finally { f.finish(); }
    }

    @GameTest(templateNamespace = "exiledsettlement_performance", template = "empty",
            batch = "perf_commit_failure", timeoutTicks = 80)
    public static void nullAndThrowingCalculationsAreChargedAndExceptionIdentitySurvives(GameTestHelper h) {
        Fixture f = new Fixture(h, 4, 80, 1);
        var actor = f.actors.getFirst();
        PathNavigation original = actor.getNavigation();
        RuntimeException sentinel = new IllegalStateException("intentional commit timing fixture");
        try {
            for (boolean throwing : new boolean[]{false, true}) {
                FailureNavigation injected = new FailureNavigation(actor, f.level, throwing ? sentinel : null);
                set(NAVIGATION, actor, injected);
                try (var scope = ConstructionPlanningBudget.begin(actor, f.task)) {
                    setNanos(scope, ALMOST_SPENT);
                    if (throwing) {
                        RuntimeException observed = null;
                        try { commit(actor, f.origin.offset(23, 0, 5)); }
                        catch (RuntimeException failure) { observed = failure; }
                        h.assertTrue(observed == sentinel, "Commit timing changed or swallowed the original exception");
                    } else {
                        h.assertTrue(!commit(actor, f.origin.offset(23, 0, 5)), "Null path unexpectedly committed");
                    }
                    h.assertTrue(injected.calls == 1, "Calculation was skipped, duplicated or cached");
                    diagnostic(throwing ? "exception" : "null", f, actor, scope);
                    assertDeferredProbe(h, actor, f.origin.offset(20, 0, throwing ? 8 : 9),
                            throwing ? "throwing calculation" : "null calculation");
                    h.assertTrue(nanos(scope) >= LIMIT, "Unsuccessful calculation time was not charged");
                }
            }
            pass(h, "commit_null_exception_time");
        } finally { set(NAVIGATION, actor, original); f.finish(); }
    }

    @GameTest(templateNamespace = "exiledsettlement_performance", template = "empty",
            batch = "perf_commit_unscoped", timeoutTicks = 80)
    public static void unscopedAndOtherResidentCommitsKeepTheirOriginalBehavior(GameTestHelper h) {
        Fixture f = new Fixture(h, 5, 80, 2);
        try {
            var first = f.actors.getFirst();
            var other = f.actors.get(1);
            Object budget;
            try (var scope = ConstructionPlanningBudget.begin(first, f.task)) {
                setNanos(scope, LIMIT);
                budget = get(field(scope.getClass(), "budget"), scope);
            }
            var before = ConstructionPlanningBudget.snapshot(f.level, first.getUUID());
            h.assertTrue(commit(first, f.origin.offset(23, 0, 5)), "Ordinary unscoped navigation was budget-blocked");
            assertExactLivePath(h, first, f.origin.offset(23, 0, 5));
            try (var scope = ConstructionPlanningBudget.begin(first, f.task)) {
                h.assertTrue(commit(other, f.origin.offset(23, 0, 7)), "Another resident inherited the active scope");
                assertExactLivePath(h, other, f.origin.offset(23, 0, 7));
                h.assertTrue(nanos(scope) == LIMIT, "Nonmatching scope charged ordinary navigation time");
            }
            h.assertTrue(((Number) get(field(budget.getClass(), "nanos"), budget)).longValue() == LIMIT,
                    "Unscoped commit changed the construction time budget");
            h.assertTrue(ConstructionPlanningBudget.snapshot(f.level, first.getUUID()).equals(before),
                    "Unscoped commit changed construction counts or memo state");
            pass(h, "commit_non_scope_unchanged");
        } finally { f.finish(); }
    }

    private static void assertDeferredProbe(GameTestHelper h, SettlementCitizenEntity actor,
                                            BlockPos target, String cause) {
        int[] executions = {0};
        boolean deferred = false;
        try {
            ConstructionPlanningBudget.probe(actor, target, () -> { executions[0]++; return null; });
        } catch (ConstructionPlanningBudget.Deferred expected) { deferred = true; }
        h.assertTrue(deferred && executions[0] == 0,
                "Uncached probe ran after " + cause + ": deferred=" + deferred + " executions=" + executions[0]);
    }

    private static void assertExactLivePath(GameTestHelper h, SettlementCitizenEntity actor, BlockPos target) {
        Path path = actor.getNavigation().getPath();
        h.assertTrue(path != null && path.canReach() && target.equals(path.getTarget())
                        && target.equals(actor.getNavigation().getTargetPos()) && path.getEndNode() != null
                        && target.equals(path.getEndNode().asBlockPos()),
                "Committed path or future recomputation target changed");
    }

    private static void assertMovementState(GameTestHelper h, SettlementCitizenEntity actor,
                                            Path original, BlockPos target, UUID task) {
        h.assertTrue(actor.getNavigation().getPath() == original && !actor.getNavigation().isDone(),
                "Planning yield reset or stopped the active path");
        h.assertTrue(target.equals(actor.getNavigation().getTargetPos()), "Planning yield changed the live destination");
        h.assertTrue(task.equals(get(field(SettlementCitizenEntity.class, "constructionRouteTaskId"), actor))
                        && target.equals(get(field(SettlementCitizenEntity.class, "constructionRouteTaskTarget"), actor)),
                "Planning yield replaced the active construction route task");
        h.assertTrue(actor.getMainHandItem().is(Items.COBBLESTONE) && actor.getMainHandItem().getCount() == 7,
                "Planning yield altered held cargo");
    }

    private static boolean commit(SettlementCitizenEntity actor, BlockPos target) {
        try { return (boolean) COMMIT.invoke(actor, target, 0.70D); }
        catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof RuntimeException cause) throw cause;
            if (failure.getCause() instanceof Error cause) throw cause;
            throw new IllegalStateException(failure.getCause());
        } catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
    }

    private static void diagnostic(String kind, Fixture f, SettlementCitizenEntity actor,
                                   ConstructionPlanningBudget.Scope scope) {
        System.out.println("PERF0181_COMMIT kind=" + kind + " tick=" + f.level.getGameTime()
                + " seededNanos=" + ALMOST_SPENT + " chargedNanos=" + nanos(scope)
                + " residentPaths=" + ConstructionPlanningBudget.snapshot(f.level, actor.getUUID()).residentPaths());
    }

    private static long nanos(ConstructionPlanningBudget.Scope scope) {
        Object budget = get(field(scope.getClass(), "budget"), scope);
        return ((Number) get(field(budget.getClass(), "nanos"), budget)).longValue();
    }

    private static void setNanos(ConstructionPlanningBudget.Scope scope, long value) {
        Object budget = get(field(scope.getClass(), "budget"), scope);
        set(field(budget.getClass(), "nanos"), budget, value);
    }

    private static Field field(Class<?> type, String name) {
        try { Field field = type.getDeclaredField(name); field.setAccessible(true); return field; }
        catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
    }

    private static Method method(Class<?> type, String name, Class<?>... arguments) {
        try { Method method = type.getDeclaredMethod(name, arguments); method.setAccessible(true); return method; }
        catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
    }

    private static Object get(Field field, Object target) {
        try { return field.get(target); }
        catch (IllegalAccessException failure) { throw new IllegalStateException(failure); }
    }

    private static void set(Field field, Object target, Object value) {
        try { field.set(target, value); }
        catch (IllegalAccessException failure) { throw new IllegalStateException(failure); }
    }

    private static void pass(GameTestHelper h, String name) {
        System.out.println("PERF0181_PASS " + name);
        h.succeed();
    }

    /** Only this failure-boundary fixture substitutes a navigator; real route tests never do. */
    private static final class FailureNavigation extends GroundPathNavigation {
        private final RuntimeException failure;
        private int calls;
        FailureNavigation(Mob mob, ServerLevel level, RuntimeException failure) {
            super(mob, level);
            this.failure = failure;
        }
        @Override public Path createPath(BlockPos target, int accuracy) {
            calls++;
            long start = System.nanoTime();
            while (System.nanoTime() - start < 10_000L) Thread.onSpinWait();
            if (failure != null) throw failure;
            return null;
        }
    }

    private static final class Fixture {
        final ServerLevel level;
        final BlockPos origin;
        final UUID task = UUID.randomUUID();
        final List<SettlementCitizenEntity> actors = new ArrayList<>();
        final List<ChunkPos> ownedChunks = new ArrayList<>();
        boolean finished;

        Fixture(GameTestHelper h, int scenario, int timeout, int actorCount) {
            level = h.getLevel();
            origin = h.absolutePos(new BlockPos(4, 10, 4)).offset(786432 + scenario * 192, 0, 0);
            ChunkPos min = new ChunkPos(origin.offset(-18, 0, -18));
            ChunkPos max = new ChunkPos(origin.offset(43, 0, 32));
            for (int x = min.x; x <= max.x; x++) for (int z = min.z; z <= max.z; z++) {
                if (!level.getForcedChunks().contains(ChunkPos.asLong(x, z))) {
                    level.setChunkForced(x, z, true);
                    ownedChunks.add(new ChunkPos(x, z));
                }
                level.getChunk(x, z);
            }
            for (BlockPos cell : BlockPos.betweenClosed(origin.offset(-1, -1, -1), origin.offset(26, 5, 15)))
                level.setBlock(cell, cell.getY() < origin.getY()
                        ? net.minecraft.world.level.block.Blocks.STONE.defaultBlockState()
                        : net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2);
            for (int index = 0; index < actorCount; index++) {
                SettlementCitizenEntity actor = ModEntities.SETTLEMENT_CITIZEN.get().create(level);
                h.assertTrue(actor != null, "Could not create a navigation budget resident");
                BlockPos at = origin.offset(2, 0, 5 + 2 * index);
                actor.moveTo(at.getX() + 0.5D, at.getY(), at.getZ() + 0.5D, 0.0F, 0.0F);
                actor.setOnGround(true);
                actor.setInvulnerable(true);
                h.assertTrue(level.addFreshEntity(actor), "Could not spawn a navigation budget resident");
                actors.add(actor);
            }
            h.runAtTickTime(timeout - 1L, this::finish);
        }

        void finish() {
            if (finished) return;
            finished = true;
            for (var actor : actors) {
                ConstructionPlanningBudget.forget(level, actor.getUUID());
                actor.discard();
            }
            for (ChunkPos chunk : ownedChunks) level.setChunkForced(chunk.x, chunk.z, false);
        }
    }
}
