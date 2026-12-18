package dev.xkmc.golemmagicka.content.modifier;

import dev.xkmc.modulargolems.content.core.StatFilterType;
import dev.xkmc.modulargolems.content.entity.common.AbstractGolemEntity;
import dev.xkmc.modulargolems.content.modifier.base.GolemModifier;
import dev.xkmc.modulargolems.content.modifier.special.BurstRangedGoal;
import io.redspace.ironsspellbooks.entity.spells.fiery_dagger.FieryDaggerEntity;
import io.redspace.ironsspellbooks.registries.SoundRegistry;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.function.BiConsumer;

/**
 * 炽金飞刃：复刻受火者的 {@code FieryDaggerSwarmAbilityGoal}。
 * <p>
 * 原版从身体两侧铺开成 180° 弧投出 7 把 {@code FieryDaggerEntity}，每把依次延迟飞出，
 * 伤害固定为 {@code attackDamage * 0.75}（<b>不乘法术强度</b>）。
 * <p>
 * <b>每把飞刀单独锁定目标</b>：走 {@link BurstRangedGoal} 的默认（非 multiTarget）语义 ——
 * 起手时用 {@code collectTargets} 按距离由近到远收集最多 {@link #DAGGER_COUNT} 个不同目标，
 * {@code volley} 里 {@code targets.get(i % n)} 轮换分配：目标够多时每把飞刀各锁一个，
 * 目标不足时循环复用同一个目标（{@code repeatTargets() == true}）。
 * 目标列表在起手瞬间锁定，中途目标死亡也不会让剩下的飞刀丢失目标。
 * <p>
 * 飞刀的扇形摆位照 Boss：{@code zRot} 从 0 到 -π 铺开 180°，每把按 {@code delay + i * 2} 错峰飞出。
 */
public class PyriumDaggerSwarmModifier extends GolemModifier {

	/** 技能冷却（tick）。 */
	public static final int COOLDOWN = 200;

	/** 冷却随等级右移（每级减半），最低 1 tick，永不归零。 */
	public static int cooldownFor(int lv) {
		return Math.max(1, COOLDOWN >> (lv - 1));
	}
	/** 最大施放距离（格）。 */
	public static final int MAX_RANGE = 35;
	/** 最小施放距离（格）。 */
	public static final int MIN_RANGE = 0;
	/** 飞刀数量，照 Boss 的 {@code count = 7}。 */
	public static final int DAGGER_COUNT = 7;
	/** 单把伤害系数，照 Boss 的 {@code attackDamage * 0.75}。 */
	public static final float DAMAGE_FACTOR = 0.75F;
	/**
	 * 飞刀起飞前的延迟（tick）。
	 * <p>
	 * 不用 Boss 的 {@code random(30, 70)}：{@code FieryDaggerEntity} 在 delay 期间只按施法者的
	 * 位移增量平移、不会重新按朝向摆位，扇形朝向在生成那一刻就固定了。delay 越长，
	 * 傀儡转身后扇形越对不上，看起来就是「朝向不跟随」。压到很短可让扇形与释放瞬间的朝向一致。
	 */
	public static final int BASE_DELAY = 2;

	public PyriumDaggerSwarmModifier(StatFilterType type, int maxLevel) {
		super(type, maxLevel);
	}

	@Override
	public void onRegisterGoals(AbstractGolemEntity<?, ?> entity, int lv, BiConsumer<Integer, Goal> addGoal) {
		addGoal.accept(20, new DaggerSwarmAttackGoal(entity, lv).withName(this.getDescriptionId()));
	}

	/**
	 * 齐射式技能：每把飞刀的目标由 {@link BurstRangedGoal} 统一分配。
	 * 不调 {@code useMultiTargetSemantics()}，保持「数量固定、目标不足时轮换复用」的默认语义。
	 * <p>
	 * <b>节奏：7 把刀同一 tick 全部生成。</b>{@code getBurstDelay()} 返回 0 且
	 * {@code fireAllAtOnce()} 为 true，于是 {@link BurstRangedGoal} 在一 tick 内把整轮
	 * {@code fire} 完；真正的错峰交给飞刀自己的 {@code delay}（照 Boss 的
	 * {@code delay + i * 2}）。<b>不要</b>把错峰放在 {@code getBurstDelay()} 上 ——
	 * 那会让 Goal 每 N tick 才 fire 一把，比原 Boss 慢一个数量级。
	 * <p>
	 * <b>朝向跟傀儡一致</b>：扇形基准角取 {@code golem.getYRot()}，不按目标方向算 ——
	 * 照 Boss {@code FieryDaggerSwarmAbilityGoal#doAction}，飞刀是绕自身朝向铺开的
	 * 180° 弧，不是绕目标方向。按目标算会随目标移动而乱转，看起来就是「朝向随机」。
	 */
	public static class DaggerSwarmAttackGoal extends BurstRangedGoal {

		/** 本把刀在扇形里的序号（每轮从 0 开始）。 */
		private int index;
		/** 本轮所有飞刀共用的初始延迟，照 Boss 在 doAction 开头只掷一次 {@code random(30, 70)}。 */
		private int baseDelay;

		public DaggerSwarmAttackGoal(AbstractGolemEntity<?, ?> golem, int lv) {
			super(cooldownFor(lv), MIN_RANGE, MAX_RANGE, golem, lv);
		}

		@Override
		protected int getBurstCount() {
			return DAGGER_COUNT;
		}

		/**
		 * 0 表示整轮同一 tick 打完（见 {@link #fireAllAtOnce()}）。
		 * 错峰由每把飞刀自己的 {@code delay} 负责，照 Boss 的 {@code delay + i * 2}。
		 */
		@Override
		protected int getBurstDelay() {
			return 0;
		}

		/**
		 * 每轮齐射真正开始的那一 tick 重置序号。
		 * <p>
		 * {@code BurstRangedGoal} 一轮打完后会把 {@code delay} 归位 -1 并重建 volley，
		 * 但 <b>Goal 的 {@code start()} 不会重跑</b>（同一个 Goal 实例连续放多轮），
		 * 累加型计数会跨轮溢出、扇形摆位错乱，所以在这里按轮重置。
		 */
		@Override
		protected boolean performAttack(LivingEntity target) {
			if (index >= DAGGER_COUNT) {
				index = 0;
			}
			if (index == 0) {
				// 整轮只掷一次基准延迟，7 把刀共用，再各自 + i * 2 错峰。
				// 每把刀各掷一次会让它们散落在不同时刻，看起来像「有的刀消失了」。
				//
				// <b>不能用 Boss 的 random(30, 70)</b>：{@code FieryDaggerEntity} 在 delay 期间
				// 只按 owner 的位移增量平移、<b>不会重新按朝向摆位</b>，扇形朝向在生成那一刻就定死了。
				// delay 越长，傀儡转身后扇形越对不上，表现为「朝向不跟随」。这里压到很短，
				// 让飞刀几乎立刻起飞，扇形朝向才与释放瞬间的傀儡朝向一致。
				this.baseDelay = BASE_DELAY;
				golem.playSound(SoundRegistry.FIRE_CAST.get(), 2.0F,
						Mth.nextInt(golem.getRandom(), 80, 110) * 0.01F);
			}
			return super.performAttack(target);
		}

		@Override
		protected void fire(LivingEntity target, float lateral) {
			int i = Mth.clamp(index, 0, DAGGER_COUNT - 1);
			index++;
			spawnDagger(golem, target, i, baseDelay);
		}
	}

	/**
	 * 照 Boss {@code FieryDaggerSwarmAbilityGoal#doAction} 的摆位与延迟：
	 * 7 把刀在<b>竖直平面</b>内绕傀儡围成一圈半弧 —— 从身体一侧抬起、经过头顶、落到另一侧。
	 * <p>
	 * <b>拱形平面必须垂直于傀儡朝向</b>（也就是从头顶上方看，这条弧横在身前）。
	 * 分两步：
	 * <ol>
	 *   <li>{@code zRot} 扫 {@code 0..-π}：在 XY 平面得到「+X → +Y（顶）→ -X」的半圆；</li>
	 *   <li>{@code yRot(alignAngle)} 把整个拱面转到朝向方向。</li>
	 * </ol>
	 * <b>{@code alignAngle} 不能直接传 {@code getYRot()}</b>，两个坑：
	 * <ul>
	 *   <li>{@code Vec3#yRot} 收弧度，{@code Entity#getYRot} 是角度，必须乘
	 *       {@code Mth.DEG_TO_RAD}；</li>
	 *   <li>即使换成弧度也不对：MC 的 yaw 是「0 朝 +Z、顺时针增大」，而 {@code yRot}
	 *       是绕 Y 轴逆时针转 {@code x'=x·cos+z·sin}，两者方向相反。正确角度是
	 *       {@code atan2(-cos(yaw), -sin(yaw))}，即让起始向量 {@code (r,0,0)} 恰好转到
	 *       朝前的 {@code (-sin(yaw), 0, cos(yaw))}。直接传 yaw 会让拱面斜着横过来。</li>
	 * </ul>
	 * 原 Boss 第 72 行传的就是度数，所以它的拱面其实也没对上朝向，这里一并修正。
	 * <p>
	 * 初始延迟照 Boss 的 {@code random(30, 70)}，每把再加 {@code i * 2} 错峰。
	 */
	private static void spawnDagger(AbstractGolemEntity<?, ?> golem, LivingEntity target, int i, int baseDelay) {
		var level = golem.level();
		Vec3 pos = golem.position();
		int count = DAGGER_COUNT;
		// ① XY 平面内的半圆：+X（右侧）→ +Y（头顶）→ -X（左侧）
		Vec3 arch = new Vec3(1.5 * golem.getScale(), 0, 0)
				.zRot(Mth.lerp((float) i / (count - 1), 0, -Mth.PI));
		// ② 把拱面转到「垂直于傀儡朝向」：对齐角 = -躯干朝向（弧度）。
		// 推导：MC 前方向 forward = (-sinθ, 0, cosθ)，yRot(a) 是 x'=x·cos a + z·sin a、
		// z'=z·cos a - x·sin a（绕 Y 轴逆时针）。要求拱形的左右轴 (1,0,0) 与 forward 垂直，
		// 即旋转后 x' 分量 = cos a 必须等于 forward.x = -sinθ、z' = -sin a 等于 forward.z = cosθ，
		// 解得 a = -θ。传 θ 或 atan2 变体都会让拱面沿朝向展开（前后拱门）而不是横在身前。
		//
		// <b>必须用 {@code yBodyRot}，不能用 {@code getYRot()}</b>：
		// {@code MetalGolemEntity#tickHeadTurn} 的覆写只更新躯干朝向，注释写明
		// 「不再动 yRot / yHeadRot」，实测 getYRot() 会卡在某个旧值不动
		// （日志：连续 5 次施法 yaw 恒为 110.11，而 yBodyRot 依次 110→142→40→-22）。
		// 渲染用的也是 yBodyRot，所以用它才能让拱形与看到的朝向一致。
		float bodyYawRad = golem.yBodyRot * Mth.DEG_TO_RAD;
		Vec3 rotated = arch.yRot(-bodyYawRad).add(0, golem.getEyeHeight(), 0);
		FieryDaggerEntity dagger = new FieryDaggerEntity(level);
		dagger.setOwner(golem);
		// ownerTrack 用于飞行前跟随施法者：也用旋转后的偏移，否则飞刀会飘到傀儡侧面
		dagger.ownerTrack = rotated;
		dagger.setTarget(target);
		dagger.setPos(pos.add(rotated));
		dagger.delay = baseDelay + i * 2;
		dagger.setDamage((float) (golem.getAttributeValue(Attributes.ATTACK_DAMAGE) * DAMAGE_FACTOR));
		level.addFreshEntity(dagger);
	}

	@Override
	public List<MutableComponent> getDetail(int v) {
		return List.of(Component.translatable(getDescriptionId() + ".desc",
				Component.literal("" + DAGGER_COUNT).withStyle(ChatFormatting.AQUA)).withStyle(ChatFormatting.GREEN));
	}

}
