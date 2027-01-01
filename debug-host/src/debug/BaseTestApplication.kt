package debug

import com.ebook.common.BookApplication
import com.ebook.source.sandbox.SandboxProcess
import com.therouter.router.addPathReplaceInterceptor
import com.therouter.router.addRouterReplaceInterceptor
import com.therouter.router.interceptor.PathReplaceInterceptor
import com.therouter.router.interceptor.RouterReplaceInterceptor

/** 独立模块各自声明 Hilt 入口，按需替换不可用的路由。 */
abstract class BaseTestApplication : BookApplication() {

    /** 跨模块路由替换表：键为原路径，值为本模块内可承接它的路径 */
    protected open val pathReplacements: Map<String, String> = emptyMap()

    /** 需要额外安装的路由拦截器（如未登录跳转、真实登录拦截） */
    protected open fun routerInterceptors(): List<RouterReplaceInterceptor> = emptyList()

    override fun onCreate() {
        super.onCreate()
        if (SandboxProcess.isInIsolatedProcess) return
        if (pathReplacements.isNotEmpty()) {
            addPathReplaceInterceptor(object : PathReplaceInterceptor() {
                override fun replace(path: String?): String? =
                    path?.let { pathReplacements[it] } ?: path
            })
        }
        routerInterceptors().forEach(::addRouterReplaceInterceptor)
    }
}
