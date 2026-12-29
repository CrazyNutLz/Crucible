package cpw.mods.fml.common;

import net.minecraft.crash.CrashReport;
import net.minecraft.crash.CrashReportCategory;

/** Only the error reporter depends on an initialized FML LaunchClassLoader.
 * This fixture is compiled into the isolated level test classpath alone. */
public final class FMLCommonHandler {
    public static FMLCommonHandler instance() { return new FMLCommonHandler(); }
    public void enhanceCrashReport(CrashReport report, CrashReportCategory category) {}
}
