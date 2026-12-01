package dev.xkmc.golemmagicka.init.data;

import dev.xkmc.golemmagicka.init.GolemMagicka;
import dev.xkmc.modulargolems.init.loot.MGGLMGen;
import io.redspace.ironsspellbooks.registries.EntityRegistry;
import net.minecraft.data.PackOutput;

/**
 * 斩铁巨斧「击杀掉落部件」数据生成：受火者(irons_spellbooks:fire_boss) → 炽金(pyrium) 傀儡部件。
 * 复用 ModularGolems 的 {@link MGGLMGen#drop(String, net.minecraft.world.entity.EntityType, String)}
 * （内部构造 DropPartModifier，无需访问其 protected 构造器），产出 slicing_axe_drop_pyrium 与 global_loot_modifiers 条目。
 */
public class GMGLMGen extends MGGLMGen {

	public GMGLMGen(PackOutput output, String modid) {
		super(output, modid);
	}

	@Override
	protected void start() {
		drop(GolemMagicka.MODID, EntityRegistry.FIRE_BOSS.get(), "pyrium");
	}

}
