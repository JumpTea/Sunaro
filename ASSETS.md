# Sunaro 品牌、视觉资产使用规范与授权边界

Sunaro 的核心代码、自有品牌与视觉/听觉资产、以及第三方材料分别适用各自授权边界。公开源码仓库中包含某项资源文件，不代表自动授予其品牌商标或独立艺术作品的自由再分发权。

## 1. 核心代码（GNU AGPL-3.0）

Sunaro 自有核心程序、通用交互、连接器、自动化引擎、构建脚本与单元测试依据 [GNU Affero General Public License v3.0（AGPL-3.0）](LICENSE) 开源提供，合理作者署名保留条款见 [NOTICE](NOTICE)。本规范不限制 AGPL-3.0 已授予的代码使用、修改与再分发权利，也不排除其第 6 条和第 13 条关于对应源码的义务。

## 2. 自有品牌与视觉/视听资产使用规范

在权利人享有相关权利的范围内，Softea 保留以下自有品牌与独立视听/美术作品的相关权利：

- **品牌标识** 包含 `Sunaro` 名称、字标、宣传 Banner 与当前黑底白标应用图标。
- **原创视觉作品** 包含 Nim 各款形象、大肥鱼的原创视觉表现、星轨滑块与「相逢」开屏美术和动画。相关位置包括 `res/drawable`、`res/mipmap-*`、`res/values/launcher.xml`、`docs/assets/sunaro-banner.svg`、`PersonalPortrait`、`InitiativeSlider` 及 `ui/splash`。
- **历史素材** 包括其他启动器图标、Solano 四种形态（日冕、潮汐、晨雾、流萤）、Refolo、旧版专属动画、开屏美术与启动音。移除这些素材不改变原有权利边界。

### 允许的使用方式
- 基于本仓库原封不动地进行个人学习、本地调试或个人自用编译。
- 在文章、评测、文档或社区讨论中如实指称 Sunaro 并附上原项目链接。
- 在衍生项目的「关于」页面或文档中如实说明项目源自 Sunaro（如「基于 Sunaro 构建」），且不暗示获得官方背书或联合发布。

### 第三方修改版与官方版本的区分规范
为避免用户混淆官方发行版与第三方构建，公开发布任何修改版或衍生发行版时，须满足以下区分要求：
1. **更改品牌与包名**：使用您自己的应用名称、应用图标、启动开屏资源与独立 `applicationId`（不得冒用官方 `Sunaro` / `Sunaro Dev` 名称或 `io.sunaro.app` 包名体系对外宣称官方版本）。
2. **保留合规署名与许可**：不得删除适用源码文件与应用内法律声明中的 `NOTICE` 合理署名及 `AGPL-3.0` 完整许可文本，并按第 5(a) 条显著标注修改事实与日期。
3. **不暗示官方背书**：不得在商店页、下载页或应用界面中使用暗示官方认可的措辞。

> 官方预发布与正式版本仅通过 **GitHub @JumpTea** 对应仓库的官方 Releases 渠道发布。

## 3. 第三方材料与开源依赖

- AI 选择面板的模型标志来自 [Lobe Icons](https://github.com/lobehub/lobe-icons)（`@lobehub/icons-static-svg` 1.107.0，MIT），转换为 Android 矢量资源，见 `res/drawable/model_*.xml`。版权和许可全文随包收录于 [ThirdParty.txt](app/src/main/assets/licenses/ThirdParty.txt)。各商标归原权利人所有，仅用于识别。
- 用户导入的角色卡和头像归各自权利人所有。导入功能不授予再分发权。
- 大肥鱼的角色风格参考了外部创作，未附带外部角色卡。相关权利归原权利人所有。
- DSH-GO 图标的版权、使用及再分发条件，以[原项目的素材许可声明](https://github.com/ccch1mneyyy/dsh-Go/blob/main/ASSETS.md)为准。
- 第三方依赖库（AndroidX、Jetpack Compose、Kotlin / Kotlinx、OkHttp、Coil 3、Vosk Android 与离线中文语音模型、JNA、Shizuku API）均遵循各自原有开源许可（Apache-2.0 / MIT），详见 `app/src/main/assets/licenses/ThirdParty.txt`、`Speech.txt` 与 `Apache-2.0.txt`。
