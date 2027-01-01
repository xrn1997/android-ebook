package com.ebook.common.interceptor

import android.content.Intent
import com.therouter.TheRouter
import com.therouter.router.Navigator
import com.therouter.router.RouteItem
import com.therouter.router.interceptor.RouterReplaceInterceptor
import com.therouter.router.matchRouteMap

private const val TARGET_PATH = "login.target.path"
private const val TARGET_ARGS = "login.target.args"

class LoginInterceptor(
    private val loginPath: String,
    private val signedIn: () -> Boolean,
) : RouterReplaceInterceptor() {
    override val priority = 6

    override fun replace(routeItem: RouteItem?): RouteItem? {
        if (routeItem == null) return null
        val needsLogin = routeItem.getExtras().getString("needLogin").toBoolean()
        if (!needsLogin || signedIn()) return routeItem
        // 章评键含 #，标题可能含 &。把参数拼进 URL 再解析会丢失原值。
        return matchRouteMap(loginPath)?.apply {
            getExtras().putString(TARGET_PATH, routeItem.path)
            getExtras().putBundle(TARGET_ARGS, routeItem.getExtras())
        }
    }
}

fun Intent.interceptedRoute(): Navigator? {
    val path = getStringExtra(TARGET_PATH) ?: return null
    val target = TheRouter.build(path)
    getBundleExtra(TARGET_ARGS)?.let { target.extras.putAll(it) }
    return target
}
