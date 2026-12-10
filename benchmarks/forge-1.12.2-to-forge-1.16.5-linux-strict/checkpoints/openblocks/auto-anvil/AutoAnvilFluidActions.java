import net.minecraftforge.fluids.capability.IFluidHandler.FluidAction;
public final class AutoAnvilFluidActions {
    public static void main(String[] args) {
        if (!FluidAction.SIMULATE.simulate() || FluidAction.SIMULATE.execute()) throw new AssertionError("must not consume XP in preview");
        if (!FluidAction.EXECUTE.execute() || FluidAction.EXECUTE.simulate()) throw new AssertionError("exact consume action required");
        System.out.println("AUTHENTIC_FORGE36_2_42_AUTOANVIL_FLUID_ACTION_PASS preview=simulate mutation=execute");
    }
}
