# Economy Mod (Fabric 1.21.1)

一个 Fabric 经济模组，包含：

- **经济核心**：基于 JSON 文件的余额存储（每人独立账户），支持存款/取款/转账/排行。
- **类 Vault 指令**：`/money`、`/pay`、`/econ` 等，用法对齐 Vault 插件生态。
- **Text Placeholder API 兼容**：注册 `economymod_*` 占位符，可在任何支持该 API 的界面（HUD、侧边栏、聊天、TAB 等）显示余额。
- **箱子商店（QuickShop 风格）**：手持物品潜行右键箱子 → 聊天栏向导建店；非店主左键/右键即可在聊天栏选数量买卖。支持**双价格**（买入价 / 卖出价）、真实箱子库存、店主在线通知、成交音效。
- **全球市场**：上架手中物品、浏览、购买他人商品（卖家离线也能收款）、下架自己的订单；带**上架费 / 每玩家上限 / 7 天过期**。
- **每日登录奖励**：每天首次上线自动发放（JSON 存档）。
- **全球市场 GUI（纯服务端）**：`/market gui` 打开一个 6 行箱子式界面（排序 / 翻页 / 点击购买 / 自己的订单点击下架）。基于**原版 `GENERIC_9X6` 容器类型**实现，原版客户端天然支持渲染，因此**玩家无需安装本模组**即可看到并操作，所有点击均在服务端拦截处理。
- **全球市场 HUD（可选客户端功能）**：屏幕右上角客户端 UI 浮层（非 boss 条），由服务端推送快照，仅装了本模组的客户端可见。

> 本模组**不自带计分板**，展示完全靠占位符。GUI 与所有命令均为纯服务端，原版客户端可直接使用；客户端安装本模组仅为额外显示 HUD 浮层。服务端必须装。

> 说明：本仓库不含 Gradle Wrapper 二进制（`gradlew`）。请使用本地 Gradle 8.10+ 构建，或先执行 `gradle wrapper` 生成 wrapper。

---

## 构建

前置：JDK 21、Gradle 8.10+。

```bash
cd EconomyMod
gradle wrapper --gradle-version 8.10   # 可选：生成 gradlew
gradle build                          # 产物在 build/libs/economymod-1.0.0.jar
```

把生成的 jar 放进服务端的 `mods/` 目录，**同时**安装 [Text Placeholder API](https://modrinth.com/mod/placeholder-api)（本模组 `depends` 它，缺失会启动失败）。全球市场 GUI 与全部命令对原版客户端即可用，无需玩家安装本模组；仅当想额外显示 HUD 浮层时，客户端才需要装本模组。

---

## 配置文件

首次启动后生成 `<游戏目录>/economymod/config.json`：

| 字段 | 默认 | 含义 |
|---|---|---|
| `currencyName` | `Coin` | 货币名 |
| `currencySymbol` | `""` | 货币符号，如 `$` / `¥` |
| `startingBalance` | `1000.0` | 新玩家初始余额 |
| `decimalPlaces` | `2` | 小数位（0–4） |
| `hudEnabled` | `true` | 全球市场 HUD 浮层总开关 |
| `hudRefreshTicks` | `40` | HUD 刷新间隔（约 2 秒） |
| `maxShopsPerPlayer` | `20` | 每个玩家最多拥有的箱子商店数 |
| `maxListingsPerPlayer` | `10` | 每个玩家最多同时挂出的市场单数 |
| `dailyRewardEnabled` | `true` | 每日登录奖励开关 |
| `dailyRewardAmount` | `100.0` | 每日登录奖励金额 |
| `marketListingFee` | `10.0` | 全球市场上架手续费 |
| `marketListingDurationDays` | `7` | 全球市场挂单过期天数（0 = 不过期） |
| `tradeSoundEnabled` | `true` | 成交时是否播放音效 |
| `rtpCooldownSeconds` | `60` | `/rtp` 冷却（秒） |
| `rtpRadius` | `3000` | `/rtp` 随机传送半径（以原点为中心） |
| `rtpOnlyOverworld` | `true` | `/rtp` 是否只在主世界生效 |
| `maxHomesPerPlayer` | `5` | 每人最多设置的家数量 |
| `tpaCooldownSeconds` | `60` | `/tpa`、`/tpahere` 发起冷却（秒） |
| `tpaRequestTimeoutSeconds` | `120` | 传送请求自动过期（秒） |
| `dbackCooldownSeconds` | `0` | `/dback` 冷却（秒，0 = 无冷却） |

数据文件（均位于 `<游戏目录>/economymod/`）：`balances.json`、`shops.json`、`market.json`、`homes.json`、`deaths.json`。

---

## 指令

### 玩家
| 指令 | 说明 |
|---|---|
| `/money` / `/balance` | 查看自己的余额 |
| `/money top` | 财富排行榜（前 10） |
| `/money pay <玩家> <金额>` | 转账给玩家 |
| `/shop create <buy\|sell> <单价> <数量> [限购次数]` | 对视线的箱子创建单方向商店 |
| `/shop info` | 查看视线箱子的商店信息（双价格） |
| `/shop buy <笔数>` | 向该店购买（等价 `/shop trade`） |
| `/shop sell <笔数>` | 把手持物品卖给该店 |
| `/shop setbuyprice <金额>` | 设**买入价**（玩家从你这买走） |
| `/shop setsellprice <金额>` | 设**卖出价**（玩家卖给你换钱） |
| `/shop remove` | 移除视线箱子的商店（仅店主或 OP） |
| `/market gui` | 打开全球市场交互界面（搜索 / 排序 / 翻页 / 一键购买） |
| `/market sell <单价>` | 上架主手物品（扣上架费） |
| `/market open [页码]` | 浏览市场（条目可点击购买，纯文本回退） |
| `/market buy <订单号>` | 购买指定订单 |
| `/market remove <订单号>` | 下架自己的订单 |
| `/rtp` | 随机传送（主世界内、半径可配，冷却可配） |
| `/home` | 列出自己的家（可点击传送） |
| `/home <名字>` | 传送到指定家 |
| `/home set <名字>` | 把当前位置存为家（每人上限可配） |
| `/home del <名字>` | 删除指定家 |
| `/tpa <玩家>` | 申请传送到该玩家身边（对方需点「同意」） |
| `/tpahere <玩家>` | 申请让该玩家传送到自己身边 |
| `/tpa accept <id>` / `/tpa deny <id>` | 同意 / 拒绝传送请求（聊天按钮触发） |
| `/dback` | 传送回最近一次死亡点（默认无冷却，可配） |

> 建店推荐用「手持物品潜行右键箱子 → 聊天栏向导」三步完成；之后用 `setbuyprice` / `setsellprice` 可随时把单方向店升级为可买可卖的**双向店**。

### 管理员（OP，权限等级 2+）
| 指令 | 说明 |
|---|---|
| `/econ give <玩家> <金额>` | 发放 |
| `/econ take <玩家> <金额>` | 扣除 |
| `/econ set <玩家> <金额>` | 设置余额 |
| `/econ reset <玩家>` | 重置为初始余额 |

---

## 箱子商店用法（QuickShop 风格）

**建店（推荐）**：手持要卖/收的物品 → 潜行 + 右键一个空箱子 → 聊天栏向导选类型 / 单价 / 每笔数量 → 完成。物品取自手里的那件，箱子可先空着（之后放货或留空位收货）。

**交易**：非店主左键/右键商店 → 聊天栏面板，按店主开放的价格侧显示「购买」/「出售」按钮并附金额，点一下即成交；也可输入 `/shop buy <笔数>` 或 `/shop sell <笔数>`（笔数 = 交易多少笔，每笔 = `数量` 个物品）。成交时店主在线会收到通知，交易双方听到音效。店主右键自己的店则直接开箱补货。

> 双价格：买入价（`buyPrice`，玩家从店买走，真实箱子取货）、卖出价（`sellPrice`，玩家把货卖给店，真实箱子收物），两者独立设置、互不影响。

---

## 占位符（Text Placeholder API）

玩家作用域，可在任意支持该 API 的插件/界面中使用：

| 占位符 | 示例输出 |
|---|---|
| `%economymod_balance%` | `$1,234.50` |
| `%economymod_balance_raw%` | `1234.50` |
| `%economymod_currency%` | `Coin` |
| `%economymod_symbol%` | `$` |
| `%economymod_top_name_1%` … `_10` | 第 N 富玩家名 |
| `%economymod_top_balance_1%` … `_10` | 第 N 富玩家余额 |
| `%economymod_market_count%` | 当前挂单总数 |
| `%economymod_market_top_name%` | 最贵挂单物品名 |
| `%economymod_market_top_amount%` | 最贵挂单数量 |
| `%economymod_market_top_price%` | 最贵挂单价格 |
| `%economymod_market_top_seller%` | 最贵挂单卖家 |

---

## 架构速览

```
src/main/java/io/github/economymod/
├── EconomyMod.java            # 入口：初始化各模块、每日奖励、事件接线
├── Config.java                # JSON 配置（含上限/奖励/手续费等）
├── economy/
│   ├── EconomyManager.java    # 余额存储/转账/排行（线程安全，JSON 存档）
│   └── Account.java           # 账户（余额 + lastDailyReward 时间戳）
├── command/Commands.java      # 全部指令（Brigadier）
├── teleport/                   # 纯服务端传送系统（无客户端依赖）
│   ├── TeleportManager.java    # 家/死亡点/冷却/TPA 请求 + JSON 存档 + 死亡监听
│   └── TeleportCommands.java   # /rtp /home /tpa /tpahere /dback 指令注册
├── placeholder/Placeholders.java   # Text Placeholder API 注册
├── shop/
│   ├── ChestShop.java         # 双价格商店模型
│   └── ChestShopManager.java  # 创建向导/交易面板/店主通知/音效
├── market/
│   ├── MarketEntry.java       # 挂单（含 createTime 过期）
│   ├── MarketManager.java     # 上架费/上限/过期/卖家通知 + 分页/排序视图
│   ├── MarketChestMenu.java   # 全球市场 GUI（原版 GENERIC_9X6 容器，纯服务端，原版客户端可见）
│   ├── GlobalMarketHudServer.java / GlobalMarketHudClient.java  # HUD 浮层（可选客户端）
│   └── MarketHudData.java / MarketHudPayload.java  # HUD 网络通道
└── util/
    ├── ItemSerializer.java    # ItemStack <-> SNBT
    └── InventoryUtil.java     # 库存计数/取出/放入
```

---

## 已知限制 / 后续可扩展

- **全球市场为单服务端**：跨服全球市场需要额外后端（Redis/HTTP），当前订单存在本地 `market.json`，仅本服可见。如需跨服，把 `MarketManager` 的存储换成远程 KV 即可。
- **余额精度**：内部用 `double` 并按配置小数位四舍五入，极端金融场景建议改用整数“分”存储。
- **GUI 无需客户端装模组**：`/market gui` 使用原版 `GENERIC_9X6` 容器，任何原版客户端都能渲染与操作。
- **HUD 需客户端装模组**：服务端把市场快照推给装了模组的客户端；未装客户端的玩家看不到浮层，但不影响任何功能（GUI 仍可用）。
- 商店与市场均为 JSON 单服存储，数据位于 `<游戏目录>/economymod/`。
