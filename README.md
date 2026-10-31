# plaincraft-ipla-layingitem-guard

修复 IPLA「平放物品」mod 与 Easy Magic 附魔台的崩溃。

## 崩溃

```
ClassCastException: EnchantmentTableWithInventoryBlockEntity cannot be cast to LayingItemEntity
    at com.akicater.blocks.LayingItem.getShape(LayingItem.java:120)
    ← Presence Footsteps 在玩家踩到 Easy Magic 附魔台时触发
```

## 根因

`com.akicater.blocks.LayingItem.method_9530`（`getShape`）对脚下方块实体做**无条件
checkcast** 成 `LayingItemEntity`，但该位置可能是 Easy Magic 的附魔台实体
（`EnchantmentTableWithInventoryBlockEntity`），强转即抛。

原逻辑只对「实体为 null」回退父类，漏了「实体不是 LayingItemEntity」的情况。

## 补丁

在 `method_9530` 方法头插入 `instanceof` 守卫：方块实体不是 `LayingItemEntity` 时直接
回退父类 `BaseEntityBlock.getShape`；是才走原逻辑。合法路径行为不变。

## 构建

```
python build_patch.py <原版 ipla jar> <输出 jar>
```

例：

```
python build_patch.py "D:\minecraft\...\mods\ipla-mc1.21.1-fabric-5.3.jar" ".\ipla-mc1.21.1-fabric-5.3-patched.jar"
```

构建脚本会编译补丁器、打补丁、反汇编展示注入点、逐条目 SHA-256 比对（必须只有
`LayingItem.class` 一个类变化）。
