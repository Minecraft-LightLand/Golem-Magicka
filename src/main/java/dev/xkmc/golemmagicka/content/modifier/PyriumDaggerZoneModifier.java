package dev.xkmc.golemmagicka.content.modifier;

import dev.xkmc.modulargolems.content.core.StatFilterType;
import dev.xkmc.modulargolems.content.entity.common.AbstractGolemEntity;
import dev.xkmc.modulargolems.content.entity.targeting.TargetManager;
import dev.xkmc.modulargolems.content.modifier.base.GolemModifier;
import dev.xkmc.modulargolems.content.modifier.special.BaseRangedAttackGoal;
import dev.xkmc.modulargolems.util.GolemTargetUtil;
import io.redspace.ironsspellbooks.entity.spells.fiery_dagger.FieryDaggerEntity;
import io.redspace.ironsspellbooks.registries.SoundRegistry;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;

/**
 * 炽金爆刃：复刻受火者的 {@code FieryDaggerZoneAbilityGoal}。
 * <p>
 * 原版站在地面、目标距离 &gt; 6 格时，以目标位置为中心按 45° 夹角抛出 3 把
 * {@code FieryDaggerEntity}，每把带 4~6 格的爆炸半径，伤害 {@code attackDamage * 0.75}。
 * 抛射初速按抛物线公式反解（{@code v0 = [y1 + 1/2 g t^2] / t}），这里逐字照搬。
 * <p>
 * <b>每把飞刀优先锁定不同目标</b>：目标够多时 3 把各打一个；目标不足时剩余飞刀
 * 退回原 Boss 的 45° 夹角扇形（照 MG 虚空符文
 * {@code EnderGuardianVoidRuneAttackGoal#castRows} 的处理方式）。
 */
public class PyriumDaggerZoneModifier extends GolemModifier {

	/** 技能冷却（tick）。 */
	public static final int COOLDOWN = 280;

	/** 冷却随等级右移（每级减半），最低 1 tick，永不归零。 */
	public static int cooldownFor(int lv) {
		return Math.max(1, COOLDOWN >> (lv - 1));
	}
	/** 最大施放距离（格）。 */
	public static final int MAX_RANGE = 32;
	/** 最小施放距离（格），照 Boss 的「距离 &gt; 6 格才放」。 */
	public static final int MIN_RANGE = 0;
	/** 飞刀数量，照 Boss 的 {@code i < 3}。 */
	public static final int DAGGER_COUNT = 3;
	/** 单把伤害系数，照 Boss 的 {@code attackDamage * 0.75}。 */
	public static final float DAMAGE_FACTOR = 0.75F;
	/** 爆炸半径下限，照 Boss 的 {@code 4 + random * 2}。 */
	public static final float EXPLOSION_RADIUS_MIN = 4.0F;
	/** 爆炸半径随机浮动量。 */
	public static final float EXPLOSION_RADIUS_RAND = 2.0F;

	public PyriumDaggerZoneModifier(StatFilterType type, int maxLevel) {
		super(type, maxLevel);
	}

	@Override
	public void onRegisterGoals(AbstractGolemEntity<?, ?> entity, int lv, BiConsumer<Integer, Goal> addGoal) {
		addGoal.accept(20, new DaggerZoneAttackGoal(entity, lv).withName(this.getDescriptionId()));
	}

	public static class DaggerZoneAttackGoal extends BaseRangedAttackGoal {

		public DaggerZoneAttackGoal(AbstractGolemEntity<?, ?> golem, int lv) {
			super(cooldownFor(lv), MIN_RANGE, MAX_RANGE, golem, lv);
		}

		/** 照 Boss 的 {@code canStartAction}：必须站在地面。 */
		@Override
		public boolean canUse() {
			return golem.onGround() && super.canUse();
		}

		@Override
		protected boolean performAttack(LivingEntity target) {
			throwDaggers(golem, target);
			return true;
		}
	}

	/**
	 * 投出 {@link #DAGGER_COUNT} 把爆炸飞刀，<b>每把锁定一个不同目标</b>；
	 * 目标不足时剩余飞刀按原 Boss 的 45° 夹角扇形抛出（照 MG 虚空符文
	 * {@code EnderGuardianVoidRuneAttackGoal#castRows} 的处理方式）。
	 * <p>
	 * 抛射解算照 Boss {@code FieryDaggerZoneAbilityGoal#doAction}：
	 * 水平速度 {@code cos(45°) + 0.5}，垂直速度按抛物线 {@code v0 = [y1 + 1/2 g t^2] / t} 反解。
	 */
	private static void throwDaggers(AbstractGolemEntity<?, ?> golem, LivingEntity target) {
		var level = golem.level();
		golem.playSound(SoundRegistry.FIERY_DAGGER_THROW.get(), 2.0F,
				Mth.nextInt(golem.getRandom(), 80, 110) * 0.01F);
		List<LivingEntity> targets = collectTargets(golem, target);
		Vec3 start = golem.getEyePosition();
		Vec3 baseAim = target.position().subtract(start);
		float damage = (float) (golem.getAttributeValue(Attributes.ATTACK_DAMAGE) * DAMAGE_FACTOR);
		for (int i = 0; i < DAGGER_COUNT; i++) {
			// 有独立目标（且不止一个）就直接瞄它，<b>不能再按 45° 扇形偏转</b> ——
			// yRot(π/4 × (i-1)) 是给「只有主目标」时铺扇形用的：套到独立目标上会把弹道再偏 ±45°，
			// 看起来就像没瞄自己的目标（只有 i=1 那把正对）。
			// 目标不足时剩余的飞刀才退回主目标 + 原 45° 夹角扇形。
			Vec3 aim;
			if (targets.size() > 1 && i < targets.size()) {
				aim = targets.get(i).position();
			} else {
				aim = start.add(baseAim.yRot(Mth.PI / 4 * (i - 1)));
			}
			FieryDaggerEntity dagger = new FieryDaggerEntity(level);
			dagger.setOwner(golem);
			dagger.setPos(start);
			dagger.delay = Mth.nextInt(golem.getRandom(), 10, 40);
			dagger.setDamage(damage);
			dagger.setExplosionRadius(EXPLOSION_RADIUS_MIN + golem.getRandom().nextFloat() * EXPLOSION_RADIUS_RAND);
			dagger.setNoGravity(false);
			Vec3 horizontal = aim.subtract(start).multiply(1, 0, 1);
			double horizontalSpeed = 1 * Mth.cos(Mth.PI * 0.25F) + 0.5;
			double distance = horizontal.length();
			double ticks = distance / horizontalSpeed;
			double y1 = aim.y - start.y;
			double g = 0.05;
			double verticalSpeed = (y1 + 0.5 * g * ticks * ticks) / ticks;
			Vec3 trajectory = horizontal.normalize().scale(horizontalSpeed).add(0, verticalSpeed, 0);
			dagger.setDeltaMovement(trajectory);
			level.addFreshEntity(dagger);
		}
	}

	/**
	 * 收集最多 {@link #DAGGER_COUNT} 个不同目标，主目标优先，其余按
	 * {@code predicateTarget} 优先级排序（照虚空符文的 {@code collectTargets}）。
	 */
	private static List<LivingEntity> collectTargets(AbstractGolemEntity<?, ?> golem, LivingEntity main) {
		var list = golem.level().getEntities(
				EntityTypeTest.forClass(LivingEntity.class),
				golem.getBoundingBox().inflate(MAX_RANGE),
				e -> GolemTargetUtil.canTarget(golem, e));
		list.sort(Comparator.comparing((LivingEntity e) -> e == main ? 0 : 1)
				.thenComparing(e -> Optional.ofNullable(
						TargetManager.predicateTarget(golem, e)
				).map(Enum::ordinal).orElse(100)));
		List<LivingEntity> ans = new ArrayList<>();
		for (var e : list) {
			if (ans.size() >= DAGGER_COUNT) break;
			ans.add(e);
		}
		if (ans.isEmpty()) ans.add(main);
		return ans;
	}

	@Override
	public List<MutableComponent> getDetail(int v) {
		return List.of(Component.translatable(getDescriptionId() + ".desc",
				Component.literal("" + DAGGER_COUNT).withStyle(ChatFormatting.AQUA)).withStyle(ChatFormatting.GREEN));
	}

}
