# 认证凭证与登录身份分开更新

Status: accepted

刷新响应只提供凭证。若每次轮换都重建用户，就会抹去未随响应返回的昵称、头像和用户编号，还会使所有依赖当前登录的操作失效。

## 决定

- `saveSession` 建立新的身份。`rotateIfCurrent` 只更新本次登录的凭证，保留用户资料。
- access 只驻内存。冷启动有身份但没有 access 时，可通过刷新恢复认证。代价是首次请求可能多一次往返。
- 过期只提示一次。调用方统一走 `reportFailure`，由 [ADR-0065](0065-session-ownership.md) 约定清理和提示的归属。

## 边界

refresh 仍在应用私有偏好文件中。更换设备需重新登录。其他设备编辑的资料不随凭证轮换同步。

锚点：`AndroidUserSessionManager`、`SessionTokenRefresherTest`、`SessionExpiryAlertsTest`。
