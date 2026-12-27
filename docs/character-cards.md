# 自定义角色卡

点开主页顶部的名称，选择「AI 与角色卡 → 导入角色卡」。选中本地 JSON 或 PNG，阅读人物设定和开场白，确认后点「导入并使用」。可直接试用[纸舟示例](examples/sunaro-character.json)。

## 可导入的内容

Sunaro 读取普通 UTF-8 JSON，以及 [Character Card V2](https://github.com/malfoyslastname/character-card-spec-v2/blob/main/spec_v2.md) 和 [V3](https://github.com/kwaroran/character-card-spec-v3/blob/main/SPEC_V3.md) 中的部分描述字段。可以把字段放在顶层，也可以放在 `data` 对象里。

| 字段 | 用途 |
| --- | --- |
| `name` | 名称，必填，最多 32 个字符。请选择与已有卡片不同且可见的名字。 |
| `description`、`personality`、`scenario` | 描述、性格和场景，至少填一项。合并后最多 8,000 个字符。 |
| `first_mes` 或 `greeting` | 可选开场白，最多 1,200 个字符。 |

`{{char}}` 展开为卡片名，`{{user}}` 展开为「你」。展开前后都要满足长度限制。PNG 必须含有携带 Base64 JSON 的 `tEXt` 数据块，支持 `chara` 和 `ccv3`，两者都有时优先使用 `ccv3`。卡片文件最多 8 MiB，JSON 最多 512 KiB，最多保存 32 张导入卡。

## 对话和记忆

选择角色卡后，文字与语音对话会使用该卡的设定。每张卡都有单独的历史与偏好。进入「角色设定与专属记忆」可查看描述、保存偏好或删除该卡。临时对话不读取专属偏好。内置大肥鱼只使用 DeepSeek。

导入只在本机读取文件，不执行卡片脚本、工具、扩展和系统指令。使用云端对话时，所选模型会收到角色设定、相关上下文及适用的偏好。删除卡片也会删除应用内该卡的头像、偏好和对话，不会删除源文件或撤回已经发给服务商的内容。请只使用有权使用的素材。

## Importing a card

Tap the Home title, then choose **AI 与角色卡 → 导入角色卡**. Choose a local JSON or PNG file, review the content and tap **导入并使用**. The [example](examples/sunaro-character.json) shows the supported fields. Give each card a unique name and at least one description, personality or scenario. Cards use separate chat histories and preferences. Review the [privacy notes](../PRIVACY.md) before using a card with a cloud model.
