package com.xml.guard.transform;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * ASM 字节码生成示例，为单元测试提供一个带字段、构造方法和访问器的类。
 *
 * User: ljx
 * Date: 2023/7/18
 * Time: 18:06
 */
public class MyClassWriter extends ClassWriter {
    /** 由 ASM 计算每个方法的最大栈深和局部变量数量。 */
    public MyClassWriter() {
        super(ClassWriter.COMPUTE_MAXS);
    }

    /**
     * 构造 Java 8 类文件的内容。调用结束后可通过 {@link #toByteArray()} 取得类文件字节。
     */
    public void generateClass() {
        // ASM 的类内部名使用斜杠，字段类型描述符中的 L...; 表示引用类型。
        visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "com/example/DynamicClass", null, "java/lang/Object", null);

        // 添加字段
        visitField(Opcodes.ACC_PRIVATE, "name", "Ljava/lang/String;", null, null).visitEnd();

        // 实例方法的局部变量槽 0 存放 this，构造方法先用它调用 Object 的构造方法。
        MethodVisitor constructorVisitor = visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        constructorVisitor.visitCode();
        constructorVisitor.visitVarInsn(Opcodes.ALOAD, 0);
        constructorVisitor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        constructorVisitor.visitInsn(Opcodes.RETURN);
        // 即使启用 COMPUTE_MAXS，仍要调用 visitMaxs 结束方法体。这里的两个值由 ASM 重新计算。
        constructorVisitor.visitMaxs(0, 0);
        constructorVisitor.visitEnd();

        // PUTFIELD 从操作数栈依次消费字符串值与所属实例，因此先加载 this 再加载参数。
        MethodVisitor setNameVisitor = visitMethod(Opcodes.ACC_PUBLIC, "setName", "(Ljava/lang/String;)V", null, null);
        setNameVisitor.visitCode();
        setNameVisitor.visitVarInsn(Opcodes.ALOAD, 0);
        setNameVisitor.visitVarInsn(Opcodes.ALOAD, 1);
        setNameVisitor.visitFieldInsn(Opcodes.PUTFIELD, "com/example/DynamicClass", "name", "Ljava/lang/String;");
        setNameVisitor.visitInsn(Opcodes.RETURN);
        setNameVisitor.visitMaxs(0, 0);
        setNameVisitor.visitEnd();

        // GETFIELD 用 this 读出字段，ARETURN 把引用值从当前方法返回。
        MethodVisitor getNameVisitor = visitMethod(Opcodes.ACC_PUBLIC, "getName", "()Ljava/lang/String;", null, null);
        getNameVisitor.visitCode();
        getNameVisitor.visitVarInsn(Opcodes.ALOAD, 0);
        getNameVisitor.visitFieldInsn(Opcodes.GETFIELD, "com/example/DynamicClass", "name", "Ljava/lang/String;");
        getNameVisitor.visitInsn(Opcodes.ARETURN);
        getNameVisitor.visitMaxs(0, 0);
        getNameVisitor.visitEnd();

        visitEnd();
    }
}

