package fixture;

import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Opcodes;

/** The host's ASM must remain old while the agent uses its isolated copy. */
public final class OldAsmCompatibilityProbe {
    public static void main(String[] arguments) throws Exception {
        boolean rejected = false;
        try {
            new ClassVisitor(Opcodes.ASM9) { };
        } catch (IllegalArgumentException expected) {
            if (!expected.getMessage().contains("Unsupported api 589824")) throw expected;
            rejected = true;
        }
        if (!rejected) throw new AssertionError("Expected ASM 7 on the host classpath");
        InstrumentationProbe.main(arguments);
    }
}
