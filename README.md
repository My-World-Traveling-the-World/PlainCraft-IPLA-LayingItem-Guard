<div align="center">

# PlainCraft IPLA LayingItem Guard

**修复 IPLA「平放物品」与 Easy Magic 附魔台交互时的强转崩溃 —— 定点 ASM 字节码补丁**

![Minecraft 1.21.1](https://img.shields.io/badge/Minecraft-1.21.1-62B47A?style=flat-square)
![Loader Fabric](https://img.shields.io/badge/Loader-Fabric-DBD0B4?style=flat-square)
![Java 21+](https://img.shields.io/badge/Java-21%2B-ED8B00?style=flat-square)
![Type ASM Binary Patch](https://img.shields.io/badge/Type-ASM%20Binary%20Patch-7A5AF8?style=flat-square)
![Target IPLA 5.3](https://img.shields.io/badge/Target-ipla--5.3-2F81F7?style=flat-square)
![License 未声明](https://img.shields.io/badge/License-%E6%9C%AA%E5%A3%B0%E6%98%8E-lightgrey?style=flat-square)
[![GitHub Stars](https://img.shields.io/github/stars/My-World-Traveling-the-World/PlainCraft-IPLA-LayingItem-Guard?style=flat-square)](https://github.com/My-World-Traveling-the-World/PlainCraft-IPLA-LayingItem-Guard/stargazers)
[![GitHub Issues](https://img.shields.io/github/issues/My-World-Traveling-the-World/PlainCraft-IPLA-LayingItem-Guard?style=flat-square)](https://github.com/My-World-Traveling-the-World/PlainCraft-IPLA-LayingItem-Guard/issues)

</div>

---

## 简介

本仓库不是独立加载的 Fabric 模组，而是一个**离线 ASM 字节码补丁器**，用于修补上游 **IPLA（平放物品）** 的 Fabric 1.21.1 JAR，解决当玩家踩在 **Easy Magic** 附魔台上方块时，由 **Presence Footsteps** 等逻辑触发碰撞箱查询导致的 `ClassCastException` 崩溃。

### 崩溃症状与堆栈

```text
ClassCastException: EnchantmentTableWithInventoryBlockEntity cannot be cast to LayingItemEntity
    at com.akicater.blocks.LayingItem.getShape(LayingItem.java:120)
    ← Presence Footsteps 在玩家踩到 Easy Magic 附魔台时触发
```

## 根因分析

`com.akicater.blocks.LayingItem.method_9530`（对应 `getShape(BlockState, BlockGetter, BlockPos, CollisionContext)`）会先通过 `BlockGetter.getBlockEntity(pos)` 获取方块实体，随后直接对其执行**无条件 `checkcast LayingItemEntity`**。

原方法仅针对方块实体为 `null`（`ifnull`）时回退至父类 `BaseEntityBlock.getShape`，却遗漏了「方块实体非空但并非 `LayingItemEntity`」（例如 Easy Magic 的 `EnchantmentTableWithInventoryBlockEntity`）的场景。

## ASM 字节码补丁机制

补丁入口为 [IplaLayingItemPatch.java](src/main/java/local/plaincraftiplalayingitemguard/IplaLayingItemPatch.java)，基于 **ASM Tree API**（`ClassReader` -> `ClassNode` -> `ClassWriter(ClassWriter.COMPUTE_MAXS)`）改写目标 JAR：

- **最小改动策略**：只对 `com/akicater/blocks/LayingItem.class` 内的 `method_9530`（签名 `(Lnet/minecraft/class_2680;Lnet/minecraft/class_1922;Lnet/minecraft/class_2338;Lnet/minecraft/class_3726;)Lnet/minecraft/class_265;`）注入方法头守卫，使用 `COMPUTE_MAXS` 并显式插入 `FrameNode(Opcodes.F_SAME)`，其余类与方法帧表原样保留。
- **注入逻辑**：
  1. 调用 `world.getBlockEntity(pos)`（`net/minecraft/class_1922.method_8321`）；
  2. 执行 `instanceof com/akicater/blocks/LayingItemEntity`；
  3. 若不为 `LayingItemEntity`（含 `null`），直接通过 `INVOKESPECIAL net/minecraft/class_2237.method_9530` 回退至父类 `BaseEntityBlock.getShape` 并返回；
  4. 若确认是 `LayingItemEntity`，则跳转至原方法逻辑，合法路径行为完全不变。

```mermaid
flowchart TD
    A["进入 LayingItem.getShape (method_9530)"] --> B["调用 world.getBlockEntity(pos)"]
    B --> C{"结果 instanceof LayingItemEntity?"}
    C -- "是" --> D["执行 IPLA 原有碰撞箱逻辑"]
    C -- "否 (如 Easy Magic 附魔台实体或 null)" --> E["INVOKESPECIAL BaseEntityBlock.getShape 并直接返回"]
```

## 基线 JAR 与环境要求

- **目标基线 JAR**：Fabric 1.21.1（Intermediary 映射）版本的 IPLA JAR（如 `ipla-mc1.21.1-fabric-5.3.jar`）。补丁器强校验 `com/akicater/blocks/LayingItem.class` 及 `method_9530` 签名是否存在，未命中会直接抛错中止。
- **工具链依赖**：JDK 21（`javac`、`java`、`javap`）与 ASM JARs（`build_patch.py` 通过 `ASM_DIR` 加载；跨环境执行时请按本地 JDK 与 ASM 路径调整脚本常量）。

## 构建与验证

运行 [build_patch.py](build_patch.py) 执行全离线编译、打补丁与完整性校验（任一步失败即非零退出）：

```powershell
python build_patch.py "<原版 ipla jar 路径>" ".\build\ipla-mc1.21.1-fabric-5.3-patched.jar"
```

### 验证机制说明

| 验证步骤 | 实现位置 | 检查内容 |
| --- | --- | --- |
| **1. 编译补丁器** | [build_patch.py](build_patch.py) | 使用 JDK 21 + ASM 编译 `IplaLayingItemPatch.java` |
| **2. 注入补丁** | [IplaLayingItemPatch.java](src/main/java/local/plaincraftiplalayingitemguard/IplaLayingItemPatch.java) | 复制全部 ZIP 条目并保留时间戳，仅改写 `LayingItem.class` |
| **3. 字节码反汇编校验** | [build_patch.py](build_patch.py) | 调用 `javap -p -c` 定位并打印注入的 `instanceof` 守卫字节码 |
| **4. 逐条目 SHA-256 比对** | [build_patch.py](build_patch.py) | 验证条目总数一致且**只有** `com/akicater/blocks/LayingItem.class` 发生字节变更 |

> [!NOTE]
> 本仓库目前未设置独立的 Java 单元测试文件（无 `src/test` 目录），构建期自动验证由 `build_patch.py` 中的反汇编检查与逐条目 SHA-256 隔离比对承担。

## 目录结构

```text
plaincraft-ipla-layingitem-guard/
├── .github/
│   ├── ISSUE_TEMPLATE/
│   │   ├── bug_report.md
│   │   └── feature_request.md
│   └── PULL_REQUEST_TEMPLATE.md
├── src/main/java/local/plaincraftiplalayingitemguard/
│   └── IplaLayingItemPatch.java         # ASM 字节码补丁器
├── .gitattributes
├── .gitignore
└── build_patch.py                       # 一键构建与反汇编/SHA-256 校验脚本
```

## 许可证

本仓库源码与脚本中未包含 `LICENSE` 文件与许可证声明（**未声明**），仅限 PlainCraft /「云游四海」整合包内部维护与构建使用；补丁目标本身归属于上游 IPLA 模组。
---

## 🧩 云游四海生态

本项目属于 **[云游四海（PlainCraft）](https://github.com/My-World-Traveling-the-World)** Minecraft 1.21.1 Fabric 开源模组生态：

- 🌏 **[云游四海组织主页](https://github.com/My-World-Traveling-the-World)** — 全生态 44 个公开模组/组件索引与世界生成架构总览
- 🔌 **[PlainCraft-Worldgen-API](https://github.com/My-World-Traveling-the-World/PlainCraft-Worldgen-API)** — 公共世界生成与负载协同前置契约（`roadweaver_api`）
- 🌊 **[Streams-Reflowing](https://github.com/My-World-Traveling-the-World/Streams-Reflowing)** → 🏯 **[PlainCraft-Great-Wall](https://github.com/My-World-Traveling-the-World/PlainCraft-Great-Wall)** → 🛤️ **[Roadweaver-Remastered](https://github.com/My-World-Traveling-the-World/Roadweaver-Remastered)** — 主世界严格串行生成核心三部曲
