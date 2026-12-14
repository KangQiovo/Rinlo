package io.github.kangqiovo.rinlo.buildlogic;

import com.android.build.api.instrumentation.AsmClassVisitorFactory;
import com.android.build.api.instrumentation.ClassContext;
import com.android.build.api.instrumentation.ClassData;
import com.android.build.api.instrumentation.InstrumentationParameters;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Compatibility bridge for the pinned Trixnity 5.10.1 Android JNI binding only.
 * Keeps the native libraries and protocol unchanged. A dependency update must
 * explicitly review this allowlist and the expected three call sites.
 */
public abstract class VodozemacFenceTransform
        implements AsmClassVisitorFactory<InstrumentationParameters.None> {
    private static final String PREFIX = "de.connect2x.trixnity.vodozemac.utils.";
    private static final String NATIVE = PREFIX + "Native_jniKt";
    private static final String CLEANABLE = PREFIX + "CleanableImpl";
    private static final String HELPER = "io/github/kangqiovo/rinlo/compat/ReachabilityFence";
    private static final String DESCRIPTOR = "(Ljava/lang/Object;)V";
    private static final String CLEANABLE_CONSTRUCTOR = "(Lde/connect2x/trixnity/vodozemac/utils/Managed;"
            + "Ljava/lang/Runnable;Lde/connect2x/trixnity/vodozemac/utils/Cleaner;)V";

    @Override
    public boolean isInstrumentable(ClassData data) {
        return NATIVE.equals(data.getClassName()) || CLEANABLE.equals(data.getClassName());
    }

    @Override
    public ClassVisitor createClassVisitor(ClassContext context, ClassVisitor next) {
        String className = context.getCurrentClassData().getClassName();
        int expected = NATIVE.equals(className) ? 1 : CLEANABLE.equals(className) ? 2 : -1;
        if (expected < 0) throw new IllegalStateException("Unexpected JNI fence transform target");
        return new ClassVisitor(Opcodes.ASM9, next) {
            private int rewritten;

            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor,
                                             String signature, String[] exceptions) {
                MethodVisitor downstream = super.visitMethod(access, name, descriptor, signature, exceptions);
                return new MethodVisitor(Opcodes.ASM9, downstream) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String method,
                                                String desc, boolean isInterface) {
                        boolean fence = method.equals("reachabilityFence") && desc.equals(DESCRIPTOR)
                                && (owner.equals("java/lang/ref/Reference")
                                || owner.equals("java/lang/ref/PhantomReference"));
                        if (fence) {
                            boolean allowedMethod = NATIVE.equals(className)
                                    ? name.equals("reachabilityBarrier") && descriptor.equals(DESCRIPTOR)
                                        && owner.equals("java/lang/ref/Reference")
                                    : name.equals("<init>") && descriptor.equals(CLEANABLE_CONSTRUCTOR)
                                        && owner.equals("java/lang/ref/PhantomReference");
                            if (!allowedMethod || opcode != Opcodes.INVOKESTATIC || isInterface) {
                                throw new IllegalStateException("Unexpected JNI reachability fence call site");
                            }
                            rewritten++;
                            super.visitMethodInsn(opcode, HELPER, method, desc, false);
                        } else {
                            super.visitMethodInsn(opcode, owner, method, desc, isInterface);
                        }
                    }
                };
            }

            @Override
            public void visitEnd() {
                if (rewritten != expected) {
                    throw new IllegalStateException("Pinned JNI fence layout changed in " + className
                            + ": expected " + expected + " calls, observed " + rewritten);
                }
                super.visitEnd();
            }
        };
    }
}
