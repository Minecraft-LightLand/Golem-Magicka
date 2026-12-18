package dev.xkmc.golemmagicka.init.reg;

import com.tterrag.registrate.builders.ItemBuilder;
import com.tterrag.registrate.providers.ProviderType;
import com.tterrag.registrate.util.entry.RegistryEntry;
import com.tterrag.registrate.util.nullness.NonNullSupplier;
import dev.xkmc.golemmagicka.content.modifier.ManaMendingModifier;
import dev.xkmc.golemmagicka.content.modifier.PyriumBlockModifier;
import dev.xkmc.golemmagicka.content.modifier.PyriumDaggerSwarmModifier;
import dev.xkmc.golemmagicka.content.modifier.PyriumDaggerZoneModifier;
import dev.xkmc.golemmagicka.content.modifier.PyriumFireballModifier;
import dev.xkmc.golemmagicka.content.modifier.PyriumRaiseHellModifier;
import dev.xkmc.golemmagicka.init.GolemMagicka;
import dev.xkmc.l2library.base.L2Registrate;
import dev.xkmc.modulargolems.content.item.upgrade.SimpleUpgradeItem;
import dev.xkmc.modulargolems.content.core.StatFilterType;
import dev.xkmc.modulargolems.content.modifier.base.AttributeGolemModifier;
import dev.xkmc.modulargolems.content.modifier.base.GolemModifier;
import dev.xkmc.modulargolems.init.ModularGolems;
import dev.xkmc.modulargolems.init.registrate.GolemItems;
import dev.xkmc.modulargolems.init.registrate.GolemTypes;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.client.model.generators.ModelFile;
import org.apache.commons.lang3.mutable.Mutable;
import org.apache.commons.lang3.mutable.MutableObject;

import javax.annotation.Nullable;
import java.util.function.Supplier;

public class GMModifiers {

	public static final RegistryEntry<GolemModifier> MANA_REGEN;
	public static final RegistryEntry<GolemModifier> CD_REDUCTION;
	public static final RegistryEntry<GolemModifier> MANA_MENDING;
	public static final RegistryEntry<GolemModifier> PYRIUM_DAGGER_SWARM;
	public static final RegistryEntry<GolemModifier> PYRIUM_DAGGER_ZONE;
	public static final RegistryEntry<GolemModifier> PYRIUM_BLOCK;
	public static final RegistryEntry<GolemModifier> PYRIUM_RAISE_HELL;
	public static final RegistryEntry<GolemModifier> PYRIUM_FIREBALL;

	static {
		MANA_REGEN = reg("mana_regen", () -> new AttributeGolemModifier(4,
				new AttributeGolemModifier.AttrEntry(GMTypes.STAT_MANA_REGEN, () -> 0.1)
		), null);
		CD_REDUCTION = reg("cooldown_reduction", () -> new AttributeGolemModifier(4,
				new AttributeGolemModifier.AttrEntry(GMTypes.STAT_CD, () -> 0.1)
		), null);
		MANA_MENDING = reg("mana_mending", ManaMendingModifier::new,
				"Use mana regen to repair itself when health percentage is lower than mana percentage");
		PYRIUM_DAGGER_SWARM = reg("pyrium_dagger_swarm", () -> new PyriumDaggerSwarmModifier(StatFilterType.ATTACK, 2),
				"Summon %s fiery daggers that launch toward the target after a short delay");
		PYRIUM_DAGGER_ZONE = reg("pyrium_dagger_zone", () -> new PyriumDaggerZoneModifier(StatFilterType.ATTACK, 2),
				"Hurl %s fiery daggers toward the target; on landing they form a dagger field that damages targets within after a short delay and leaves a scorching zone");
		PYRIUM_BLOCK = reg("pyrium_block", () -> new PyriumBlockModifier(StatFilterType.HEAD, 1),
				"Chance to block damage when attacked");
		PYRIUM_RAISE_HELL = reg("pyrium_raise_hell", () -> new PyriumRaiseHellModifier(StatFilterType.MOVEMENT, 1),
				"Leap to perform a falling attack, dealing area damage on landing. Damage taken while leaping is reduced by %s. When below %s of max health, can chain up to %s leaps; the damage dealt and attack range increase with each leap");
		PYRIUM_FIREBALL = reg("pyrium_fireball", () -> new PyriumFireballModifier(StatFilterType.ATTACK, 2),
				"Launch a fireball at the target; damage dealt and explosion radius scale with spell power. When below %s of max health, it fires a charged fireball with an explosion radius of %s; its damage dealt scales with attack damage");
	}

	public static <T extends GolemModifier> RegistryEntry<T> reg(String id, NonNullSupplier<T> sup, @Nullable String def) {
		Mutable<RegistryEntry<T>> holder = new MutableObject<>();
		L2Registrate.GenericBuilder<GolemModifier, T> ans = GolemMagicka.REGISTRATE.generic(GolemTypes.MODIFIERS, id, sup).defaultLang();
		if (def != null) {
			ans.addMiscData(ProviderType.LANG, (pvd) -> pvd.add(holder.getValue().get().getDescriptionId() + ".desc", def));
		}
		RegistryEntry<T> result = ans.register();
		holder.setValue(result);
		return result;
	}

	public static ItemBuilder<SimpleUpgradeItem, L2Registrate> regUpgradeImpl(String id, Supplier<RegistryEntry<? extends GolemModifier>> mod, int level, boolean foil, String modid) {
		return GolemMagicka.REGISTRATE.item(id, (p) -> new SimpleUpgradeItem(p, mod.get()::get, level, foil))
				.model((ctx, pvd) -> pvd.generated(ctx, new ResourceLocation(modid, "item/upgrades/" + id))
						.override().predicate(new ResourceLocation(ModularGolems.MODID, "blue_arrow"), 0.5f)
						.model(pvd.getBuilder(pvd.name(ctx) + "_purple")
								.parent(new ModelFile.UncheckedModelFile("item/generated"))
								.texture("layer0", new ResourceLocation(modid, "item/upgrades/" + id))
								.texture("layer1", new ResourceLocation(ModularGolems.MODID, "item/purple_arrow")))
						.end().override().predicate(new ResourceLocation(ModularGolems.MODID, "blue_arrow"), 1)
						.model(pvd.getBuilder(pvd.name(ctx) + "_blue")
								.parent(new ModelFile.UncheckedModelFile("item/generated"))
								.texture("layer0", new ResourceLocation(modid, "item/upgrades/" + id))
								.texture("layer1", new ResourceLocation(ModularGolems.MODID, "item/blue_arrow")))
						.end())
				.tab(GolemItems.UPGRADES.getKey());
	}


	public static void register() {

	}

}
