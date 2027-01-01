<div align="center">
  <img src="app/src/main/res/drawable/app_logo.png" alt="光匣" width="144">

  <h1>光匣</h1>

  <p>给胶片机配的一套 Android 随身工具：测光、闪光、倒易律、记卷。</p>

  <p>
    <a href="https://github.com/nina-CP200/guangxia/releases/latest">下载 APK</a>
    · Android 6.0+
    · 完全离线
  </p>
</div>

纯本地运行，不申请联网权限，相机和胶卷记录只留在手机里。

## 界面与功能

整个界面按黑漆相机仪器的思路重写了一遍：纯黑底、去卡片化、大取景框、统一手感的机械滚轮。

### 测光
- **大取景框**：全幅预览，支持全局平均和点测光。点测时点画面任意位置移动测光点，按下快门环才采样，不误触。
- **光圈 / 快门联动滚轮**：左光圈、右快门，位置固定。拨动任意一侧自动切换对应优先模式，另一侧滚轮会跟着转到推荐档位（1/3 档步进）。
- **防误触**：ISO 收进独立面板并默认锁定，换卷时解锁调整。
- **校准**：支持 ±6 EV 微调和数码相机对照校准。

> 测光准度说明：手机各家厂商的自动曝光与 ISO 标定口径并不统一，此前仅读系统 AE 参数在暗光等场景容易漂移。新版改用基于 Camera2 RAW 物理响应的测光路径（辅以兼容回退），目前正在做跨光强实测验证，进展同步在 [Issue #2](https://github.com/nina-CP200/guangxia/issues/2)。

### 闪光
- 为手动机顶灯 / 外拍灯（如 AD200、iT30 Pro 等）算直闪曝光组合。
- **功率（1/1 – 1/256，可选 0.1 / 0.3 EV 步长）与光圈双滚轮联动**，调距离或光圈时功率自动跟转，反过来调功率时光圈跟转。
- GN 和拍摄 ISO 默认锁定在顶部面板，支持米 / 英尺切换。
- 按直闪标称 GN 算，加柔光箱、跳闪或色片需要自行留余量。

### 倒易律
- 内置常见胶卷的长曝倒易失效数据（Kodak Tri-X / T-MAX、Portra 400、Ektar 100、Fujifilm Velvia 50 / Provia 100F 等），带色彩补偿滤镜提示。
- 每条结果标明数据来源（官方资料 / 玩家估算 / 资料提示）；资料不全的卷不硬套公式。
- 支持自定义胶卷的 P 参数与起始修正时间，用滚轮选常见秒数或手动输任意小数秒。

### 胶卷
- 按机身建档，记当前在机胶卷、ISO、装卷天数和备注。
- 每台机器同一时间只挂一卷在机胶片，卸卷后自动转入该机身历史。

## 安装

到 [Releases](https://github.com/nina-CP200/guangxia/releases/latest) 下最新的 `app-release.apk` 直接安装即可。

- 1.2.12 起使用正式签名；更早的测试包需要先卸载再装（卸载会清空本地胶卷记录），之后的正式版都可以直接覆盖更新。
- 调试包使用独立包名（`.diagnostic`），可与正式版共存。

## 自行构建

需要 JDK 17+ 和 Android SDK 35（技术栈：Kotlin、Jetpack Compose、Camera2 / CameraX、Room、DataStore）：

```bash
./gradlew testDebugUnitTest assembleDebug lintDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## License

[Apache-2.0](LICENSE)
