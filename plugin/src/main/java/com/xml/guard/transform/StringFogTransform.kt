package com.xml.guard.transform

import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.InstrumentationParameters
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes

/**
 * 独立的 ASM 插桩实验。只有通过 AGP 显式注册该工厂后，访问器才会参与变体构建。
 */
abstract class StringFogTransform : AsmClassVisitorFactory<InstrumentationParameters.None> {


    /**
     * 创建挂在 [nextClassVisitor] 前的访问器，让类、字段和方法事件先经过这里，再流向下游。
     * [classContext] 是 AGP 为每个被访问的类提供的上下文，当前实验只依赖 ASM 回调的实参。
     */
    override fun createClassVisitor(
        classContext: ClassContext,
        nextClassVisitor: ClassVisitor
    ): ClassVisitor {

        return object : ClassVisitor(Opcodes.ASM7, nextClassVisitor) {


            /** 输出类头信息，将版本、访问标记、名称和继承声明原样交给下游。 */
            override fun visit(
                version: Int,
                access: Int,
                name: String?,
                signature: String?,
                superName: String?,
                interfaces: Array<out String>?
            ) {
                println("visit version=$version access=$access name=$name signature=$signature superName=$superName interfaces=$interfaces")
                super.visit(version, access, name, signature, superName, interfaces)
            }


            /**
             * 记录字段元数据，并将传给下游的 ConstantValue 设置为实验常量。
             * [value] 是类文件中的常量初值，普通字段在构造方法里的赋值属于单独的指令。
             */
            override fun visitField(
                access: Int,
                name: String?,
                descriptor: String?,
                signature: String?,
                value: Any?
            ): FieldVisitor? {
                println("visitField access=$access name=$name descriptor=$descriptor signature=$signature value=$value")
                // 固定值只用于实验，合法的常量类型取决于 descriptor 和字段定义。
                val visitField = super.visitField(access, name, descriptor, signature, "haha")
                println("visitField=$")
                return visitField
            }

            /** 输出方法签名和声明的异常，返回下游访问器继续接收该方法的指令。 */
            override fun visitMethod(
                access: Int,
                name: String?,
                descriptor: String?,
                signature: String?,
                exceptions: Array<out String>?
            ): MethodVisitor {
                println("visitMethod access=$access name=$name descriptor=$descriptor signature=$signature exceptions=$exceptions")
                val vm = super.visitMethod(access, name, descriptor, signature, exceptions)

                // 留存的插桩实验仅针对名为 test 的方法。在 visitCode 后记录进入，
                // 在无返回值的 RETURN 指令前记录退出，其他返回指令照常传递。
//                if (name == "test") {
//                    return object :MethodVisitor(Opcodes.ASM7, vm){
//
//                        override fun visitCode() {
//                            super.visitCode()
//                            mv.visitFieldInsn(Opcodes.GETSTATIC, "java/lang/System", "out", "Ljava/io/PrintStream;")
//                            mv.visitLdcInsn("Entering method test")
//                            mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/io/PrintStream", "println", "(Ljava/lang/String;)V", false)
//                        }
//
//
//                        override fun visitInsn(opcode:Int) {
//                            if (opcode == Opcodes.RETURN) {
//                                mv.visitFieldInsn(Opcodes.GETSTATIC, "java/lang/System", "out", "Ljava/io/PrintStream;")
//                                mv.visitLdcInsn("Exiting method test")
//                                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/io/PrintStream", "println", "(Ljava/lang/String;)V", false)
//                            }
//                            super.visitInsn(opcode)
//                        }
//                    }
//                }
                return vm
            }
        }
    }

    /** 用全限定类名筛选示例中的 Book，使实验只针对该类。 */
    override fun isInstrumentable(classData: ClassData): Boolean {
        return  classData.className == "com.ljx.example.entity.Book"
    }
}
