# DynIP Mobile（安卓端临时 IP 放行 App）

一个纯 Kotlin 安卓 App：**打开开关 → 把手机当前公网 IP 以独立规则加进三处云防火墙；关闭开关 → 精确删除这些独立规则。**

与 fnOS 上的 `run-all-on-fnos.sh` **规则完全独立**，互不误删。

---

## 界面预览

![DynIP Mobile 主界面](docs/app-ui.svg)

应用图标为云形盾牌 + 时钟 + 金色锁的透明背景 3D 图标，按 Android 密度提供 `mipmap-*` 资源（48/72/96/144/192），在同目录 `app-icons/` 中还包含 1024 主图、白底版、圆角版与深色模式版。

主页从上到下（卡片标题带彩色圆点 ● 标记；放行参数卡、放行范围卡与临时放行按钮均无标题）：

- **放行参数**：首张卡无标题，顶部显示 IP 标注与当前 IP。点击标注或 IP 值刷新公网 IP（先显示「刷新中…」，完成后展示新 IP）。**「自动跟随当前出口协议」开关默认开启**，控制公网 IP 展示与三云规则生成，规则矩阵如下：
  - **勾选自动跟随**：标注「公网IP · IPv6 / IPv4」，IP 只显示当前出口协议的单个地址（探测到 IPv6 就跟 IPv6，否则回退 IPv4）；轻量 / EdgeOne / ESA 三处均按当前出口协议写**单一值**（IPv6 写 IPv6，IPv4 写 IPv4）。
  - **未勾选自动跟随**：标注「公网IP」，IPv4 与 IPv6 分两行显示；轻量生成**两条**规则（IPv4 一条 + IPv6 一条），EdgeOne 写**双栈** `in ['v4','v6']`，ESA 保留原有**单值**逻辑并优先使用 IPv6。
  - **勾选「使用自定义 IP」**：忽略自动跟随结果，按手填 IP 及其协议类型生成（支持 IPv4 / IPv6），标注「自定义IP · IPv4 / IPv6」，展示单个地址；三云均按手填协议的单值写入。
  - 卡内保留放行端口（默认 22）、传输协议（TCP / UDP，默认 TCP，选项位于「传输协议」文字右侧同行）、「自动跟随当前出口协议」开关、「使用自定义 IP」开关、IP 地址输入框（无标签文字，仅有提示）五项；字段名称加粗显示，放行端口括号内的示例提示不加粗。字段变更即生效，无需保存。双栈获取对慢速 IPv6 源额外留 2s 窗口（仅对已知有 IPv6 出口的设备启用），本批未抓到时回退 5 分钟内的成功 IPv6
  - 轻量写入规则（v2.25 根因修复）：腾讯云 `FirewallRule` 结构中 IPv4 来源字段是 `CidrBlock`、IPv6 来源字段是 `Ipv6CidrBlock`（两者互斥）。此前误把 IPv6 写进 `CidrBlock`，导致 `InvalidParameterValue: CidrBlock is not valid`（四种格式报同样错即此因，与实例是否开启 IPv6 无关）；现 IPv6 规则改用 `Ipv6CidrBlock` 下发，按命中率依次尝试 `IPv6/128`、裸 IPv6、`IPv6/64`、`IPv6/60`，任一种成功即写入并返回。单值模式四格式全被拒时回退 IPv4 `/32` 并如实提示；双栈模式 v6 全被拒则保留 v4 一条并在日志/Toast 注明，绝不显示成「全部成功」。IPv6 规则的查重与删除同样按 `Ipv6CidrBlock` 字段匹配，描述带 `_v6` 后缀便于精确撤销
  - **协议切换更新逻辑**：单值跟随模式下每次开启都重新探测出口协议；已开启状态下若刷新时发现协议或地址变化，自动先删除轻量旧规则（v4 / v6 均清），再按新协议写入单值，EO / ESA 规则不动；结果写入日志与 Toast。探测不到 IPv6 时按 IPv4 处理，不等待不报错
  - ESA 的 ip_access_rule Value 只接受单个 IP，逗号双值会被 API 以 WrongValueMatched 拒绝：勾选自动跟随时按出口协议写单值，未勾选时保留原有单值逻辑并优先 IPv6，自定义时按手填协议写单值；三处关闭时分别精确撤销

#### 勾选前后差异一览

![自动跟随当前出口协议勾选前后对比](docs/egress-follow-compare.svg)

勾选前后只改变「展示与写入的粒度」，不改变放行目标：**未勾选保留双栈信息**——公网 IP 分 IPv4 / IPv6 两行显示，轻量生成两条规则，EdgeOne 写双栈条件，ESA 仍写单值但优先 IPv6；**已勾选（默认）收敛为单值**——公网 IP 只显示当前出口协议的一个地址并附带 `IPv4 / IPv6` 标注，轻量、EdgeOne、ESA 三处都只写这一个地址。若同时勾选「使用自定义 IP」，本开关被忽略，三云按手填 IP 的协议类型写单值。逐栏对比见上图（`docs/egress-follow-compare.svg`）。

- **放行范围**：无卡标题，卡片内左右两栏——左侧腾讯云轻量防火墙 / 腾讯云EdgeOne / 阿里云 ESA 三项纵向靠左对齐，右侧圆形 ON/OFF 按钮垂直居中、右对齐，两栏间距约 16dp；三项默认全部勾选，勾选状态自动保存并在下次启动时恢复
- **临时放行**：圆形按钮已移入「放行范围」卡右侧，不再单独占一行；按钮上直接显示 ON（已放行，绿色）/ OFF（未放行，灰色）；执行放行或撤销期间显示 Running（琥珀色、字号缩小），完成后恢复真实状态；状态以本地真实放行记录为准，随开关操作与状态变化同步更新，不受单次操作是否全部成功影响
- **操作按钮**：配置密钥 / 配置备份 / 清空日志三色区分，无额外标题文字；已删除独立的「刷新当前 IP」按钮
- **运行日志**：按「关键状态 / 核心步骤 / 警告 / 错误 / 冗余细节」五级输出并着色——启动、写入模式与结束摘要等关键状态蓝色加粗，核心步骤结果中的 IP、协议、掩码与状态词亮蓝加粗，警告橙色、错误红色始终清晰可见；正常无异常时只保留启动、核心步骤与结束摘要（来源逐个、分页/候选、payload、跳过项等过程细节隐藏），出现警告或错误时自动展开全部调试信息，内容随页面正常滚动
- **配置备份**：入口按钮位于「配置密钥」旁；未点击时备份内容完全不显示，点击后才弹出（无 ▸/▾ 符号，按钮底色变深表示已弹出），再次点击收起；填密码后可导出/导入全量配置（密码加密，可换机恢复，自定义参数一并包含）。导出/导入两个按钮分别为蓝色系与绿色系的浅底描边样式，视觉权重相当，均非突出主按钮

### 配置密钥页

![DynIP Mobile 配置密钥页](docs/app-settings.svg)

- **分区卡片**：腾讯云轻量 / EdgeOne / 阿里云 ESA / 操作按钮各自独立成卡，浅色背景 + 浅色描边，标题带彩色圆点 ●，风格统一、对比柔和
- **必填项**：必填标签加粗显示并排在卡片前部，选填项排在其后；界面文案不再带 `*` 标记，按启用的云填写即可（Region 等有默认值）
- **已移出的字段**：放行端口与传输协议（TCP / UDP）已移至主页「放行参数」卡，本页不再重复；轻量规则统一读取主页的值
- 密钥全程明文显示便于核对，仍只加密存于本机
- 配置备份的导出/导入已移至**主页底部**，不在此页

> 用真机截图替换：把截图存为 `docs/app-ui.png` / `docs/app-settings.png`，并把上面的引用路径改成对应 `.png` 即可（请先打码，避免暴露真实 IP / 密钥）。

---

## 一、三处云的独立实现方式

| 云 | 接口 | 独立方式 | 关闭时 |
|---|---|---|---|
| 腾讯云轻量防火墙 | `CreateFirewallRules` / `DeleteFirewallRules` | 规则描述前缀 `DynIPMobile-`（fnOS 用的是 `DynIP-`，两者不冲突） | 按 IP+描述精确删除 |
| 腾讯云 EdgeOne | `DescribeSecurityPolicy` / `ModifySecurityPolicy` | 按配置的规则 Id 定位已有基础访问管控规则，只在 Condition 的 IP 列表里追加临时 IP | 移除本次追加的 IP、恢复原 IP 列表；不删除规则 |
| 阿里云 ESA | `CreateWafRule` / `DeleteWafRule` | 新建一条 `ip_access_rule`（bypass），记录返回的 Id | 按 Id 删除 |

> **EO 实现方式（重要）**：腾讯云把自定义规则分为「基础访问管控」和「精准匹配规则」。基础访问管控只支持**观察（Monitor）/ 拦截（Block）**，不接受「放行（Allow）」——实测 App 传 `Allow` 会报 `InvalidParameter: 无效的参数`。因此 App 已改为与 fnOS 跑通的那条同构的**排他拦截**：
>
> ```
> 条件：not (${http.request.ip} in ['已有白名单 IP','当前公网 IP'])
> 动作：Deny（拦截，API 取值；控制台文案为「拦截」）
> ```
>
> 注意：API 层动作名是 `Deny` / `Monitor`，不是 `Block` / `Allow`；表达式没有 `not in` 操作符，「不在列表」必须写成逻辑非 `not (... in [...])`；优先级 `Priority` 范围 1~100。传错任意一项都会报 `InvalidParameter`。
>
> 效果：目标规则原有 IP 列表会**保留**，App 只是把当前公网 IP 追加进去，其余来源仍按该规则原有逻辑处理。与 fnOS 脚本一致，App 不再新建独立规则。EO 免费版没有单条增删接口，只能整份覆盖写回，并带写后校验 + 失败自动回滚。
>
> 配置前提：在 EdgeOne 控制台先手动建好一条基础访问管控规则（条件为 `not ${http.request.ip} in [...]`，处置为拦截），并把它的**规则 ID**填入 App 配置页的「EO 规则 ID」。旧版本由 App 自建的 `DynIPMobile-` 规则会在首次关闭时做一次性清理。

EO 免费版没有单条增删接口，只能整份覆盖写回，所以 App 写回时会：
1. 读当前完整策略，按 `eoRuleId` 唯一定位目标规则
2. 只替换该规则 Condition 中 `in [...]` 的 IP 列表；规则其余字段原样保留
3. 对比写前写后的其余规则，必须字节级一致；规则条数不得变化
4. 写后重新读取校验 IP 列表符合预期，否则回滚到写前全文

---

## 二、⚠️ 必须知道的风险

### 1. CGNAT：手机流量没有独享公网 IP
国内手机用 4G/5G 流量时几乎都在运营商 CGNAT 大内网后，App 查到的公网 IP 是**成百上千用户共享的出口**。把它加进白名单 = 放行同一出口的其他用户。

**建议**：仅在可信 WiFi 下使用；若目的是「在外面访问家里/云上的服务」，优先用你已部署的 Headscale/WireGuard，比 IP 白名单安全得多。

### 2. EO 与 fnOS 定时任务共用同一份策略
EO 是整份覆盖写。若 fnOS 的 crontab 和 App **同时**写 EO 策略，后写的会覆盖先写的。规避方式（任选其一）：
- 错开时间：App 启用期间暂停 fnOS 的 EO 模块
- 或接受最终一致：两边都是「读最新→只改自己那部分→写回」，串行执行不会丢规则

轻量是独立规则/独立接口，无此问题。ESA 在 App 端默认启用（见下）。

### 4. ESA 使用说明（App 端）

App 端 ESA 与 fnOS 端 ESA 完全独立：App 开启时会新建自己的 ESA 放行规则并保存规则 Id，关闭时按该 Id 删除，不会读取、修改或复用 fnOS 的规则。

阿里云 ESA 免费版的 `CreateWafRule` / `DeleteWafRule` **不支持 RAM 子账号调用**，子账号密钥会返回 `403 Forbidden: this API does not support RAM`。因此 App 端默认勾选 ESA，但需要配置有权限的阿里云凭证：

- **App**：界面显示「阿里云 ESA」，默认勾选；开启总开关时会尝试新建一条 `ip_access_rule` 放行规则。
- **凭证**：建议使用权限满足 ESA 规则增删要求的阿里云 AK/SK；若仍使用 RAM 子账号并报 `403 this API does not support RAM`，请取消 ESA 勾选或改用有权限的凭证。
- **fnOS**：与 App 独立，fnOS 是否启用 ESA 仅由其 `config.env` 中的 `ALI_AK` / `ALI_SK` 决定，不影响 App 端行为。

> 若你坚持在 App 用主账号密钥（不推荐），需自行承担手机丢失导致云账号失守的风险，并定期轮换密钥。

### 3. 后台定时
本 App 是**手动开关**，不做后台定时——安卓的 Doze/WorkManager 无法保证可靠定时，且手机 IP 在流量下频繁变化，自动化的意义有限。

---

## 三、子账号权限（推荐用子账号密钥）

腾讯云子账号策略（轻量 + EO）：

```json
{
  "version": "2.0",
  "statement": [
    {
      "effect": "allow",
      "action": [
        "lighthouse:DescribeFirewallRules",
        "lighthouse:CreateFirewallRules",
        "lighthouse:DeleteFirewallRules"
      ],
      "resource": "*"
    },
    {
      "effect": "allow",
      "action": [
        "teo:DescribeSecurityPolicy",
        "teo:ModifySecurityPolicy"
      ],
      "resource": "*"
    }
  ]
}
```

阿里云 RAM 策略（ESA）：

```json
{
  "Version": "1",
  "Statement": [
    {
      "Effect": "Allow",
      "Action": [
        "esa:ListWafRulesets",
        "esa:CreateWafRule",
        "esa:DeleteWafRule"
      ],
      "Resource": "*"
    }
  ]
}
```

先用 `Resource: "*"` 跑通再收紧。密钥在 App 的「配置密钥」页录入，存 Android Keystore 加密偏好，不写入代码。

---

## 四、编译 APK

### 方式 A：Gitee Go（你指定的方式）

Gitee Go 的流水线是在网页上可视化创建，创建后会在仓库根目录生成 `.workflow/` 配置文件。本项目已预置 `.workflow/MasterPipeline.yml` 作为命令与产物路径参考。步骤：

1. 把本目录所有文件推到 Gitee 新仓库（main 或 master 分支）
2. 仓库页 → 服务 → Gitee Go → 开通（需绑定手机号）
3. 新建流水线，选「自定义」→ 添加一个构建步骤，选择**带 Android SDK + JDK 17 的构建镜像**
4. 构建命令填：
   ```bash
   gradle --no-daemon clean assembleRelease
   ```
   （本机无 Java/Gradle，无法生成 gradle-wrapper.jar，所以用镜像自带的 `gradle`；若你本地能生成 wrapper，可改用 `./gradlew`）
5. 产物路径填：`app/build/outputs/apk/release/app-release.apk`
6. 保存后 push 代码或手动触发，构建完成后下载 APK

> 注意：Gitee Go 的 Android 构建镜像取决于你账号可用的镜像列表，请选一个包含 Android SDK（compileSdk 34）和 JDK 17 的。预置 yml 里的 `image` 字段只是占位参考，需要按你实际选的镜像改。

### 方式 B：GitHub Actions（备选，语法确定可直接用）

`.github/workflows/build-apk.yml` 已配好，推到 GitHub 后自动构建，APK 在 Actions 的 Artifacts 里下载。

### 方式 C：本地 Android Studio

用 Android Studio 打开本目录，Gradle Sync 后 Build → Generate Signed Bundle/APK。

---

## 五、使用

1. 安装 APK → 打开 App → 点「配置密钥」填入：
   - 腾讯云 SecretId / SecretKey / 轻量实例 ID / Region / EO Zone ID / EO 规则 ID
   - 阿里云 AccessKey ID / Secret / SiteId / ESA 规则 ID / Region
2. 回到主页，「放行参数」卡顶部显示「公网IP」标注与当前 IP；在卡内填写端口并选择 TCP / UDP（默认 22 / TCP）；在「放行范围」勾选要管理的云（三项默认全勾选，勾选状态会保存并在下次启动时恢复）
3. 点击放行范围卡右侧的圆形 ON 按钮 → 观察日志，三处各自成功后按钮显示 ON（关闭时点同一按钮显示 OFF）
4. 用完再点同一按钮关闭 → 轻量规则被删除，EO 目标规则恢复开启前 IP 列表、ESA 规则还原 Config，按钮回到 OFF

点击「公网IP」标注或 IP 值可随时重新获取手机当前公网 IP（刷新中显示「刷新中…」，结束展示结果并提示成功/失败）。公网 IP 采用多源并发探测（国内源 + 境外源，独立短超时：连接 3s / 读取 5s / 总 8s），首个成功即取并对同批结果多数投票，5 秒内复用缓存避免重复请求；全部来源失败时展示上次成功 IP 并提示来源。自动放行时严格取实时 IP，失败不会拿旧 IP 去建规则。勾选「使用自定义 IP」后标注变为「自定义IP」，点击标注或 IP 值重新读取手填 IP 并展示，均不改动任何规则。

---

## 六、验证状态

- **真实编译已通过**：GitHub Actions 每次 push 主分支都会编译 release APK，并更新到 `latest` Release（下载链接见上文）。
- **静态校验已通过**：两套云签名算法（TC3-HMAC-SHA256 / 阿里云 HMAC-SHA1）用 Python 独立复算，派生链逐字节一致；资源引用与定义一致。
- **界面图已脱敏**：`docs/app-ui.svg` 与 `docs/egress-follow-compare.svg` 中的 IP 使用 RFC 5737 / RFC 3849 文档保留地址占位（IPv4 为 `203.0.113.x`、IPv6 为 `2001:db8::/32` 网段），实例 ID / Zone ID 用 `xxx` 占位，不含真实出口 IP 或云资源标识。历史提交中的早期示意图也已统一替换为上述保留地址，Git 全历史无真实 IP 残留；若浏览器仍显示旧值，属本地缓存，强制刷新即可。你若换成真机截图，请先自行打码，避免暴露公网 IP / 实例 ID / Zone ID。

**未验证项**：真机运行、三家云的实际写入/恢复 API 调用。首次使用请先用子账号：先只勾选轻量防火墙试开关一轮，确认规则增删符合预期；再在 EO 控制台手动建好目标规则并填入规则 ID，只勾选 EO 试开关一轮，确认只改该规则的 IP 列表、规则条数不变后，再启用 ESA。

> 提示：仅修改 README 或 `docs/` 下的文件不会触发 APK 重新构建；改动主代码才会。

---

## 七、数据安全与敏感字段加密

原则：**敏感字段在应用层完成字段级加密后才写入存储**，不依赖存储层或数据库透明加密。本工程不接云端数据库，全部数据只存本机。

| 数据 | 存储位置 | 加密方式 |
|---|---|---|
| 腾讯云 SecretId / SecretKey、阿里云 AK / SK | `EncryptedSharedPreferences`（`dynip_secure`） | 键名 AES256-SIV、值 AES256-GCM，主密钥在 Android Keystore；明文不落盘 |
| 公网 IP、CIDR、规则描述、EO 规则 ID / 原始 Condition、ESA 规则 ID | 普通 SharedPreferences（`dynip_rules`） | 写盘前由 `FieldCipher` 逐字段 AES-256-GCM 加密（每次随机 12 字节 IV，密文带 `v1:` 前缀）；读取时解密 |

补充措施：

- 三云勾选状态与「最近一次公网 IP」缓存存于 `dynip_secure`：勾选状态随配置备份导出/导入，IP 缓存仅供界面失败回退、不进备份；放行用的实时 IP 绝不回退到缓存。
- `RuleState` 的历史明文状态读取时按原文使用，下次保存自动转为密文，不打断正在放行的规则。
- `AndroidManifest.xml` 设置 `allowBackup="false"`，加密数据不进入系统备份。
- `usesCleartextTraffic="false"`，所有云 API 调用走 HTTPS。
- 密钥只在「配置密钥」页录入，不写入代码、不随 APK 分发；建议使用仅含必要权限的子账号密钥。
