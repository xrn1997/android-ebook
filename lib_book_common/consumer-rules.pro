# 服务提供者由 TheRouter 加载，路由 Activity 由清单保留。
-keep @com.therouter.inject.ServiceProvider class * {
    *;
}
