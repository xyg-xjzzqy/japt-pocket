package com.japt.pocket.v2.domain.auth

/**
 * 判断一次重新认证是否仍然属于同一个校园账号。
 *
 * 统一认证 TGT / 事务中心会话过期后，用户再次输入同一学号属于“续连同一身份”，
 * 不是切换账号；此时不能推进账号代次，也不能清掉教务、完美校园等独立登录态。
 * 首次连接、退出后重登（账号提示已被清除）或换了账号才视为身份切换。
 */
object AuthIdentityPolicy {
    private fun normalized(account: String?): String = account?.trim().orEmpty()

    fun isSameAccount(previousAccount: String?, nextAccount: String?): Boolean {
        val previous = normalized(previousAccount)
        val next = normalized(nextAccount)
        return previous.isNotEmpty() && next.isNotEmpty() && previous.equals(next, ignoreCase = true)
    }

    fun isAccountSwitch(previousAccount: String?, nextAccount: String?): Boolean =
        !isSameAccount(previousAccount, nextAccount)
}
