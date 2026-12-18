package dev.xkmc.golemmagicka.content.modifier;

import dev.xkmc.golemmagicka.content.entity.CastingSpellData;
import dev.xkmc.golemmagicka.content.entity.IGolemMagicka;
import dev.xkmc.modulargolems.content.core.StatFilterType;
import dev.xkmc.modulargolems.content.entity.common.AbstractGolemEntity;
import dev.xkmc.modulargolems.content.modifier.base.GolemModifier;
import dev.xkmc.modulargolems.content.modifier.special.BaseRangedAttackGoal;
import io.redspace.ironsspellbooks.api.entity.IMagicEntity;
import io.redspace.ironsspellbooks.api.registry.SpellRegistry;
import io.redspace.ironsspellbooks.api.spells.AbstractSpell;
import io.redspace.ironsspellbooks.api.spells.CastSource;
import io.redspace.ironsspellbooks.capabilities.magic.MagicManager;
import io.redspace.ironsspellbooks.entity.spells.fireball.MagicFireball;
import io.redspace.ironsspellbooks.registries.SoundRegistry;
import io.redspace.ironsspellbooks.util.ParticleHelper;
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
 * 炽焰火球：复刻受火者的半血大招 {@code triggerHalfHealthAttack}。
 * <p>
 * 原版是跳跃升空后蓄力约 11.5 秒，再打出 {@code MagicFireball}：
 * 伤害 {@code attackDamage * 12}、爆炸半径 30。傀儡没有升空蓄力，改为：
 * <ul>
 *   <li>常规：短蓄力后直接发射一发火球。</li>
 *   <li>生命值低于上限 {@link #LOW_HEALTH_RATIO}：改为蓄力火球，
 *       蓄力时间延长到 {@link #CHARGED_CHARGE_TICKS}，伤害与爆炸半径按 Boss 的强化值。</li>
 * </ul>
 * 伤害与半径都照 Boss：{@code attackDamage * DAMAGE_FACTOR}、{@link #EXPLOSION_RADIUS}。
 */
public class PyriumFireballModifier extends GolemModifier {

	/** 技能冷却（tick）。 */
	public static final int COOLDOWN = 320;

	/** 冷却随等级右移（每级减半），最低 1 tick，永不归零。 */
	public static int cooldownFor(int lv) {
		return Math.max(1, COOLDOWN >> (lv - 1));
	}
	/** 最大施放距离（格）。 */
	public static final int MAX_RANGE = 40;
	/** 最小施放距离（格）。 */
	public static final int MIN_RANGE = 0;
	/**
	 * 蓄力版伤害系数，照 Boss 半血大招 {@code triggerHalfHealthAttack} 的 {@code attackDamage * 12}。
	 */
	public static final float DAMAGE_FACTOR = 12.0F;
	/** 蓄力版爆炸半径，照 Boss 的 {@code setExplosionRadius(30)}。 */
	public static final float EXPLOSION_RADIUS = 30.0F;
	/** 常规版使用的法术等级，照 Boss 的 {@code initiateCastSpell(FIREBALL_SPELL, 5)}。 */
	public static final int SPELL_LEVEL = 5;
	/** 低血量蓄力火球的蓄力 tick（Boss 约 11.5 秒）。 */
	public static final int CHARGED_CHARGE_TICKS = 230;
	/** 低血量门槛：低于上限该比例时改为蓄力火球。 */
	public static final float LOW_HEALTH_RATIO = 0.5F;

	public PyriumFireballModifier(StatFilterType type, int maxLevel) {
		super(type, maxLevel);
	}

	@Override
	public void onRegisterGoals(AbstractGolemEntity<?, ?> entity, int lv, BiConsumer<Integer, Goal> addGoal) {
		addGoal.accept(20, new FireballAttackGoal(entity, lv).withName(this.getDescriptionId()));
	}

	/** 生命值是否低于上限的 {@link #LOW_HEALTH_RATIO}（低于半血 → 蓄力火球）。 */
	public static boolean isChargedPhase(AbstractGolemEntity<?, ?> golem) {
		return golem.getGuardedDataImpl() < golem.getMaxHealth() * LOW_HEALTH_RATIO;
	}

	public static class FireballAttackGoal extends BaseRangedAttackGoal {

		/** 本次已蓄力 tick。 */
		private int charge;
		/** 本次是否为蓄力版（起手时锁定，避免中途血量变化导致时序错乱）。 */
		private boolean charged;
		/** 本次是否已发射，等下一次 performAttack 收尾。 */
		private boolean fired;

		public FireballAttackGoal(AbstractGolemEntity<?, ?> golem, int lv) {
			super(cooldownFor(lv), MIN_RANGE, MAX_RANGE, golem, lv);
		}

		/**
		 * 常规版需要法力才能放：法力不足时<b>连 Goal 都不启动</b>，而不是启动后再放弃。
		 * <p>
		 * 不能在 {@code performAttack} 里「检查失败就 return true」—— 那会让基类写满冷却
		 * （{@code attackTime = time + getWaitTime()}），变成「没放技能却白吃冷却」。
		 * <p>
		 * 蓄力版（半血大招）不消耗法力，直接放行。
		 */
		@Override
		public boolean canUse() {
			if (!super.canUse()) return false;
			return isChargedPhase(golem) || hasManaForFireball();
		}

		@Override
		protected boolean finishEvenIfTargetGone() {
			return fired;
		}

		@Override
		public boolean canContinueToUse() {
			return fired || charge > 0 || super.canContinueToUse();
		}

		/**
		 * 蓄力 / 前摇阶段算「准备中」。
		 * <p>
		 * <b>必须覆写 {@link #isCasting} → false</b>：基类的判据是 {@code lock}，而蓄力期
		 * {@code performAttack} 一直返回 false → {@code lock} 一直为 true，
		 * 不覆写的话整段蓄力都会被 HUD 当成「施放中」，既看不到「准备中」，
		 * 打断时还会按「已释放完毕」补满冷却（蓄力中还没打出伤害，不该进冷却）。
		 * <p>
		 * 本技能是「蓄力 → 发射即结束」，没有「已开火、还在持续」的中间态，所以
		 * {@code isCasting} 恒 false（同 {@code BaseChargedRangedGoal} 的纯蓄力分支）。
		 */
		@Override
		public boolean isCasting(AbstractGolemEntity<?, ?> golem) {
			return false;
		}

		@Override
		public boolean isPreparing(AbstractGolemEntity<?, ?> golem) {
			return charge > 0 || super.isPreparing(golem);
		}

		@Override
		public void stop() {
			charge = 0;
			charged = false;
			fired = false;
			super.stop();
		}

		@Override
		protected boolean performAttack(LivingEntity target) {
			if (fired) {
				fired = false;
				return true;
			}
			if (charge == 0) {
				charged = isChargedPhase(golem);
				// 常规版走<b>完整法术系统</b>：initiateCastSpell 会自己走吟唱、扣法力、
				// 进法术冷却、播施法动画与音效，并且伤害/半径由 FireballSpell 按法术强度算。
				// 蓄力版是 Boss 的半血大招，本来就不属于法术系统（直接 new MagicFireball），
				// 这里继续自己处理，只借用头顶蓄力特效。
				if (!charged) {
					// 法力检查在 canUse() 里做（见该方法），走到这里说明够用。
					castFireballSpell();
					fired = true;
					return false;
				}
			}
			// 走到这里必然是蓄力版（常规版已在上面 return）
			int need = CHARGED_CHARGE_TICKS;
			if (charge < need) {
				charge++;
				golem.getLookControl().setLookAt(target, 30, 90);
				// 头顶蓄力特效，照 Boss {@code handleHalfHealthAttack} 的 tick 分支：
				// 位置 = 自身位置 + bbHeight * 1.25，每 tick 一颗 FIRE_EMITTER 粒子。
				chargeParticles();
				if (charge % 10 == 0) {
					golem.playSound(SoundRegistry.SCORCH_PREPARE.get(), 2.0F,
							Mth.lerp(charge / (float) need, 0.5F, 1.8F));
				}
				return false;
			}
			shoot(target);
			charge = 0;
			charged = false;
			fired = true;
			return false;
		}

		/**
		 * 常规版：走完整法术系统。
		 * <p>
		 * <b>必须自己 {@code setCastingData}，否则不会扣法力。</b>
		 * {@code GolemMagicData.tick()} 里扣法力/写法术冷却都包在
		 * {@code if (castingData != null)} 里；只有 {@code GolemWizardGoal} 会设它。
		 * 直接调 {@code initiateCastSpell} 会走 else 分支——法术照放，但
		 * <b>不扣法力、也不进法术冷却</b>。
		 * <p>
		 * {@code cooldown} 传 0：本技能自己有一套 {@code COOLDOWN} 冷却（由
		 * {@code BaseRangedAttackGoal} 的 {@code attackTime} 管），不需要再叠法术冷却。
		 */
		private void castFireballSpell() {
			if (!(golem instanceof IGolemMagicka magicka)) return;
			AbstractSpell spell = SpellRegistry.FIREBALL_SPELL.get();
			int recast = Math.max(1, spell.getRecastCount(SPELL_LEVEL, golem));
			float cost = 1f * spell.getManaCost(SPELL_LEVEL) / recast;
			magicka.magicka$getGolemMagicData().setCastingData(
					new CastingSpellData(spell, SPELL_LEVEL, CastSource.MOB, cost, 0));
			if (golem instanceof IMagicEntity magic) {
				magic.initiateCastSpell(spell, SPELL_LEVEL);
			}
		}

		/**
		 * 常规版火球的法力是否够用。
		 * <p>
		 * 照 {@code GolemWizardGoal:150-160} 的算法：{@code getManaCost(level)} 按重施次数摊分；
		 * {@code FIREBALL_SPELL} 是 {@code CastType.LONG}（非 CONTINUOUS），不需要再乘吟唱系数。
		 * <p>
		 * 拿不到 {@code IGolemMagicka} 时保守返回 {@code true}，交给
		 * {@code checkPreCastConditions} 自己兜底。
		 */
		private boolean hasManaForFireball() {
			if (!(golem instanceof IGolemMagicka magicka)) return true;
			AbstractSpell spell = SpellRegistry.FIREBALL_SPELL.get();
			int recast = Math.max(1, spell.getRecastCount(SPELL_LEVEL, golem));
			float cost = 1f * spell.getManaCost(SPELL_LEVEL) / recast;
			return magicka.magicka$getGolemMagicData().getMagicData().getMana() >= cost;
		}

		/**
		 * 头顶蓄力粒子，照 Boss {@code handleHalfHealthAttack}：
		 * {@code position() + (0, bbHeight * 1.25, 0)} 处每 tick 一颗 {@code FIRE_EMITTER}。
		 * <p>
		 * 蓄力越久粒子越密集（额外补几颗 {@code EMBERS}），视觉上能看出进度；
		 * 用 {@code force = true} 保证远距离玩家也能看见。
		 */
		private void chargeParticles() {
			Vec3 pos = golem.position().add(0, golem.getBbHeight() * 1.25, 0);
			MagicManager.spawnParticles(golem.level(), ParticleHelper.FIRE_EMITTER,
					pos.x, pos.y, pos.z, 1, 0.1, 0.1, 0.1, 0.03, true);
			// 蓄力进度：每 4 tick 补一颗火星，越接近满蓄力越明显
			if (charge % 4 == 0) {
				float progress = charge / (float) CHARGED_CHARGE_TICKS;
				int extra = 1 + (int) (progress * 2);
				MagicManager.spawnParticles(golem.level(), ParticleHelper.EMBERS,
						pos.x, pos.y, pos.z, extra, 0.25, 0.25, 0.25, 0.02, true);
			}
		}

		/**
		 * 发射蓄力火球，照 Boss 半血大招 {@code triggerHalfHealthAttack}：
		 * 伤害 {@code attackDamage * 12}、半径 {@code 30}，直接 new {@code MagicFireball} 不走法术系统
		 * （原 Boss 也是这样）。
		 * <p>
		 * 常规版不在这里 —— 它走 {@code initiateCastSpell(FIREBALL_SPELL)}，
		 * 由法术系统自己算伤害/半径、扣法力、进冷却。
		 */
		private void shoot(LivingEntity target) {
			MagicFireball fireball = new MagicFireball(golem.level(), golem);
			fireball.setDamage((float) (golem.getAttributeValue(Attributes.ATTACK_DAMAGE) * DAMAGE_FACTOR));
			fireball.setExplosionRadius(EXPLOSION_RADIUS);
			Vec3 origin = golem.getEyePosition();
			fireball.setPos(origin);
			Vec3 dir = target.position().add(0, target.getBbHeight() * 0.5, 0).subtract(origin);
			if (dir.lengthSqr() < 1.0E-4D) dir = golem.getForward();
			fireball.shoot(dir.normalize());
			golem.level().addFreshEntity(fireball);
			golem.playSound(SoundRegistry.FIRE_BOSS_FIREBALL.get(), 4.0F, 1.0F);
		}
	}

	@Override
	public List<MutableComponent> getDetail(int v) {
		return List.of(Component.translatable(getDescriptionId() + ".desc",
				// 描述里写的是「低于上限的%s」——%s 要自带 %（照 MG 的 CataArmorHelper#healthPct 惯例）
				Component.literal(Math.round(LOW_HEALTH_RATIO * 100) + "%").withStyle(ChatFormatting.AQUA),
				Component.literal("" + (int) EXPLOSION_RADIUS).withStyle(ChatFormatting.AQUA)).withStyle(ChatFormatting.GREEN));
	}

}
