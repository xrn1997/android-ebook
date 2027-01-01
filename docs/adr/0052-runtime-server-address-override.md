# 服务器地址允许运行期覆盖：重启生效、换址清会话

Status: accepted

ebook-server 基址原只能经 `local.properties` 注入 BuildConfig，换地址要重新打包。决定允许在设置页持久化覆盖基址、重启后生效；换址即清空本地会话，认证白名单与 Retrofit 基址同读一份配置。

## 决定

1. **地址由 `ServerAddressStore` 统一管理。** 白名单和 Retrofit 读取进程启动时的 `effective()`，设置页读取 `current()`。应用不内置地址，见 [ADR-0053](0053-no-builtin-server-address.md)。保存 `display` 以保留用户显式填写的默认端口。
2. **重启后生效。** 换址和清除配置在同一笔 `commit` 中写入地址、HTTP 确认状态与 `session_reset_pending`。SharedPreferences 在写盘前就会修改内存。提交失败时恢复此前的配置，提示重试，保留会话。
3. **新主机不能继承旧凭证。** 保存与清会话在不可取消的 IO 区间执行。保存成功后要求重启，重启提示由配置与启动快照的差异决定。启动补清仅在会话清理落盘后消费标记，失败或抛异常时保留标记供下次启动重试。清理约定见 [ADR-0056](0056-session-end-suspend-exit.md)。
4. **输入只收基址**。拒绝路径、凭据、查询、锚点和反斜杠，避免 Retrofit 落位漂移。省略协议使用 HTTPS，缺省端口 443。显式 HTTP 保留服务端常用的 9090，避免把不带协议的地址解释为明文授权。

## 被否方案

- **热切换（动态 Set + 按地址懒重建 Retrofit）**：省一次重启，但要把「白名单启动后不再变化」这条安全边界改活，并处理在途请求与刷新链路，回归风险高于收益。
- **仅 debug 构建可见**：正式包换网络或换公网 IP 后仍要重新打包，痛点没消。

## 后果

- 设置入口只显示配置状态。完整基址与明文风险仅在地址页显示。mock 不使用这份地址。
- 重启会中断下载。设置和地址页都按 `pendingRestart` 提示重启，实际拉起行为需分设备验证。
- 为兼容自建服务器，允许显式 HTTP。只有本机回环免确认。模拟器宿主别名在真机上可能是其他设备，按远端处理。旧版未确认的地址仍可编辑，不参与网络请求。
- `clearSession()` 返回 false 时只记日志：登出、会话过期、改密的内存态已清空，但盘上旧 refresh token 可能残留到下次启动；换址路径由 `session_reset_pending` 兜底重试，其余路径暂无自动重试。

锚点：`ServerAddress`、`ServerAddressStore`、`BookApplicationStartupResetTest`、`SettingViewModelTest`、`ServerAddressScreenRenderTest`。
