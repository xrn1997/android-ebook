# Release 在应用层统一压缩，反射规则随依赖传递

Status: accepted

独立调试的功能模块和集成应用都在生成 APK 时执行 R8 与资源压缩。库提前压缩会丢失下游引用，库只提供消费者规则。

## 规则归属

- 所有 APK 都依赖 `lib_book_common`。TheRouter 的服务提供者由它统一保留，避免多份副本漂移。路由 Activity 依赖清单生成的规则。
- `lib_book_source` 保留 `HostDispatcher.handle`。C++ 按类名和方法名查找这个普通 Kotlin 方法，AGP 的 native 方法规则覆盖不到它。
- 仅宿主维护崩溃栈行号和源文件名策略。用构建产出的 `mapping.txt` 还原发布栈。

能用公开 API 消除的反射不加保留规则。`EncodingInterceptor` 按媒体类型重新包装流，避免访问 OkHttp 私有字段或要求已知长度。

锚点：`AndroidApplicationConventionPlugin`、`lib_book_common/consumer-rules.pro`、`lib_book_source/consumer-rules.pro`、`module_app/proguard-rules.pro`、`EncodingInterceptorTest`。
