import mods.zensummoning.SummoningDirector;
import mods.zensummoning.SummoningAttempt;
import mods.zensummoning.SummoningInfo;
import mods.zensummoning.MobInfo;

SummoningDirector.addSummonInfo(
  SummoningInfo.create()
    .setCatalyst(<item:minecraft:stick>)
    .setConsumeCatalyst(false)
    .setReagents([<item:minecraft:stone> * 2])
    .addMob(MobInfo.create().setMob(<entityType:minecraft:chicken>))
);
SummoningDirector.addSummonInfo(
  SummoningInfo.create()
    .setCatalyst(<item:minecraft:blaze_rod>)
    .setReagents([<item:minecraft:stone> * 2])
    .addMob(MobInfo.create().setMob(<entityType:minecraft:chicken>))
    .setMutator((attempt as SummoningAttempt) => {
      attempt.success = false;
      attempt.message = "zen_native_fixture.denied";
    })
);
println("ZEN_NATIVE_OLD_STYLE_SCRIPT_EXECUTED");
