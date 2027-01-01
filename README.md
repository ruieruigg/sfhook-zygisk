# 顺丰小哥录音中继 (sfhook_zygisk)

顺丰小哥 App（com.sgs.next）增强模块，基于 Zygisk。绕过小哥 App 的机型和运行环境检查，实现通话真实号码与高清双向录音。

> 仅供学习研究，请勿用于违反平台规则或法律法规的场景。

## 功能

- 绕过环境检查：Hook 系统属性与机型信息，绕过小哥 App 的机型与运行环境检查
- 通话真实号码：环境检查通过后，小哥 App 按手持终端逻辑处理通话，显示真实号码
- 高清双向录音：以 48kHz 采集并混音上下行通话音频；修复首通电话无录音、录音 1 秒中断、微信占用录音通道等问题
- 小哥 APP 自动更新：捕获更新响应，WebUI 一键下载、校验、安装并重做系统化
- 系统化 priv-app：安装时将小哥 APK 系统化，按 Manifest 动态生成 privapp 权限白名单
- WebUI 管理：运行状态、模式切换、更新、日志导出（http://127.0.0.1:8787）

## 运行模式

| 模式 | 实现 | 说明 |
| --- | --- | --- |
| Hook 模式 | 进程内 LSPlant Hook：伪装机型属性，将录音源强制为 VOICE_CALL | 理论支持 Android 10–17（API 29–37） |
| 中继模式 | 系统级 AudioPolicy 采集（48kHz 混音后注入录音端），应用侧仅 JNI 层伪装录音校验属性 | 理论支持 Android 14+（API 34+）；可与系统通话录音共存，不占用微信等普通录音通道 |

SDK 34+ 默认中继模式，SDK 33 及以下默认 Hook 模式；可在 WebUI 手动切换。

## 环境要求

- KernelSU / Magisk / APatch
- Zygisk 环境（Magisk 内置 Zygisk、Zygisk Next 或 Hybrid Mount 元模块，安装脚本会自动检测并安装）
- 已安装顺丰小哥 App

## 安装说明

- 安装/更新模块时需要手机上已安装小哥 App，安装脚本会复制当前 APK 完成系统化并生成权限白名单；解析失败会中止安装
- 安装完成后需要重启
- 模块更新后同样需要重启使 priv-app 与白名单生效

## 卸载说明

- 模块卸载脚本会清理注入文件、缓存、临时文件与运行数据，不会删除小哥 App 及其数据
- 卸载后需要重启，系统化与 Zygisk 注入才会完全移除

## 目录结构

```text
module.prop          模块元信息
customize.sh         安装脚本（系统化 + 白名单生成）
post-fs-data.sh      开机早期恢复/清理
service.sh           启动 WebUI 与中继
uninstall.sh         卸载清理
webroot/             WebUI 页面
zygisk/              Zygisk 模块库
lib/                 核心与 LSPlant 库
```

## 第三方组件

| 组件 | 来源 | 用途 |
| --- | --- | --- |
| LSPlant | https://github.com/LSPosed/LSPlant | Java 方法 Hook |
| Zygisk Next（内嵌安装器） | https://github.com/Dr-TSNG/ZygiskNext | Zygisk 实现自动安装 |
| Hybrid Mount（内嵌元模块） | KernelSU 挂载元模块 | 模块文件挂载 |
| xz-embedded | https://github.com/tukaani-project/xz-embedded | ART 符号表解压 |

以上组件版权归各自作者所有，随项目分发以实现功能，许可证以各上游仓库为准。

## 许可证

本项目代码以 MIT 许可证发布，见 [LICENSE](LICENSE)。
随项目分发的第三方组件（LSPlant、Zygisk Next、Hybrid Mount、xz-embedded）沿用各自上游许可证，见 [NOTICE](NOTICE)。
