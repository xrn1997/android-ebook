# 清单按能力声明最小权限

Status: accepted

应用按功能声明权限。集成包与独立调试包共用网络配置，只有用户主动选择局域网访问时才申请对应权限。

## 背景

- 权限声明是 IDE 模板与旧功能一路堆上来的：登录页当年的「邮箱自动补全」留下 `GET_ACCOUNTS`/`READ_PROFILE`/`READ_CONTACTS`，Wi-Fi 联调留下 `ACCESS_WIFI_STATE`/`CHANGE_WIFI_STATE`，旧 WakeLock 与定位试验留下 `WAKE_LOCK`/`ACCESS_FINE_LOCATION`/`ACCESS_COARSE_LOCATION`。这些 API 在本仓与依赖的 `lib_common`（AAR `io.github.xrn1997:common`）里都已无调用点。
- `READ_PROFILE` 是 `signature|privileged` 级——普通应用**永远拿不到**，纯噪声；`GET_ACCOUNTS` 在 API 26+ 早已不返回有用信息。
- 两条 `uses-feature android.hardware.camera*` 未写 `android:required`，默认即 `true`：等于向安装过滤系统声明"本设备必须有相机"，而本应用只是借系统相机拍照。
- 上一轮 review 曾报出 `QUERY_ALL_PACKAGES`、三条 `io.github.thewharf.*` 自定义权限与 `<queries>` 块——**本仓源码清单与合并清单中都不存在这些条目**（`git log -S` 亦零命中），属误报；本轮据此未做删除动作。

## 决策

删权限的唯一前提：全仓（含依赖的 `lib_common`）找不到需要该权限的 API 调用。取证方式见下表：

**删除项**：

| 删除项 | 判它无用的依据 |
|---|---|
| `ACCESS_WIFI_STATE` / `CHANGE_WIFI_STATE` | 全仓零 `WifiManager`；网络可用性判断走 `ConnectivityManager`（`lib_book_common` 的 `NetworkUtils` 与 `lib_common` 的 `NetworkUtil`） |
| `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` | 全仓零 `LocationManager`/`FusedLocationProviderClient`/`requestLocationUpdates`（书源规则里第三方站点的 `location` 字段是 HTML 表单参数名，与 Android 定位无关；规则一律由用户导入，应用的 assets 里没有任何书源清单） |
| `READ_PHONE_STATE` | 全仓零 `TelephonyManager`/`getDeviceId` |
| `WAKE_LOCK` | 全仓零 `PowerManager`/`newWakeLock`；前台服务本身不需要它 |
| `GET_ACCOUNTS` / `READ_PROFILE` / `READ_CONTACTS` | 全仓零 `AccountManager`/`ContactsContract`/`CommonDataKinds`；且这三项从不参与任何运行时申请 |
| `CAMERA` | 零 `Camera`/CameraX/`ImageCapture`；拍照用 `ActivityResultContracts.TakePicture` 由系统相机应用持权限，本应用只需 FileProvider 授予落盘 Uri；裁剪是自己实现的 `ClipImageActivity`，不用第三方相机库 |
| `READ_MEDIA_IMAGES` / `READ_MEDIA_VIDEO` / `READ_MEDIA_VISUAL_USER_SELECTED` | 相册选取用 `ActivityResultContracts.PickVisualMedia`，Android 13+ 免权限、低版本回落 SAF 同样免权限 |
| `WRITE_EXTERNAL_STORAGE` | 扫描仅读取文件，正文和封面都写入应用私有目录 |

**保留项**：

| 保留项 | 为什么必须留 |
|---|---|
| `INTERNET`、`ACCESS_NETWORK_STATE` | 网络请求与网络状态判断，分别由 `lib_ebook_api` 和 `lib_book_common` 声明 |
| `ACCESS_LOCAL_NETWORK` | Android 17 起，面向 API 37 的应用访问局域网需要[运行时授权](https://developer.android.com/privacy-and-security/local-network-permission)。自建服务器和用户导入的书源可能位于局域网。仅在地址页点击授权按钮才请求，拒绝不影响保存或公网访问 |
| `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_DATA_SYNC` | 离线下载前台服务（`DownloadService` 声明 `foregroundServiceType="dataSync"`，缺任一项服务无法合法前台化），**不得删除** |
| `POST_NOTIFICATIONS` | 下载中心在 Android 13 及以上申请，拒绝不阻断下载或本地导入 |
| `MANAGE_EXTERNAL_STORAGE`、`READ_EXTERNAL_STORAGE(maxSdk 29)` | 用户点击扫描后才申请。Android 11 起遍历共享存储的 TXT 和 EPUB 需要[所有文件访问权限](https://developer.android.com/training/data-storage/manage-all-files)，旧系统只需读取权限。从文件管理器打开单本书使用调用方授予的 URI 读取权限 |

**结构规则**：

1. 网络权限随共享网络层合并，存储、通知和下载服务权限随 `module_book` 合并。`module_app` 不重复声明。
2. **两份清单逐条一致**：`src/main/AndroidManifest.xml`（集成）与 `src/main/module/AndroidManifest.xml`（`isModule=true` 独立态）是替换关系，权限条目必须同步增删——本轮把 `module_me`/`module_find`/`module_book` 三对清单都对齐了。
3. **相机特性显式 `required="false"`**：只在 `module_app` 声明一次（`camera` 与 `camera.autofocus` 两条），其余模块不再重复声明；这样既保留"有相机时体验更好"的信息，又不做安装过滤。
4. **不引入 `tools:node="remove"` 覆盖**：先删自己的声明，再用合并清单核对是否有库把条目加回来——实测**没有库重新贡献**被删的条目（见落地状态），因此不需要覆盖规则。将来若接入声明权限的第三方库（相机/图片裁剪类），必须重跑同一核对，必要时才加 `tools:node="remove"`。

## 合并结果

验收时检查集成和独立构建的最终清单。AndroidX 的签名级 `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` 以及调试依赖的权限须与业务申请区分。两项相机特性均可选。

锚点：`DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`；`GET_ACCOUNTS`；`READ_PROFILE`
