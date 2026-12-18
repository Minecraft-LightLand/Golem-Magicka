package dev.xkmc.golemmagicka.content.modifier;

import dev.xkmc.modulargolems.content.core.StatFilterType;
import dev.xkmc.modulargolems.content.entity.common.AbstractGolemEntity;
import dev.xkmc.modulargolems.content.entity.common.GolemFlags;
import dev.xkmc.modulargolems.content.modifier.base.GolemModifier;
import dev.xkmc.modulargolems.content.modifier.special.EarthquakeHelper;
import dev.xkmc.modulargolems.content.modifier.special.ICooldownSkill;
import io.redspace.ironsspellbooks.entity.spells.FireEruptionAoe;
import io.redspace.ironsspellbooks.registries.SoundRegistry;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.entity.living.LivingHurtEvent;

import java.util.List;
import java.util.function.Consumer;

/**
 * 地狱浮现：复刻受火者 {@code FireBossEntity} 的「三连地狱浮现」
 * （{@code handleStanceBreakSequence} 里 {@code STANCE_BREAK_BEGIN_SLAMS_TIMESTAMP} 之后的三段
 * {@code createEruptionEntity}）。
 * <p>
 * 原版三段<b>半径与伤害逐段递增</b>（间隔 25 tick）：
 * <ul>
 *   <li>第 1 段：半径 8，伤害 {@code attackDamage * 1}；</li>
 *   <li>第 2 段：半径 11，伤害 {@code attackDamage * 2}；</li>
 *   <li>第 3 段：半径 15，伤害 {@code attackDamage * 3}。</li>
 * </ul>
 * 傀儡用<b>大跳</b>承载这三段：落地释放一段，低血量时可立刻再跳，最多 {@link #MAX_CHAIN} 次，
 * 第 N 次落地就用第 N 段的半径与伤害（{@link #RADIUS} / {@link #DAMAGE_FACTOR} 数组）。
 * 血量高于 {@link #LOW_HEALTH_RATIO} 时只能放第 1 段。
 * <p>
 * <b>冷却怎么算</b>：大跳可用判据是 {@code 上次落地时间 + getCoolDown() < 当前时间}。
 * 连跳窗口内 {@link #getCoolDown} 返回 <b>0</b>（落地即可再跳），否则返回 {@link #COOLDOWN}，
 * 于是冷却从<b>最后一次落地</b>开始计时 —— 「全部放完之后才进冷却」。
 * <p>
 * <b>不能用「把时间戳写到未来」来锁定</b>：{@code EarthquakeHelper.isValid} 判据是
 * {@code last + coolDown < now || last > now}，未来时间戳本身就代表「可用」，会变成无限连跳。
 * 且 {@code GolemJumpAttackGoal} 在 {@code performEarthQuake} 之后还会调 {@code Instance#addCD()}
 * 把时间戳覆盖成当前时间，在 {@code performEarthQuake} 里写时间戳无效。
 */
public class PyriumRaiseHellModifier extends GolemModifier implements EarthquakeHelper.Modifier, ICooldownSkill {

	/** 技能冷却（tick），从最后一次落地开始计时。 */
	public static final int COOLDOWN = 200;
	/** 大跳最大施放距离（格）。 */
	public static final int MAX_RANGE = 25;
	/** 低血量门槛：生命值低于上限该比例时开启连跳强化（2/3）。 */
	public static final float LOW_HEALTH_RATIO = 2.0F / 3.0F;
	/** 低血量时最多连续跳跃次数，照 Boss 的三段喷发。 */
	public static final int MAX_CHAIN = 3;
	/**
	 * 连跳窗口（tick）：距上次落地超过它就不再视为同一次连跳，立刻回到正常冷却。
	 * <p>
	 * 必须大于「一次起跳→落地」的耗时（通常 15~25 tick），又要在停手后尽快关窗，
	 * 否则首次砸地后目标丢失 / 收手时冷却不会开始，可以反复超过 {@link #MAX_CHAIN} 次。
	 */
	public static final int CHAIN_WINDOW = 40;

	/**
	 * 各段喷发半径（格），照 Boss {@code createEruptionEntity(8 / 11 / 15, ...)}。
	 */
	public static final float[] RADIUS = {8.0F, 11.0F, 15.0F};
	/**
	 * 各段伤害系数，照 Boss {@code attackDamage * 1 / 2 / 3}。
	 */
	public static final float[] DAMAGE_FACTOR = {1.0F, 2.0F, 3.0F};

	/** 本次连跳已落地几次。 */
	private static final String KEY_CHAIN = "PyriumRaiseHellChain";
	/** 上次落地的 gameTime。 */
	private static final String KEY_LAST = "PyriumRaiseHellLast";

	public PyriumRaiseHellModifier(StatFilterType type, int maxLevel) {
		super(type, maxLevel);
	}

	@Override
	public void onRegisterFlag(Consumer<GolemFlags> addFlag) {
		addFlag.accept(GolemFlags.EARTH_QUAKE);
	}

	/**
	 * 跳跃期间受到的伤害降低 —— 照 MG 所有大跳技能的写法（共用 {@link EarthquakeHelper#LEAP_DAMAGE_MULT}）。
	 * <p>
	 * tooltip 里的「伤害降低%s」用的也是 {@link EarthquakeHelper#leapReduction()}，因此两边不会各说各话。
	 */
	@Override
	public void onHurt(AbstractGolemEntity<?, ?> entity, LivingHurtEvent event, int level) {
		if (EarthquakeHelper.isLeaping(entity)) event.setAmount(event.getAmount() * EarthquakeHelper.LEAP_DAMAGE_MULT);
	}

	@Override
	public void performEarthQuake(AbstractGolemEntity<?, ?> golem, int lv) {
		var level = golem.level();
		var data = golem.getPersistentData();
		int chain = data.getInt(KEY_CHAIN);
		int stage = Mth.clamp(chain, 0, MAX_CHAIN - 1);
		// 地面释放类：锚到最底层坐骑（乘客释放时在坐骑脚下）。
		var anchor = EarthquakeHelper.Modifier.anchorOf(golem);
		float damage = (float) (golem.getAttributeValue(Attributes.ATTACK_DAMAGE) * DAMAGE_FACTOR[stage]);
		FireEruptionAoe aoe = new FireEruptionAoe(level, RADIUS[stage]);
		aoe.setOwner(golem);
		aoe.setDamage(damage);
		aoe.moveTo(anchor.getX(), anchor.getY(), anchor.getZ());
		level.addFreshEntity(aoe);
		// 三段音效照 Boss：音量 2/3/4，音调 1.2/1.0/0.9。
		golem.playSound(SoundRegistry.FIRE_ERUPTION_SLAM.get(), 2.0F + stage, 1.2F - stage * 0.15F);
		// 只记状态：连跳次数与本次落地时间。冷却由 getCoolDown 据此推算。
		data.putInt(KEY_CHAIN, chain + 1);
		data.putLong(KEY_LAST, level.getGameTime());
	}

	/**
	 * 冷却：仅在「连跳窗口仍然打开」时返回 0（落地即可再跳），否则返回 {@link #COOLDOWN}。
	 * <p>
	 * 纯查询，不改状态 —— 它会被 {@code findInstance} / {@code isValid} 高频调用，
	 * 在里面写数据会导致连跳计数被意外清零。
	 * <p>
	 * <b>窗口必须在「上一次落地」之后继续打开，但一旦停手就要立刻关上</b>：
	 * 若只看 {@code chain < MAX_CHAIN} 就返回 0，那么首次砸地后目标丢失 / 被回收 / 玩家收手时
	 * 冷却永远不开始，手操可以反复起跳超过 {@link #MAX_CHAIN} 次。
	 * 这里用 {@link #CHAIN_WINDOW} 限定「上次落地后多久之内仍算同一次连跳」：
	 * 正常连跳的起跳→落地远短于该窗口，所以不影响连跳；一旦超过就自动回到正常冷却。
	 */
	@Override
	public int getCoolDown(AbstractGolemEntity<?, ?> golem, int lv) {
		if (!isLowHealth(golem)) return COOLDOWN;
		var data = golem.getPersistentData();
		int chain = data.getInt(KEY_CHAIN);
		// 还没开始、或已经放满三段 → 正常冷却。
		if (chain <= 0 || chain >= MAX_CHAIN) return COOLDOWN;
		// 距上次落地超过窗口 → 本次连跳已中止（目标丢失 / 收手 / 回收），立刻进入冷却。
		// <b>只在站在地上时判</b>：大跳滞空（撞墙、落水、被击飞、撞上 JUMP_MAX_TIME）可能
		// 偶发超过 CHAIN_WINDOW，那段时间不算「停手」，否则会把连跳计数清零 → 落地又从第 1 段起
		// → 偶发连跳 6 次。
		if (golem.onGround() && golem.level().getGameTime() - data.getLong(KEY_LAST) > CHAIN_WINDOW) {
			return COOLDOWN;
		}
		return 0;
	}

	/**
	 * 清理连跳状态：血量恢复、连跳中止、或冷却已经走完时把计数归零，
	 * 让下一轮重新从第 1 段（半径 8 / 伤害 ×1）开始。
	 * <p>
	 * 必须有这一步：{@link #getCoolDown} 在 {@code chain >= MAX_CHAIN} 时返回冷却，
	 * 若计数不清，冷却结束后仍会被判为「已放满」而永远放不出来。
	 */
	@Override
	public void onAiStep(AbstractGolemEntity<?, ?> golem, int lv) {
		if (golem.level().isClientSide()) return;
		var data = golem.getPersistentData();
		int chain = data.getInt(KEY_CHAIN);
		if (chain <= 0) return;
		long gap = golem.level().getGameTime() - data.getLong(KEY_LAST);
		// 血量恢复 / 冷却已走完 → 计数归零，下一轮从第 1 段开始。
		//
		// <b>不要在这里按 gap > CHAIN_WINDOW 清计数</b>：那样「停手窗口」在滞空期间也照样计时 ——
		// 大跳的滞空（撞墙 / 落水 / 被击飞 / 撞 JUMP_MAX_TIME）偶发会超过 CHAIN_WINDOW(40)，
		// 于是连跳计数被清零、落地又从第 1 段开始 → 偶发能连跳 6 次（正常 3 次）。
		// 「停手超时」只在 getCoolDown 里、且只在 golem.onGround() 时才判。
		if (!isLowHealth(golem) || gap > COOLDOWN) {
			data.putInt(KEY_CHAIN, 0);
		}
	}

	/**
	 * 落地之后、还能连跳的这段仍算「施放中」。
	 * <p>
	 * 第一次落地时 {@code GolemJumpAttackGoal} 已结束（{@code ins == null}），HUD 会当成就绪
	 * （{@code rem} 算出来是 0，连一行都不显示）。但连跳还没跳完 —— 这次技能仍在进行。
	 * 判据直接复用 {@link #getCoolDown}：连跳窗口内它返回 0，正是「还没真正进入冷却」的那段。
	 * <p>
	 * 另：本类同时实现 {@link EarthquakeHelper.Modifier} 与 {@link ICooldownSkill}，
	 * 两个接口新加的 {@code isCasting} 默认方法同名同签名，不覆写会编译报「不相关的默认值」。
	 */
	@Override
	public boolean isCasting(AbstractGolemEntity<?, ?> golem) {
		return getCoolDown(golem, 1) == 0;
	}

	@Override
	public double getEarthquakeRangeSqr(AbstractGolemEntity<?, ?> golem, LivingEntity target, int lv) {
		return (double) MAX_RANGE * MAX_RANGE;
	}

	@Override
	public void performJump(AbstractGolemEntity<?, ?> golem, int lv) {
		var target = golem.getTarget();
		if (target == null) {
			golem.addDeltaMovement(new Vec3(0, 1.3, 0));
		} else {
			golem.setDeltaMovement((target.getX() - golem.getX()) * 0.15, 1.3,
					(target.getZ() - golem.getZ()) * 0.15);
		}
	}

	/** 生命值是否低于上限的 {@link #LOW_HEALTH_RATIO}。 */
	private static boolean isLowHealth(AbstractGolemEntity<?, ?> golem) {
		return golem.getGuardedDataImpl() < golem.getMaxHealth() * LOW_HEALTH_RATIO;
	}

	/** 与大跳 Goal 写时间戳用同一个 key，冷却条才能读到正确的剩余值。 */
	private String cooldownKey() {
		return self().getID() + ":timestamp";
	}

	@Override
	public int getRemainingCooldown(AbstractGolemEntity<?, ?> golem) {
		long last = golem.getPersistentData().getLong(cooldownKey());
		return (int) Math.max(0, last + COOLDOWN - golem.level().getGameTime());
	}

	@Override
	public String getCooldownNameKey() {
		return getDescriptionId();
	}

	@Override
	public List<MutableComponent> getDetail(int v) {
		return List.of(Component.translatable(getDescriptionId() + ".desc",
				EarthquakeHelper.leapReduction(),
				// 描述里写的是「低于上限的%s」——%s 要自带 %（照 MG 的 CataArmorHelper#healthPct 惯例）
				Component.literal(Math.round(LOW_HEALTH_RATIO * 100) + "%").withStyle(ChatFormatting.AQUA),
				Component.literal("" + MAX_CHAIN).withStyle(ChatFormatting.AQUA)).withStyle(ChatFormatting.GREEN));
	}

}
