# 账号接口按调用方拆分，统一处理响应信封

Status: accepted

账号接口曾把服务端响应直接交给调用方。登录、改密和资料模块各自判断业务码及空载荷，容易把缺失数据当成操作成功。现在由 API 模块解释响应，调用方只接收所需能力和类型化结果。

## 决定

1. 登录注册、密码、资料和续期分别通过 `AccountSignIn`、`AccountPassword`、`AccountProfile`、`SessionRefresh` 提供。登录与主动退出都改变会话，找回密码与改密复用一条流程。各接口绑定同一个实现，共用基址快照和客户端。测试替身只实现目标能力。
2. 真实与模拟接口共用 `UserEnvelope`。普通请求走 `safeApiCall`，业务拒绝保留错误码和文案，回执允许空载荷。需数据的请求缺少必要字段时返回 `MissingPayloadException`，由使用方通过 `missingPayloadAs` 提供文案。头像接口只接收字节和文件名，封装上传表单并检查返回地址。
3. 刷新绕开自动续期，防止过期响应导致递归。通过 `Lazy<SessionRefresh>` 解开构造环。`TokenRefresh` 把传输故障与明确拒绝分开。取消原样传播。

## 边界

首次登录必须有正数用户 ID、access token 和 refresh token。旧协议可只更新 access。协商恢复后必须同时收到新的 refresh，否则保留证明，见 [ADR-0065](0065-session-ownership.md)。模拟服务的拒绝开关见[开发手册](../development.md#3-模块独立运行与-mock)。

锚点：`UserFaces.kt`、`UserEnvelope.kt`、`UserNetwork`、`MockUserNetwork`、`SessionTokenRefresher`
