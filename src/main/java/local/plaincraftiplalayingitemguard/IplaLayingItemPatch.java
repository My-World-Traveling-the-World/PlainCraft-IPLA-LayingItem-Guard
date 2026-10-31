package local.plaincraftiplalayingitemguard;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * IPLA「平放物品」崩溃修复 —— 对第三方 jar 做定点字节码补丁。
 *
 * <p>崩溃：{@code ClassCastException: ...EnchantmentTableWithInventoryBlockEntity cannot be
 * cast to ...LayingItemEntity} at {@code LayingItem.getShape(...)}，由 Presence Footsteps 在
 * 玩家踩到 Easy Magic 附魔台时触发。
 *
 * <p>根因：{@code LayingItem.method_9530}（= {@code getShape}）先
 * {@code getBlockEntity(pos)} 再【无条件】{@code checkcast LayingItemEntity}。当该位置的方块
 * 实体不是 LayingItemEntity（例如 Easy Magic 的附魔台实体）时强转即抛。原逻辑对「实体为
 * null」有 {@code ifnull} 回退，但漏了「实体不是 LayingItemEntity」的情况。
 *
 * <p>补丁：方法头插入守卫 —— 若 {@code getBlockEntity(pos)} 不是 {@code LayingItemEntity}，
 * 直接回退父类 {@code BaseEntityBlock.getShape}（与原逻辑的 fallback 逐指令一致）；只有确认
 * 是 LayingItemEntity 才走原逻辑。合法路径（方块实体确实是 LayingItemEntity）行为不变。
 *
 * <p>用法：{@code IplaLayingItemPatch <输入.jar> <输出.jar>}
 */
public final class IplaLayingItemPatch {

    private static final String LAYING_ITEM = "com/akicater/blocks/LayingItem";
    private static final String LAYING_ITEM_ENTRY = LAYING_ITEM + ".class";
    private static final String LAYING_ITEM_ENTITY = "com/akicater/blocks/LayingItemEntity";
    private static final String GET_SHAPE = "method_9530";
    // (BlockState, BlockGetter, BlockPos, CollisionContext) -> VoxelShape
    private static final String GET_SHAPE_DESC =
            "(Lnet/minecraft/class_2680;Lnet/minecraft/class_1922;Lnet/minecraft/class_2338;"
            + "Lnet/minecraft/class_3726;)Lnet/minecraft/class_265;";
    // BlockGetter.getBlockEntity(BlockPos) -> BlockEntity
    private static final String GET_BLOCK_ENTITY_OWNER = "net/minecraft/class_1922";
    private static final String GET_BLOCK_ENTITY = "method_8321";
    private static final String GET_BLOCK_ENTITY_DESC =
            "(Lnet/minecraft/class_2338;)Lnet/minecraft/class_2586;";
    // BaseEntityBlock.getShape —— 原方法 fallback 的 invokespecial 目标
    private static final String BASE_ENTITY_BLOCK = "net/minecraft/class_2237";

    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            System.err.println("用法: IplaLayingItemPatch <输入.jar> <输出.jar>");
            System.exit(2);
        }
        Path in = Paths.get(args[0]);
        Path out = Paths.get(args[1]);
        if (!Files.isRegularFile(in)) {
            throw new IllegalArgumentException("输入 jar 不存在: " + in);
        }
        Files.createDirectories(out.toAbsolutePath().getParent());

        boolean patched = false;
        List<String> changed = new ArrayList<>();
        int entries = 0;

        try (ZipFile zip = new ZipFile(in.toFile());
             ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(out))) {
            Enumeration<? extends ZipEntry> it = zip.entries();
            while (it.hasMoreElements()) {
                ZipEntry entry = it.nextElement();
                entries++;
                byte[] data;
                try (InputStream is = zip.getInputStream(entry)) {
                    data = readAll(is);
                }
                if (LAYING_ITEM_ENTRY.equals(entry.getName())) {
                    byte[] patchedBytes = patchLayingItem(data);
                    if (!java.util.Arrays.equals(data, patchedBytes)) {
                        changed.add(entry.getName());
                    }
                    data = patchedBytes;
                    patched = true;
                }
                ZipEntry copy = new ZipEntry(entry.getName());
                copy.setTime(entry.getTime());
                zos.putNextEntry(copy);
                zos.write(data);
                zos.closeEntry();
            }
        }

        if (!patched) {
            throw new IllegalStateException("未找到 " + LAYING_ITEM_ENTRY + "，输入 jar 不是预期的 IPLA 版本");
        }
        System.out.println("[patch] 条目总数: " + entries);
        System.out.println("[patch] LayingItem.getShape: 已注入 instanceof 守卫");
        System.out.println("[patch] 字节变化的条目: " + changed.size() + " -> " + changed);
    }

    /**
     * 在 {@code method_9530} 方法头插入：若方块实体不是 LayingItemEntity 则回退父类 getShape。
     *
     * <p>局部变量表：0=this, 1=state, 2=world, 3=pos, 4=context。
     */
    private static byte[] patchLayingItem(byte[] classBytes) {
        ClassNode cn = readClass(classBytes);
        boolean hit = false;
        for (MethodNode mn : cn.methods) {
            if (GET_SHAPE.equals(mn.name) && GET_SHAPE_DESC.equals(mn.desc)) {
                if (mn.instructions == null || mn.instructions.size() == 0) {
                    throw new IllegalStateException("LayingItem.method_9530 没有方法体，无法补丁");
                }
                LabelNode proceed = new LabelNode();
                InsnList prefix = new InsnList();
                // world.getBlockEntity(pos)
                prefix.add(new VarInsnNode(Opcodes.ALOAD, 2));
                prefix.add(new VarInsnNode(Opcodes.ALOAD, 3));
                prefix.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, GET_BLOCK_ENTITY_OWNER,
                        GET_BLOCK_ENTITY, GET_BLOCK_ENTITY_DESC, true));
                // instanceof LayingItemEntity
                prefix.add(new TypeInsnNode(Opcodes.INSTANCEOF, LAYING_ITEM_ENTITY));
                prefix.add(new JumpInsnNode(Opcodes.IFNE, proceed));
                // 不是 LayingItemEntity -> 回退父类 BaseEntityBlock.getShape
                prefix.add(new VarInsnNode(Opcodes.ALOAD, 0));
                prefix.add(new VarInsnNode(Opcodes.ALOAD, 1));
                prefix.add(new VarInsnNode(Opcodes.ALOAD, 2));
                prefix.add(new VarInsnNode(Opcodes.ALOAD, 3));
                prefix.add(new VarInsnNode(Opcodes.ALOAD, 4));
                prefix.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, BASE_ENTITY_BLOCK,
                        GET_SHAPE, GET_SHAPE_DESC, false));
                prefix.add(new InsnNode(Opcodes.ARETURN));
                prefix.add(proceed);
                // 进入原代码处：栈空、局部变量仅 this + 4 参数 -> F_SAME
                prefix.add(new FrameNode(Opcodes.F_SAME, 0, null, 0, null));
                mn.instructions.insert(prefix);
                hit = true;
                break;
            }
        }
        if (!hit) {
            throw new IllegalStateException("未找到 LayingItem.method_9530" + GET_SHAPE_DESC);
        }
        return writeClass(cn);
    }

    private static ClassNode readClass(byte[] bytes) {
        ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, 0);
        return cn;
    }

    /** 用 COMPUTE_MAXS，新增分支的帧由显式 F_SAME 提供，改动面压到最小。 */
    private static byte[] writeClass(ClassNode cn) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cn.accept(cw);
        return cw.toByteArray();
    }

    private static byte[] readAll(InputStream is) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) > 0) {
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private IplaLayingItemPatch() {
    }
}
