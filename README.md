# HyperMinusWidget

让 **任意安卓小部件** 可以拖到 HyperOS 4 的 **负一屏**（智能助理）。

## 这是什么

在 HyperOS 4 上，桌面长按拖动小部件时，只有声明了 `miuiWidget=true` 的小部件才会在左边缘出现负一屏投放区，第三方小部件连投放区都不会出现。

这个模块在桌面和负一屏进程里，给所有“小部件 provider”的 receiver 元数据补上 `miuiWidget=true`，从而让任意小部件都能拖到负一屏。只改这一个判断，不修改系统文件，也不影响小部件本身的运行方式。

## 原理

- 判定依据是桌面/智能助理读取 `PackageManager.getReceiverInfo(...).metaData` 中的 `miuiWidget` 布尔值。
- 模块 hook 进程内的 `PackageManager` 查询方法（`getReceiverInfo`、`getPackageInfo` 及其 `AsUser` 变体），只在 receiver 同时声明了 `android.appwidget.provider` 时补上该键。
- 作用域：`com.miui.home`、`com.miui.personalassistant`。

## 安装

1. 使用 Vector / LSPosed（libxposed API 102）加载本模块。
2. 在模块管理器中启用，并勾选作用域：
   - 桌面（`com.miui.home`）
   - 智能助理 / 负一屏（`com.miui.personalassistant`）
3. 重启手机，或分别结束桌面和负一屏进程让它们重新加载。
4. 长按拖动任意第三方小部件到屏幕左边缘，应出现负一屏投放区。

## 验证

```bash
adb logcat -s HyperMinusWidget
```

正常启用并重载桌面后，应能看到 `hooked getReceiverInfo/2`、`marked widget provider: ...` 之类的日志。

## 已知限制

- 只解除“能不能拖到负一屏”的判定。小部件仍然是普通安卓小部件，不包含 MIUI 小部件专属能力（如堆叠、柔光玻璃背景）。
- 负一屏对小部件尺寸有自己的布局限制，个别尺寸仍可能无法放置。
- 仅针对 HyperOS 4 的桌面/智能助理结构，其他系统版本不保证可用。

## 构建

GitHub Actions 自动构建：推送到 `main` 生成 artifact，打 `v*` tag 发布 Release。内置固定签名，升级可直接覆盖安装。

## License

Apache-2.0
