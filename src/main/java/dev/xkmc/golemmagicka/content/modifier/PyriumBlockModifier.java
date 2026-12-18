package dev.xkmc.golemmagicka.content.modifier;

import dev.xkmc.modulargolems.content.core.StatFilterType;
import dev.xkmc.modulargolems.content.entity.common.AbstractGolemEntity;
import dev.xkmc.modulargolems.content.modifier.base.GolemModifier;
import dev.xkmc.modulargolems.content.modifier.special.ICooldownSkill;
import io.redspace.ironsspellbooks.registries.SoundRegistry;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.entity.living.LivingAttackEvent;

import java.util.List;

/**
 * 炽焰格挡：复刻受火者 {@code FireBossEntity.hurt} 里的招架（parry）。
 * <p>
 * 原版逻辑（逐条对照 {@code FireBossEntity.hurt}）：
 * <ul>
 *   <li>服务端 + 战斗中 + 招架冷却结束 + 伤害来自实体 + 非无视无敌伤害；</li>
 *   <li>伤害来源在正面约 117°（{@code dot >= 0.35}）视野内；</li>
 *   <li>满足后以 {@link #PARRY_CHANCE} 概率<b>完全免疫这一次</b>伤害；</li>
 *   <li>成功后 {@code parryCooldown = 100}，冷却内不再招架。</li>
 * </ul>
 * <b>注意：原 boss 没有「格挡持续窗口」</b>——每次受击独立掷概率，挡到就进冷却。
 * （MG 的霆浪锚有 {@code BLOCK_DURATION} 窗口，那是因为斯库拉本体本来就有，
 * 不能套到这里。）
 * <p>
 * <b>不生成实体、不加粒子：</b>原 boss 招架成功时 {@code procSpectralDagger()} 只把
 * {@code daggerTime} 置 15，由 {@code FireBossRenderer} 在<b>左手渲染</b>一把幽灵匕首；
 * 对应的粒子代码在 {@code FireBossModel.handleParticles} 里整段被注释（{@code fixme}），
 * 所以实际只有 {@code offhand_parry} 动画 + {@link SoundRegistry#FIRE_DAGGER_PARRY} 音效。
 * 傀儡没有那套渲染层，因此这里只播音效。
 */
public class PyriumBlockModifier extends GolemModifier implements ICooldownSkill {

	/** 招架成功后的冷却（tick），照 Boss {@code parryCooldown = 100}。 */
	public static final int COOLDOWN = 60;
	/** 招架成功概率，照 Boss {@code random.nextFloat() < 0.5}。 */
	public static final float PARRY_CHANCE = 0.5F;
	/** 正面视野阈值，照 Boss 的 {@code dot >= 0.35}（约 117°）。 */
	public static final double FACING_DOT = 0.35D;

	private static final String KEY_COOLDOWN = "PyriumBlockCd";

	public PyriumBlockModifier(StatFilterType type, int maxLevel) {
		super(type, maxLevel);
	}

	@Override
	public void onAttacked(AbstractGolemEntity<?, ?> entity, LivingAttackEvent event, int level) {
		if (entity.level().isClientSide()) return;
		var src = event.getSource();
		// 环境伤害 / 无视无敌的伤害不招架
		if (src.getEntity() == null) return;
		if (src.is(DamageTypeTags.BYPASSES_INVULNERABILITY)) return;
		var data = entity.getPersistentData();
		long time = entity.level().getGameTime();
		// 冷却期内正常受伤
		if (time < data.getLong(KEY_COOLDOWN)) return;
		// 只招架正面来的伤害（照 Boss 的视野判定）
		var pos = src.getSourcePosition();
		if (pos != null) {
			Vec3 dir = pos.subtract(entity.position());
			if (dir.lengthSqr() > 1.0E-4D && dir.normalize().dot(entity.getForward()) < FACING_DOT) return;
		}
		// 照 Boss 的 50% 概率
		if (entity.getRandom().nextFloat() >= PARRY_CHANCE) return;
		// 招架成功：完全免疫这一次伤害，进入冷却
		event.setCanceled(true);
		data.putLong(KEY_COOLDOWN, time + COOLDOWN);
		entity.level().playSound(null, entity.getX(), entity.getY(), entity.getZ(),
				SoundRegistry.FIRE_DAGGER_PARRY.get(), SoundSource.HOSTILE, 1.0F, 1.0F);
	}

	@Override
	public int getRemainingCooldown(AbstractGolemEntity<?, ?> golem) {
		return (int) Math.max(0, golem.getPersistentData().getLong(KEY_COOLDOWN) - golem.level().getGameTime());
	}

	@Override
	public String getCooldownNameKey() {
		return getDescriptionId();
	}

	@Override
	public List<MutableComponent> getDetail(int v) {
		return List.of(Component.translatable(getDescriptionId() + ".desc").withStyle(ChatFormatting.GREEN));
	}

}
