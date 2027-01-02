package sandbox;

import java.lang.classfile.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;

import static java.lang.constant.ConstantDescs.*;

// Isolated evaluator only. Both SDKs expose the same synchronized budget boundary, including
// read-only questions. Observe the turns and the settled charge, never headers or API keys.
public final class BudgetProbe implements ClassFileTransformer {
    private static final ClassDesc SINK = ClassDesc.of("java.util.function.Consumer");

    public static void premain(String options, Instrumentation instrumentation) {
        if ("true".equals(System.getProperty("eval.comparison"))) {
            instrumentation.addTransformer(new BudgetProbe());
        }
    }

    @Override
    public byte[] transform(ClassLoader loader, String name, Class<?> type, ProtectionDomain domain, byte[] bytes) {
        if (!"dev/luke/assistant/RequestBudget".equals(name)) return null;
        // Stack maps can mention Tariff and other types visible only to the IDE's plugin class loader.
        var hierarchy = ClassHierarchyResolver.ofResourceParsing(loader).orElse(ClassHierarchyResolver.defaultResolver());
        var file = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(hierarchy));
        var model = file.parse(bytes);
        var owner = model.thisClass().asSymbol();
        return file.transformClass(model, ClassTransform.endHandler(b -> b.withField("evalSink", SINK, ClassFile.ACC_PUBLIC))
            .andThen(observe(owner, "reserve", 1)).andThen(observe(owner, "record", 2)));
    }

    private static ClassTransform observe(ClassDesc owner, String name, int slot) {
        return ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString(name), new CodeTransform() {
            @Override
            public void atStart(CodeBuilder b) {
                b.aload(0).getfield(owner, "evalSink", SINK).aload(slot)
                    .invokeinterface(SINK, "accept", MethodTypeDesc.of(CD_void, CD_Object));
            }

            @Override
            public void accept(CodeBuilder b, CodeElement e) {
                b.with(e);
            }
        });
    }
}
