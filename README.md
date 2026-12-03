# HyperMinusWidget

让 **任意安卓小部件** 可以拖到 HyperOS 4 的 **负一屏**（智能助理）。

## 这是什么

在 HyperOS 4 上，桌面长按拖动小部件时，只有声明了 `miuiWidget=true` 的小部件才会在左边缘出现负一屏投放区，第三方小部件连投放区都不会出现。

这个模块在系统包管理服务里，给所有“小部件 provider”的 receiver 元数据补上 `miuiWidget=true`，从而让任意小部件都能拖到负一屏。只改这一个标记，不修改系统文件，也不影响小部件本身的运行方式。

## 原理

- 判定依据是桌面/智能助理读取 `PackageManager.getReceiverInfo(...).metaData` 中的 `miuiWidget` 布尔值。
- HyperOS 4 的桌面是 Flutter/Rust 进程，由 child zygote 启动，Xposed 无法注入，所以模块改为在 `system_server` 的 PackageManager 出口统一补标记。
- 模块只 hook `com.android.server.pm.IPackageManagerBase`（外部 Binder 入口）的 `getReceiverInfo`、`getActivityInfo`、`getPackageInfo`。
- 只有**已经放在桌面/负一屏上的小部件**（`AppWidgetService` 里存在已绑定的实例）才会补上 `miuiWidget=true`。还没添加的小部件保持原样，因此桌面小部件选择器会正常显示第三方小部件。
- 桌面拖动判定读取的是已添加小部件的元数据，所以已添加的小部件可以直接拖到负一屏；想拖新的小部件，先在桌面正常添加，再拖动即可。
- 作用域：只需要 `system`（系统框架）。桌面进程由 child zygote 启动，Xposed 无法注入，所以不再推荐加入桌面作用域；智能助理也通过系统 PackageManager 读到补丁后的元数据，无需单独注入。

## 安装

1. 使用 Vector / LSPosed（libxposed API 102）加载本模块。
2. 在模块管理器中启用，并只勾选 **系统框架**（`system` / system_server）。
3. 重启手机（system_server 必须重启才会加载模块）。
4. 长按拖动任意第三方小部件到屏幕左边缘，应出现负一屏投放区。

## 验证

```bash
adb logcat -s HyperMinusWidget
```

正常启用并重启后，应能看到 `android loaded, installing widget metadata hooks`、`hooked IPackageManagerBase#getReceiverInfo/3`、`marked widget provider: ...` 之类的日志。

## 已知限制

- 只解除“能不能拖到负一屏”的判定。小部件仍然是普通安卓小部件，不包含 MIUI 小部件专属能力（如堆叠、柔光玻璃背景）。
- 判定“已添加”是基于 provider 是否有绑定实例。某个小部件已经在桌面上时，它的 provider 会被标成 MIUI 小部件，因此选择器里会隐藏它，暂时不能添加同一个 provider 的第二个实例；先删掉桌面上那个再添加即可。
- 负一屏对小部件尺寸有自己的布局限制，个别尺寸仍可能无法放置。
- 仅针对 HyperOS 4 的桌面/智能助理结构，其他系统版本不保证可用。

## 构建

GitHub Actions 自动构建：推送到 `main` 生成 artifact，打 `v*` tag 发布 Release。内置固定签名，升级可直接覆盖安装。

## License

Apache-2.0
